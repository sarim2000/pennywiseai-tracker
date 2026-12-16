import { randomUUID } from "node:crypto";
import WebSocket from "ws";
import { BRAND } from "./brand.js";
import { NOT_CONNECTED, TOOLS, textResult, type ToolResult } from "./tools.js";
import {
	isReviewedVersion,
	record,
	reviewedResult,
	reviewedUnavailable,
	reviewStatus,
	supportsReviewedProposal,
	uuid,
	type ReviewedProposal,
	type ReviewedVersion,
	type ReviewStatus,
} from "./reviewed.js";

const CALL_TIMEOUT_MS = 15_000;
const MAX_REVIEWED_SESSION_MS = 60 * 60 * 1000;
const MAX_PENDING_REVIEWS = 8;
const MAX_REVIEWED_OPERATIONS = 64;
const legacyWrites = new Set(TOOLS.filter((tool) => !tool.annotations.readOnlyHint).map((tool) => tool.name as string));

type Pending = {
	deviceId: string;
	socket: WebSocket;
	resolve: (r: ToolResult) => void;
	timer: NodeJS.Timeout;
};

type ReviewedSession = {
	id: string;
	socket: WebSocket;
	version: ReviewedVersion;
	timer: NodeJS.Timeout;
};

type ReviewedRequest =
	| { kind: "propose"; grantId: string; key: string; name: ReviewedProposal["name"] }
	| { kind: "status"; grantId: string; operationId: string };

type ReviewedPending = {
	socket: WebSocket;
	sessionId: string;
	request: ReviewedRequest;
	resolve: (r: ToolResult) => void;
	timer: NodeJS.Timeout;
	deadline: number;
};

type ReviewedOperation = {
	grantId: string;
	key: string;
	name: ReviewedProposal["name"];
	acknowledged: boolean;
	terminal?: ReviewStatus;
};

type DeviceReviewedState = {
	session: ReviewedSession | null;
	pending: Map<string, ReviewedPending>;
	operations: Map<string, ReviewedOperation>;
	operationsByKey: Map<string, string>;
};

/**
 * In-memory WebSocket registry for connected phones (Node/SQLite counterpart to Durable Object Phone).
 * Holds at most one live outbound WebSocket per `deviceId`, supporting both legacy direct calls and
 * versioned reviewed-write sessions (#1655).
 */
export class PhoneHub {
	private sockets = new Map<string, { ws: WebSocket; reviewedVersion: ReviewedVersion | null }>();
	private pending = new Map<string, Pending>();
	private reviewed = new Map<string, DeviceReviewedState>();

	attachSocket(deviceId: string, ws: WebSocket, reviewedVersion: ReviewedVersion | null = null): void {
		this.stopReviewedSession(deviceId);
		const existing = this.sockets.get(deviceId);
		if (existing && existing.ws !== ws) {
			try {
				existing.ws.close(4000, "replaced by a newer connection");
			} catch {
				// ignore already-closing socket
			}
		}
		this.sockets.set(deviceId, { ws, reviewedVersion });

		if (reviewedVersion !== null) {
			const id = randomUUID();
			const timer = setTimeout(() => this.stopReviewedSession(deviceId), MAX_REVIEWED_SESSION_MS);
			timer.unref?.();
			const state: DeviceReviewedState = {
				session: { id, socket: ws, version: reviewedVersion, timer },
				pending: new Map(),
				operations: new Map(),
				operationsByKey: new Map(),
			};
			this.reviewed.set(deviceId, state);
			try {
				ws.send(JSON.stringify({ type: "reviewed_ready", version: reviewedVersion, sessionId: id }));
			} catch {
				this.stopReviewedSession(deviceId);
				return;
			}
		}

		ws.on("message", (data, isBinary) => {
			if (isBinary) return;
			const text = typeof data === "string" ? data : data.toString("utf8");
			if (text === "ping") {
				if (ws.readyState === WebSocket.OPEN) ws.send("pong");
				return;
			}
			const msg = safeJsonRecord(text);
			if (!msg || typeof msg.id !== "string") return;
			const id = msg.id;

			if (msg.type === "reviewed_staged" || msg.type === "reviewed_status_result") {
				this.receiveReviewed(deviceId, ws, id, msg);
				return;
			}
			if (msg.type !== "result") return;
			const p = this.pending.get(id);
			if (!p || p.deviceId !== deviceId || p.socket !== ws) return;
			clearTimeout(p.timer);
			this.pending.delete(id);
			p.resolve(
				isToolResult(msg.result)
					? msg.result
					: textResult(`${BRAND.appName} sent an answer the relay couldn't read.`, true),
			);
		});

		ws.on("close", () => {
			const cur = this.sockets.get(deviceId);
			if (cur?.ws === ws) {
				this.sockets.delete(deviceId);
			}
			const state = this.reviewed.get(deviceId);
			if (state?.session?.socket === ws) {
				this.stopReviewedSession(deviceId);
			}
		});

		ws.on("error", () => {
			// Ensure socket errors never trigger unhandled EventEmitter exceptions.
		});
	}

