import { DurableObject } from "cloudflare:workers";
import { NOT_CONNECTED, TOOLS, textResult, type ToolResult } from "./tools";
import {
	REVIEWED_HEADER, isReviewedVersion, record, requestedReviewedVersion, reviewedResult, reviewedUnavailable, reviewStatus, supportsReviewedProposal, uuid,
	type ReviewedProposal, type ReviewedVersion, type ReviewStatus,
} from "./reviewed";

const CALL_TIMEOUT_MS = 15_000;
/** A phone silent this long is treated as gone (reinstalled, data cleared): its AI apps must sign in again. */
const STALE_AFTER_MS = 30 * 24 * 60 * 60 * 1000;

type Pending = { socket: WebSocket; resolve: (r: ToolResult) => void; timer: ReturnType<typeof setTimeout> };
type ReviewedSession = { socket: WebSocket; id: string; version: ReviewedVersion; timer: ReturnType<typeof setTimeout> };
type ReviewedRequest =
	| { kind: "propose"; grantId: string; key: string; name: ReviewedProposal["name"] }
	| { kind: "status"; grantId: string; operationId: string };
type ReviewedPending = Pending & { sessionId: string; request: ReviewedRequest; deadline: number };
type ReviewedOperation = {
	grantId: string;
	key: string;
	name: ReviewedProposal["name"];
	acknowledged: boolean;
	terminal?: ReviewStatus;
};

const MAX_REVIEWED_SESSION_MS = 60 * 60 * 1000;
const MAX_PENDING_REVIEWS = 8;
const MAX_REVIEWED_OPERATIONS = 64;
const legacyWrites = new Set(TOOLS.filter((tool) => !tool.annotations.readOnlyHint).map((tool) => tool.name as string));

/**
 * One per phone. Holds the phone's outbound WebSocket during an AI session and
 * forwards tool calls over it. Stores only the device secret's hash.
 */