	isOnline(deviceId: string): boolean {
		const entry = this.sockets.get(deviceId);
		return entry !== undefined && entry.ws.readyState === WebSocket.OPEN;
	}

	reviewedSocketVersion(deviceId: string): ReviewedVersion | null {
		const entry = this.sockets.get(deviceId);
		if (!entry || entry.ws.readyState !== WebSocket.OPEN) return null;
		const state = this.reviewed.get(deviceId);
		if (state?.session?.socket === entry.ws) {
			return state.session.version;
		}
		if (isReviewedVersion(entry.reviewedVersion)) {
			this.stopReviewedSession(deviceId);
		}
		return null;
	}

	stopReviewedSession(deviceId: string): void {
		const state = this.reviewed.get(deviceId);
		if (state) {
			if (state.session) clearTimeout(state.session.timer);
			for (const p of state.pending.values()) {
				clearTimeout(p.timer);
				p.resolve(reviewedUnavailable());
			}
			state.pending.clear();
			state.operations.clear();
			state.operationsByKey.clear();
			state.session = null;
			this.reviewed.delete(deviceId);
		}
		const entry = this.sockets.get(deviceId);
		if (entry && isReviewedVersion(entry.reviewedVersion) && entry.ws.readyState < WebSocket.CLOSING) {
			this.sockets.delete(deviceId);
			try {
				entry.ws.close(4001, "reviewed session ended");
			} catch {
				// ignore
			}
		}
	}

	async callTool(deviceId: string, name: string, args: unknown): Promise<ToolResult> {
		const entry = this.sockets.get(deviceId);
		if (!entry || entry.ws.readyState !== WebSocket.OPEN) {
			return textResult(NOT_CONNECTED, true);
		}
		if (isReviewedVersion(entry.reviewedVersion) && legacyWrites.has(name)) {
			return textResult("This reviewed session requires reviewed change proposals.", true);
		}
		const id = randomUUID();
		return new Promise<ToolResult>((resolve) => {
			const timer = setTimeout(() => {
				this.pending.delete(id);
				resolve(
					textResult(
						`${BRAND.appName} didn't answer in time. Check the phone is online and the AI session is still on. A change may still be finishing on the phone, so look at the current state before asking again.`,
						true,
					),
				);
			}, CALL_TIMEOUT_MS);
			this.pending.set(id, { deviceId, socket: entry.ws, resolve, timer });
			try {
				entry.ws.send(JSON.stringify({ type: "call", id, name, arguments: args ?? {} }));
			} catch {
				clearTimeout(timer);
				this.pending.delete(id);
				resolve(textResult(NOT_CONNECTED, true));
			}
		});
	}

	async proposeReviewed(deviceId: string, grantId: string, proposal: ReviewedProposal): Promise<ToolResult> {
		const state = this.activeReviewedState(deviceId);
		if (!state || !state.session || !supportsReviewedProposal(state.session.version, proposal)) {
			return reviewedUnavailable();
		}
		const key = `${grantId}:${proposal.idempotencyKey}`;
		const operationId = state.operationsByKey.get(key);
		if (operationId !== undefined && state.operations.get(operationId)?.name !== proposal.name) {
			return textResult("This idempotency key already belongs to another proposal.", true);
		}
		if ([...state.pending.values()].some(({ request }) => request.kind === "propose" && request.key === key)) {
			return textResult("This proposal is already being staged. Retry with the same key.", true);
		}
		if (!state.operationsByKey.has(key) && state.operations.size >= MAX_REVIEWED_OPERATIONS) {
			return textResult("This reviewed session reached its proposal limit.", true);
		}
		return this.sendReviewed(deviceId, state, state.session, { kind: "propose", grantId, key, name: proposal.name }, {
			type: "reviewed_propose",
			grantId,
			idempotencyKey: proposal.idempotencyKey,
			name: proposal.name,
			arguments: proposal.arguments,
		});
	}

	async reviewedStatus(deviceId: string, grantId: string, operationId: string): Promise<ToolResult> {
		const state = this.activeReviewedState(deviceId);
		if (!state || !state.session) return reviewedUnavailable();
		const operation = state.operations.get(operationId);
		if (!operation || operation.grantId !== grantId) return textResult("This proposal is unavailable.", true);
		if (operation.terminal) return reviewedResult(operationId, operation.terminal);
		return this.sendReviewed(deviceId, state, state.session, { kind: "status", grantId, operationId }, {
			type: "reviewed_status",
			grantId,
			operationId,
		});
	}

	private activeReviewedState(deviceId: string): DeviceReviewedState | null {
		const state = this.reviewed.get(deviceId);
		const entry = this.sockets.get(deviceId);
		if (state?.session && entry?.ws === state.session.socket && entry.ws.readyState === WebSocket.OPEN) {
			return state;
		}
		if (entry && isReviewedVersion(entry.reviewedVersion)) {
			this.stopReviewedSession(deviceId);
		}
		return null;
	}

	private async sendReviewed(
		deviceId: string,
		state: DeviceReviewedState,
		session: ReviewedSession,
		request: ReviewedRequest,
		message: Record<string, unknown>,
	): Promise<ToolResult> {
		if (state.pending.size >= MAX_PENDING_REVIEWS) {
			return textResult("The reviewed session is busy. Try again.", true);
		}
		const id = randomUUID();
		return new Promise((resolve) => {
			const timer = setTimeout(() => {
				state.pending.delete(id);
				resolve(textResult(`${BRAND.appName} did not respond in time. Retry using the same proposal key or operation ID.`, true));
			}, CALL_TIMEOUT_MS);
			state.pending.set(id, {
				socket: session.socket,
				sessionId: session.id,
				request,
				resolve,
				timer,
				deadline: Date.now() + CALL_TIMEOUT_MS,
			});
			try {
				session.socket.send(JSON.stringify({ ...message, id, version: session.version, sessionId: session.id }));
			} catch {
				clearTimeout(timer);
				state.pending.delete(id);
				this.stopReviewedSession(deviceId);
				resolve(reviewedUnavailable());
			}
		});
	}