export class Phone extends DurableObject<Env> {
	private pending = new Map<string, Pending>();
	private reviewed: ReviewedSession | null = null;
	private reviewedPending = new Map<string, ReviewedPending>();
	private reviewedOperations = new Map<string, ReviewedOperation>();
	private operationsByKey = new Map<string, string>();

	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		ctx.blockConcurrencyWhile(async () => {
			ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS device (secret_hash TEXT NOT NULL, last_seen INTEGER NOT NULL DEFAULT 0)");
			try {
				// Phones registered before last_seen existed: start their 30 days now.
				ctx.storage.sql.exec("ALTER TABLE device ADD COLUMN last_seen INTEGER NOT NULL DEFAULT 0");
				ctx.storage.sql.exec("UPDATE device SET last_seen = ?", Date.now());
			} catch {
				// Column already there.
			}
			ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS pair (code TEXT NOT NULL, expires_at INTEGER NOT NULL)");
		});
		// Keepalives from the phone are answered without waking the object.
		ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
	}

	init(secretHash: string): void {
		this.ctx.storage.sql.exec("DELETE FROM device");
		this.ctx.storage.sql.exec("INSERT INTO device (secret_hash, last_seen) VALUES (?, ?)", secretHash, Date.now());
	}

	/** Checks the device secret. A phone that proves itself (pairing, listing connections, a session) is alive. */
	verify(secretHash: string): boolean {
		const row = this.ctx.storage.sql.exec<{ secret_hash: string }>("SELECT secret_hash FROM device").toArray()[0];
		const ok = row !== undefined && timingSafeEqual(row.secret_hash, secretHash);
		if (ok) this.ctx.storage.sql.exec("UPDATE device SET last_seen = ?", Date.now());
		return ok;
	}

	async wipe(): Promise<void> {
		this.stopReviewedSession();
		for (const ws of this.ctx.getWebSockets()) ws.close(4001, "reset");
		await this.ctx.storage.deleteAll();
	}

	/** One live pairing code per phone; a new one replaces the old. */
	issuePairCode(code: string, expiresAt: number): void {
		this.ctx.storage.sql.exec("DELETE FROM pair");
		this.ctx.storage.sql.exec("INSERT INTO pair (code, expires_at) VALUES (?, ?)", code, expiresAt);
	}

	/** True for exactly one caller: the object runs one call at a time and the delete is the check. */
	consumePairCode(code: string): boolean {
		return this.ctx.storage.sql.exec("DELETE FROM pair WHERE code = ? AND expires_at > ? RETURNING code", code, Date.now()).toArray().length > 0;
	}

	/** Reset, never registered, or not heard from for [STALE_AFTER_MS]: its AI connections can't work again. */
	isStale(): boolean {
		const row = this.ctx.storage.sql.exec<{ last_seen: number }>("SELECT last_seen FROM device").toArray()[0];
		return row === undefined || Date.now() - row.last_seen > STALE_AFTER_MS;
	}

	isOnline(): boolean {
		return this.ctx.getWebSockets().length > 0;
	}

	/** WebSocket upgrade from the phone; the Worker has already checked the device secret. */
	async fetch(request: Request): Promise<Response> {
		if (request.headers.get("Upgrade") !== "websocket") return new Response("Expected WebSocket", { status: 426 });
		this.stopReviewedSession();
		for (const old of this.ctx.getWebSockets()) {
			if (old.readyState < WebSocket.CLOSING) old.close(4000, "replaced by a newer connection");
		}
		const { 0: client, 1: server } = new WebSocketPair();
		const version = requestedReviewedVersion(request.headers.get(REVIEWED_HEADER));
		this.ctx.acceptWebSocket(server);
		if (version !== null) {
			const id = crypto.randomUUID();
			// Attachment blocks legacy writes even if the runtime loses volatile review state.
			server.serializeAttachment(version);
			const timer = setTimeout(() => this.stopReviewedSession(), MAX_REVIEWED_SESSION_MS);
			this.reviewed = { id, socket: server, version, timer };
			try {
				server.send(JSON.stringify({ type: "reviewed_ready", version, sessionId: id }));
			} catch {
				this.stopReviewedSession();
				return new Response("Unable to start reviewed session", { status: 503 });
			}
		}
		return new Response(null, { status: 101, webSocket: client });
	}

	reviewedSocketVersion(): ReviewedVersion | null {
		this.reviewedSession();
		const version = this.currentSocket()?.deserializeAttachment();
		return isReviewedVersion(version) ? version : null;
	}

	stopReviewedSession(): void {
		const session = this.reviewed;
		this.reviewed = null;
		if (session) clearTimeout(session.timer);
		for (const pending of this.reviewedPending.values()) {
			clearTimeout(pending.timer);
			pending.resolve(reviewedUnavailable());
		}
		this.reviewedPending.clear();
		this.reviewedOperations.clear();
		this.operationsByKey.clear();
		// Also close a reviewed socket left behind by a cold runtime, if any.
		for (const socket of this.ctx.getWebSockets()) {
			if (isReviewedVersion(socket.deserializeAttachment()) && socket.readyState < WebSocket.CLOSING) {
				socket.close(4001, "reviewed session ended");
			}
		}
	}

	private currentSocket(): WebSocket | undefined {
		return this.ctx.getWebSockets().find((socket) => socket.readyState === WebSocket.OPEN);
	}

	private reviewedSession(): ReviewedSession | null {
		const session = this.reviewed;
		const socket = this.currentSocket();
		if (session && socket === session.socket) return session;
		// The object restarted and lost the session's operations: end the socket so the phone stops waiting on it.
		if (socket && isReviewedVersion(socket.deserializeAttachment())) this.stopReviewedSession();
		return null;
	}

	async callTool(name: string, args: unknown): Promise<ToolResult> {
		const ws = this.currentSocket();
		if (!ws) return textResult(NOT_CONNECTED, true);
		if (isReviewedVersion(ws.deserializeAttachment()) && legacyWrites.has(name)) {
			return textResult("This iPhone session requires reviewed change proposals.", true);
		}
		const id = crypto.randomUUID();
		return new Promise<ToolResult>((resolve) => {
			const timer = setTimeout(() => {
				this.pending.delete(id);
				resolve(textResult("PennyWise didn't answer in time. Check the phone is online and the AI session is still on. A change may still be finishing on the phone, so look at the current state before asking again.", true));
			}, CALL_TIMEOUT_MS);
			this.pending.set(id, { socket: ws, resolve, timer });
			try {
				ws.send(JSON.stringify({ type: "call", id, name, arguments: args ?? {} }));
			} catch {
				clearTimeout(timer);
				this.pending.delete(id);
				resolve(textResult(NOT_CONNECTED, true));
			}
		});
	}

	async proposeReviewed(grantId: string, proposal: ReviewedProposal): Promise<ToolResult> {
		const session = this.reviewedSession();
		if (!session || !supportsReviewedProposal(session.version, proposal)) return reviewedUnavailable();
		const key = grantId + ":" + proposal.idempotencyKey;
		const operationId = this.operationsByKey.get(key);
		if (operationId !== undefined && this.reviewedOperations.get(operationId)?.name !== proposal.name) {
			return textResult("This idempotency key already belongs to another proposal.", true);
		}
		if ([...this.reviewedPending.values()].some(({ request }) => request.kind === "propose" && request.key === key)) {
			return textResult("This proposal is already being staged. Retry with the same key.", true);
		}
		if (!this.operationsByKey.has(key) && this.reviewedOperations.size >= MAX_REVIEWED_OPERATIONS) {
			return textResult("This reviewed session reached its proposal limit.", true);
		}
		return this.sendReviewed(session, { kind: "propose", grantId, key, name: proposal.name }, {
			type: "reviewed_propose", grantId, idempotencyKey: proposal.idempotencyKey, name: proposal.name,
			arguments: proposal.arguments,
		});
	}

	async reviewedStatus(grantId: string, operationId: string): Promise<ToolResult> {
		const session = this.reviewedSession();
		if (!session) return reviewedUnavailable();
		const operation = this.reviewedOperations.get(operationId);
		if (!operation || operation.grantId !== grantId) return textResult("This proposal is unavailable.", true);
		if (operation.terminal) return reviewedResult(operationId, operation.terminal);
		return this.sendReviewed(session, { kind: "status", grantId, operationId }, {
			type: "reviewed_status", grantId, operationId,
		});
	}

	private async sendReviewed(
		session: ReviewedSession, request: ReviewedRequest, message: Record<string, unknown>,
	): Promise<ToolResult> {
		if (this.reviewedPending.size >= MAX_PENDING_REVIEWS) return textResult("The reviewed session is busy. Try again.", true);
		const id = crypto.randomUUID();
		return new Promise((resolve) => {
			const timer = setTimeout(() => {
				this.reviewedPending.delete(id);
				resolve(textResult("PennyWise did not respond in time. Retry using the same proposal key or operation ID.", true));
			}, CALL_TIMEOUT_MS);
			this.reviewedPending.set(id, { socket: session.socket, sessionId: session.id, request, resolve, timer, deadline: Date.now() + CALL_TIMEOUT_MS });
			try {
				session.socket.send(JSON.stringify({ ...message, id, version: session.version, sessionId: session.id }));
			} catch {
				clearTimeout(timer);
				this.reviewedPending.delete(id);
				resolve(reviewedUnavailable());
			}
		});
	}

	async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
		if (typeof message !== "string") return;
		let msg: Record<string, unknown> | null;
		try {
			msg = record(JSON.parse(message));
		} catch {
			return;
		}
		if (!msg || typeof msg.id !== "string") return;
		const id = msg.id;
		if (msg.type === "reviewed_staged" || msg.type === "reviewed_status_result") {
			this.receiveReviewed(ws, id, msg);
			return;
		}
		if (msg.type !== "result") return;
		const pending = this.pending.get(id);
		if (!pending || pending.socket !== ws) return;
		clearTimeout(pending.timer);
		this.pending.delete(id);
		pending.resolve(isToolResult(msg.result) ? msg.result : textResult("PennyWise sent an answer the relay couldn't read.", true));
	}

	private receiveReviewed(socket: WebSocket, id: string, msg: Record<string, unknown>): void {
		const session = this.reviewedSession();
		const pending = this.reviewedPending.get(id);
		if (!session || !pending || pending.socket !== socket || session.socket !== socket ||
			pending.sessionId !== session.id || msg.sessionId !== session.id || msg.version !== session.version) return;
		const expectedType = pending.request.kind === "propose" ? "reviewed_staged" : "reviewed_status_result";
		if (msg.type !== expectedType) return;
		clearTimeout(pending.timer);
		this.reviewedPending.delete(id);
		if (Date.now() >= pending.deadline) {
			pending.resolve(reviewedUnavailable());
			return;
		}
		const operationId = uuid(msg.operationId);
		if (!operationId || !reviewStatus(msg.status)) {
			pending.resolve(textResult("PennyWise sent an invalid reviewed result.", true));
			return;
		}
		const status = msg.status;
		const request = pending.request;
		if (request.kind === "status") {
			const operation = this.reviewedOperations.get(request.operationId);
			if (!operation || operationId !== request.operationId || operation.grantId !== request.grantId || !this.acceptStatus(operation, status)) {
				pending.resolve(textResult("This proposal is unavailable.", true));
				return;
			}
			pending.resolve(reviewedResult(operationId, status));
			return;
		}

		const earlierId = this.operationsByKey.get(request.key);
		const earlier = this.reviewedOperations.get(operationId);
		if ((earlierId !== undefined && earlierId !== operationId) ||
			(earlier && (earlier.grantId !== request.grantId || earlier.key !== request.key || earlier.name !== request.name))) {
			pending.resolve(textResult("This idempotency key already belongs to another proposal.", true));
			return;
		}
		if (earlier) {
			if (this.acceptStatus(earlier, status)) pending.resolve(reviewedResult(operationId, status));
			else pending.resolve(textResult("PennyWise sent an invalid reviewed result.", true));
			return;
		}
		if ((status !== "pending_confirmation" && status !== "refused") ||
			this.reviewedOperations.size >= MAX_REVIEWED_OPERATIONS) {
			pending.resolve(textResult("PennyWise sent an invalid reviewed result or reached the proposal limit.", true));
			return;
		}
		if (status === "pending_confirmation") {
			try {
				socket.send(JSON.stringify({ type: "reviewed_ack", version: session.version, sessionId: session.id, id, operationId }));
			} catch {
				this.stopReviewedSession();
				pending.resolve(reviewedUnavailable());
				return;
			}
		}
		this.reviewedOperations.set(operationId, {
			grantId: request.grantId, key: request.key, name: request.name, acknowledged: status === "pending_confirmation",
			...(status === "refused" ? { terminal: status } : {}),
		});
		this.operationsByKey.set(request.key, operationId);
		pending.resolve(reviewedResult(operationId, status));
	}

	private acceptStatus(operation: ReviewedOperation, status: ReviewStatus): boolean {
		if (operation.terminal) return operation.terminal === status;
		if (!operation.acknowledged) return false;
		if (status !== "pending_confirmation") operation.terminal = status;
		return true;
	}

	async webSocketClose(ws: WebSocket, code: number): Promise<void> {
		if (this.reviewed?.socket === ws) this.stopReviewedSession();
		ws.close(code === 1005 ? 1000 : code, "closing");
	}
}

function isToolResult(r: unknown): r is ToolResult {
	return typeof r === "object" && r !== null && Array.isArray((r as ToolResult).content);
}

function timingSafeEqual(a: string, b: string): boolean {
	if (a.length !== b.length) return false;
	let diff = 0;
	for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
	return diff === 0;
}