	private receiveReviewed(deviceId: string, socket: WebSocket, id: string, msg: Record<string, unknown>): void {
		const state = this.activeReviewedState(deviceId);
		const session = state?.session;
		const pending = state?.pending.get(id);
		if (
			!state ||
			!session ||
			!pending ||
			pending.socket !== socket ||
			session.socket !== socket ||
			pending.sessionId !== session.id ||
			msg.sessionId !== session.id ||
			msg.version !== session.version
		) {
			return;
		}
		const expectedType = pending.request.kind === "propose" ? "reviewed_staged" : "reviewed_status_result";
		if (msg.type !== expectedType) return;
		clearTimeout(pending.timer);
		state.pending.delete(id);
		if (Date.now() >= pending.deadline) {
			pending.resolve(reviewedUnavailable());
			return;
		}
		const operationId = uuid(msg.operationId);
		if (!operationId || !reviewStatus(msg.status)) {
			pending.resolve(textResult(`${BRAND.appName} sent an invalid reviewed result.`, true));
			return;
		}
		const status = msg.status;
		const request = pending.request;
		if (request.kind === "status") {
			const operation = state.operations.get(request.operationId);
			if (!operation || operationId !== request.operationId || operation.grantId !== request.grantId || !this.acceptStatus(operation, status)) {
				pending.resolve(textResult("This proposal is unavailable.", true));
				return;
			}
			pending.resolve(reviewedResult(operationId, status));
			return;
		}

		const earlierId = state.operationsByKey.get(request.key);
		const earlier = state.operations.get(operationId);
		if (
			(earlierId !== undefined && earlierId !== operationId) ||
			(earlier && (earlier.grantId !== request.grantId || earlier.key !== request.key || earlier.name !== request.name))
		) {
			pending.resolve(textResult("This idempotency key already belongs to another proposal.", true));
			return;
		}
		if (earlier) {
			if (this.acceptStatus(earlier, status)) pending.resolve(reviewedResult(operationId, status));
			else pending.resolve(textResult(`${BRAND.appName} sent an invalid reviewed result.`, true));
			return;
		}
		if ((status !== "pending_confirmation" && status !== "refused") || state.operations.size >= MAX_REVIEWED_OPERATIONS) {
			pending.resolve(textResult(`${BRAND.appName} sent an invalid reviewed result or reached the proposal limit.`, true));
			return;
		}
		if (status === "pending_confirmation") {
			try {
				socket.send(JSON.stringify({ type: "reviewed_ack", version: session.version, sessionId: session.id, id, operationId }));
			} catch {
				this.stopReviewedSession(deviceId);
				pending.resolve(reviewedUnavailable());
				return;
			}
		}
		state.operations.set(operationId, {
			grantId: request.grantId,
			key: request.key,
			name: request.name,
			acknowledged: status === "pending_confirmation",
			...(status === "refused" ? { terminal: status } : {}),
		});
		state.operationsByKey.set(request.key, operationId);
		pending.resolve(reviewedResult(operationId, status));
	}

	private acceptStatus(operation: ReviewedOperation, status: ReviewStatus): boolean {
		if (operation.terminal) return operation.terminal === status;
		if (!operation.acknowledged) return false;
		if (status !== "pending_confirmation") operation.terminal = status;
		return true;
	}

	disconnectDevice(deviceId: string, code = 4001, reason = "reset"): void {
		this.stopReviewedSession(deviceId);
		const entry = this.sockets.get(deviceId);
		if (entry) {
			this.sockets.delete(deviceId);
			try {
				entry.ws.close(code, reason);
			} catch {
				// ignore
			}
		}
		for (const [callId, p] of this.pending) {
			if (p.deviceId !== deviceId) continue;
			clearTimeout(p.timer);
			this.pending.delete(callId);
			p.resolve(textResult(NOT_CONNECTED, true));
		}
	}

	closeAll(): void {
		for (const deviceId of [...this.reviewed.keys()]) {
			this.stopReviewedSession(deviceId);
		}
		for (const [callId, p] of this.pending) {
			clearTimeout(p.timer);
			this.pending.delete(callId);
			p.resolve(textResult(NOT_CONNECTED, true));
		}
		for (const entry of this.sockets.values()) {
			try {
				entry.ws.close(1001, "server shutting down");
			} catch {
				// ignore
			}
		}
		this.sockets.clear();
	}
}

function safeJsonRecord(text: string): Record<string, unknown> | null {
	try {
		return record(JSON.parse(text));
	} catch {
		return null;
	}
}

function isToolResult(r: unknown): r is ToolResult {
	return typeof r === "object" && r !== null && Array.isArray((r as ToolResult).content);
}
