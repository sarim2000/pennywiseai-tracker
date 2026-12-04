import { createExecutionContext, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import relay from "../src/index";
import type { ReviewedVersion } from "../src/reviewed";
import { TOOLS, hideNoteConditions, refuseDryRun, refuseHiddenConditions, requireAppliedToPast, requireFilterEcho } from "../src/tools";

const BASE = "https://relay.test";
const REDIRECT = "https://client.test/callback";
const worker = () => (exports as unknown as { default: { fetch: (r: Request) => Promise<Response> } }).default;
const call = (path: string, init: RequestInit = {}) => worker().fetch(new Request(BASE + path, { redirect: "manual", ...init }));

async function registerDevice() {
	// A fresh IP per phone keeps the per-IP registration limit out of the way.
	const res = await call("/device", { method: "POST", headers: { "CF-Connecting-IP": randomIp() } });
	expect(res.status).toBe(201);
	const { deviceId, secret } = (await res.json()) as { deviceId: string; secret: string };
	return { deviceId, auth: { Authorization: `Device ${deviceId}.${secret}` } };
}

/** A fake phone: answers every tool call with the tool name it was asked for. */
async function connectPhone(auth: Record<string, string>) {
	const res = await call("/device/connect", { headers: { ...auth, Upgrade: "websocket" } });
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	ws.accept();
	const calls: { name: string; arguments: unknown }[] = [];
	ws.addEventListener("message", (e) => {
		const msg = JSON.parse(e.data as string);
		calls.push(msg);
		ws.send(JSON.stringify({ type: "result", id: msg.id, result: { content: [{ type: "text", text: `answered ${msg.name}` }] } }));
	});
	return { ws, calls };
}

const b64url = (bytes: ArrayBuffer | Uint8Array) =>
	btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");

/** Runs the full OAuth sign-in an AI app does, typing `code` on our page. Returns the access token. */
async function registerClient(clientName: string) {
	const reg = await call("/oauth/register", {
		method: "POST",
		headers: { "Content-Type": "application/json" },
		body: JSON.stringify({ redirect_uris: [REDIRECT], token_endpoint_auth_method: "none", client_name: clientName }),
	});
	expect(reg.status).toBe(201);
	return ((await reg.json()) as { client_id: string }).client_id;
}

// Each request from its own address, so the per-IP rate limits don't trip across tests.
const randomIp = () => `10.0.${Math.floor(Math.random() * 250)}.${Math.floor(Math.random() * 250)}`;

async function signIn(code: string, clientName = "Test AI", existingClientId?: string) {
	const client_id = existingClientId ?? (await registerClient(clientName));

	const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
	const challenge = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier)));
	const q = new URLSearchParams({
		response_type: "code", client_id, redirect_uri: REDIRECT, state: "s1", scope: "read",
		code_challenge: challenge, code_challenge_method: "S256", resource: `${BASE}/mcp`,
	});
	const page = await call(`/authorize?${q}`);
	expect(page.status).toBe(200);
	const html = await page.text();
	expect(html).toContain(clientName);
	const handle = html.match(/name="handle" value="([^"]+)"/)![1];
	const cookie = page.headers.getSetCookie().map((c) => c.split(";")[0]).join("; ");

	const submit = await call("/authorize", {
		method: "POST",
		headers: { Cookie: cookie, Origin: BASE, "Content-Type": "application/x-www-form-urlencoded", "CF-Connecting-IP": randomIp() },
		body: new URLSearchParams({ handle, code, decision: "approve" }),
	});
	if (submit.status !== 302) return { status: submit.status, token: undefined };
	const back = new URL(submit.headers.get("Location")!);
	expect(back.origin + back.pathname).toBe(REDIRECT);
	expect(back.searchParams.get("state")).toBe("s1");

	const tok = await call("/oauth/token", {
		method: "POST",
		headers: { "Content-Type": "application/x-www-form-urlencoded" },
		body: new URLSearchParams({
			grant_type: "authorization_code", code: back.searchParams.get("code")!, redirect_uri: REDIRECT,
			client_id, code_verifier: verifier, resource: `${BASE}/mcp`,
		}),
	});
	expect(tok.status).toBe(200);
	const { access_token } = (await tok.json()) as { access_token: string };
	return { status: 302, token: access_token };
}

const mcp = (token: string, body: unknown) =>
	call("/mcp", {
		method: "POST",
		headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
		body: JSON.stringify(body),
	});

const pair = async (auth: Record<string, string>) =>
	((await (await call("/device/pair", { method: "POST", headers: auth })).json()) as { code: string }).code;

const reviewedEnabledCall = (path: string, init: RequestInit = {}) =>
	relay.fetch(
		new Request(BASE + path, { redirect: "manual", ...init }),
		{ ...env, PENNYWISE_REVIEWED_WRITES: "YES" } as Env,
		createExecutionContext(),
	);

async function reviewedMcp(token: string, name: string, args: unknown) {
	const response = await reviewedEnabledCall("/mcp", {
		method: "POST",
		headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
		body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }),
	});
	return await response.json() as {
		result?: { isError?: boolean; structuredContent?: { operation_id: string; status: string } };
		error?: { code: number };
	};
}

type ReviewedPacket = {
	type: string; version: number; sessionId: string; id: string; grantId?: string; name?: string;
	idempotencyKey?: string; arguments?: unknown; operationId?: string;
};

async function connectReviewedPhone(auth: Record<string, string>, version: ReviewedVersion = 2) {
	const result = await reviewedEnabledCall("/device/connect", {
		headers: { ...auth, Upgrade: "websocket", "X-PennyWise-Reviewed-Writes": String(version) },
	});
	expect(result.status).toBe(101);
	const ws = result.webSocket!;
	const seen: ReviewedPacket[] = [];
	const frames: ReviewedPacket[] = [];
	const waiting: Array<(frame: ReviewedPacket) => void> = [];
	ws.addEventListener("message", (event) => {
		const packet = JSON.parse(event.data as string) as ReviewedPacket;
		seen.push(packet);
		const listener = waiting.shift();
		if (listener) listener(packet);
		else frames.push(packet);
	});
	ws.accept();
	const next = () => frames.length ? Promise.resolve(frames.shift()!) : new Promise<ReviewedPacket>((resolve) => waiting.push(resolve));
	const ready = await next();
	expect(ready).toMatchObject({ type: "reviewed_ready", version, sessionId: expect.any(String) });
	return { ws, seen, next, sessionId: ready.sessionId, version };
}

const staged = (proposal: ReviewedPacket, operationId: string, status = "pending_confirmation") => ({
	type: "reviewed_staged", version: proposal.version, id: proposal.id, sessionId: proposal.sessionId, operationId, status,
});

describe("versioned iPhone write review", () => {
	it("defaults off and keeps legacy Android tool calls unchanged", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const legacy = await connectPhone(auth);
		const noUpgrade = await call("/device/connect", {
			headers: { ...auth, Upgrade: "websocket", "X-PennyWise-Reviewed-Writes": "2" },
		});
		expect(noUpgrade.status).toBe(403);
		const refused = await reviewedMcp(token!, "propose_create_category", {
			name: "Test Category", idempotency_key: crypto.randomUUID(),
		});
		expect(refused.result?.isError).toBe(true);
		expect(legacy.calls).toHaveLength(0);
		const old = await mcp(token!, {
			jsonrpc: "2.0", id: 1, method: "tools/call", params: { name: "create_category", arguments: { name: "Test Category" } },
		});
		expect(await old.json()).toMatchObject({ result: { content: [{ type: "text", text: "answered create_category" }] } });
		expect(legacy.calls).toHaveLength(1);
		legacy.ws.close();
	});

	it("accepts a stage only on its own socket and acknowledges an operation once on replay", async () => {
		const { deviceId, auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth);
		const available = await reviewedEnabledCall("/mcp", {
			method: "POST",
			headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
			body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list" }),
		});
		const { result: { tools } } = await available.json() as { result: { tools: { name: string }[] } };
		expect(tools.map((tool) => tool.name)).toEqual([
			...TOOLS.filter((tool) => tool.annotations.readOnlyHint).map((tool) => tool.name),
			"propose_create_category", "get_change_status",
		]);
		const direct = await reviewedMcp(token!, "create_category", { name: "Keep for local approval" });
		expect(direct.result?.isError).toBe(true);
		const key = crypto.randomUUID();
		const args = { name: "Fixture Category", is_income: true, idempotency_key: key.toUpperCase() };
		const first = reviewedMcp(token!, "propose_create_category", args);
		const proposed = await phone.next();
		expect(proposed).toMatchObject({
			type: "reviewed_propose", version: 2, sessionId: phone.sessionId, grantId: expect.stringMatching(/^[0-9a-f]{32}$/),
			name: "create_category", idempotencyKey: key, arguments: { name: "Fixture Category", is_income: true },
		});
		const operation = crypto.randomUUID();
		const response = staged(proposed, operation);
		await runInDurableObject(env.PHONE.getByName(deviceId), (instance) => {
			const other = new WebSocketPair()[1];
			return instance.webSocketMessage(other, JSON.stringify(response));
		});
		expect(phone.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(0);
		phone.ws.send(JSON.stringify(response));
		expect(await phone.next()).toMatchObject({
			type: "reviewed_ack", version: 2, sessionId: phone.sessionId, id: proposed.id, operationId: operation,
		});
		expect(await first).toMatchObject({ result: { structuredContent: { operation_id: operation, status: "pending_confirmation" } } });

		const replay = reviewedMcp(token!, "propose_create_category", args);
		const repeated = await phone.next();
		expect(repeated.id).not.toBe(proposed.id);
		expect(repeated.idempotencyKey).toBe(key);
		phone.ws.send(JSON.stringify(staged(repeated, operation)));
		expect(await replay).toMatchObject({ result: { structuredContent: { operation_id: operation } } });
		expect(phone.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(1);

		const collision = reviewedMcp(token!, "propose_create_category", { ...args, name: "Another Fixture Category" });
		const changed = await phone.next();
		phone.ws.send(JSON.stringify(staged(changed, crypto.randomUUID(), "refused")));
		expect((await collision).result?.isError).toBe(true);
		expect(phone.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(1);
		phone.ws.close();
	});

	it("only routes operation status to the grant that staged it", async () => {
		const { auth } = await registerDevice();
		const firstGrant = await signIn(await pair(auth), "Fixture First Connector");
		const otherGrant = await signIn(await pair(auth), "Fixture Other Connector");
		const phone = await connectReviewedPhone(auth);
		const operationId = crypto.randomUUID();
		const proposal = reviewedMcp(firstGrant.token!, "propose_create_category", { name: "Fixture Category", idempotency_key: crypto.randomUUID() });
		const call = await phone.next();
		phone.ws.send(JSON.stringify(staged(call, operationId)));
		await phone.next();
		await proposal;

		const unseen = await reviewedMcp(otherGrant.token!, "get_change_status", { operation_id: operationId });
		expect(unseen.result?.isError).toBe(true);
		expect(unseen.result?.structuredContent).toBeUndefined();
		expect(phone.seen.filter((frame) => frame.type === "reviewed_status")).toHaveLength(0);

		const status = reviewedMcp(firstGrant.token!, "get_change_status", { operation_id: operationId });
		const query = await phone.next();
		expect(query).toMatchObject({ type: "reviewed_status", sessionId: phone.sessionId, grantId: call.grantId, operationId });
		phone.ws.send(JSON.stringify({
			type: "reviewed_status_result", version: 2, id: query.id, sessionId: phone.sessionId, operationId, status: "applied",
		}));
		expect(await status).toMatchObject({ result: { structuredContent: { operation_id: operationId, status: "applied" } } });
		expect(await reviewedMcp(firstGrant.token!, "get_change_status", { operation_id: operationId }))
			.toMatchObject({ result: { structuredContent: { status: "applied" } } });
		expect(phone.seen.filter((frame) => frame.type === "reviewed_status")).toHaveLength(1);
		phone.ws.close();
	});

	it("rejects unbounded tokens and spoofed caller data before forwarding", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth);
		for (const args of [
			{ name: "Fixture", idempotency_key: "text is not a UUID" },
			{ name: "x".repeat(101), idempotency_key: crypto.randomUUID() },
			{ name: "Fixture", idempotency_key: crypto.randomUUID(), grantId: "a".repeat(32) },
			{ name: "Fixture", idempotency_key: crypto.randomUUID(), is_income: 1 },
			{ name: "Fixture\uD800", idempotency_key: crypto.randomUUID() },
			{ name: "\u202EerutxiF", idempotency_key: crypto.randomUUID() },
			{ name: "Fixture \u2066Food\u2069", idempotency_key: crypto.randomUUID() },
		]) expect((await reviewedMcp(token!, "propose_create_category", args)).error?.code).toBe(-32602);
		expect(phone.seen).toHaveLength(1);
		phone.ws.close();
	});

	it("fences the session if the stage acknowledgement cannot be sent", async () => {
		const { deviceId, auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth);
		const stage = reviewedMcp(token!, "propose_create_category", { name: "Fixture", idempotency_key: crypto.randomUUID() });
		const proposal = await phone.next();
		const operationId = crypto.randomUUID();
		await runInDurableObject(env.PHONE.getByName(deviceId), async (instance, state) => {
			const socket = state.getWebSockets()[0];
			Object.defineProperty(socket, "send", {
				configurable: true,
				value: () => { throw new Error("Fixture disconnected transport"); },
			});
			try {
				await instance.webSocketMessage(socket, JSON.stringify(staged(proposal, operationId)));
			} finally {
				Reflect.deleteProperty(socket, "send");
			}
		});
		expect((await stage).result?.isError).toBe(true);
		expect(phone.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(0);
		expect((await reviewedMcp(token!, "get_change_status", { operation_id: operationId })).result?.isError).toBe(true);
	});

	it("revoking a connector fences its pending reviewed proposal", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Fixture Revoked Connector");
		const phone = await connectReviewedPhone(auth);
		const stage = reviewedMcp(token!, "propose_create_category", { name: "Fixture", idempotency_key: crypto.randomUUID() });
		await phone.next();
		const listed = await call("/device/connections", { headers: auth });
		const { connections } = await listed.json() as { connections: { id: string }[] };
		const closed = new Promise<number>((resolve) => phone.ws.addEventListener("close", (event) => resolve(event.code), { once: true }));
		expect((await call(`/device/connections/${connections[0].id}`, { method: "DELETE", headers: auth })).status).toBe(204);
		expect((await stage).result?.isError).toBe(true);
		expect(await closed).toBe(4001);
		expect(phone.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(0);
	});

	it("fences a pending stage when a replacement phone socket connects", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const old = await connectReviewedPhone(auth);
		const stage = reviewedMcp(token!, "propose_create_category", { name: "Fixture", idempotency_key: crypto.randomUUID() });
		await old.next();
		const fresh = await connectReviewedPhone(auth);
		expect(fresh.sessionId).not.toBe(old.sessionId);
		expect((await stage).result?.isError).toBe(true);
		expect(old.seen.filter((frame) => frame.type === "reviewed_ack")).toHaveLength(0);
		fresh.ws.close();
	});

	it("ends a reviewed socket whose session state was lost in a restart", async () => {
		const { deviceId, auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth);
		await runInDurableObject(env.PHONE.getByName(deviceId), (instance) => {
			const state = instance as unknown as { reviewed: { timer: ReturnType<typeof setTimeout> } | null };
			clearTimeout(state.reviewed!.timer);
			state.reviewed = null;
		});
		const closed = new Promise<number>((resolve) => phone.ws.addEventListener("close", (event) => resolve(event.code), { once: true }));
		const stage = await reviewedMcp(token!, "propose_create_category", { name: "Fixture", idempotency_key: crypto.randomUUID() });
		expect(stage.result?.isError).toBe(true);
		expect(await closed).toBe(4001);
		expect(phone.seen.filter((frame) => frame.type === "reviewed_propose")).toHaveLength(0);
		const direct = await reviewedMcp(token!, "create_category", { name: "Fixture" });
		expect(direct.result?.isError).toBe(true);
	});
});

type ListedTool = { name: string; inputSchema: { properties: Record<string, unknown> } };

async function reviewedToolList(token: string): Promise<ListedTool[]> {
	const response = await reviewedEnabledCall("/mcp", {
		method: "POST",
		headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
		body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list" }),
	});
	const { result } = await response.json() as { result: { tools: ListedTool[] } };
	return result.tools;
}

async function reviewedToolNames(token: string): Promise<string[]> {
	return (await reviewedToolList(token)).map((tool) => tool.name);
}

describe("version 3 reviewed merchant aliases", () => {
	it("offers aliases only on a v3 phone and keeps the v2 roster and stage path category-only", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const v2 = await connectReviewedPhone(auth);
		const names = await reviewedToolNames(token!);
		expect(names).toContain("propose_create_category");
		expect(names).toContain("get_change_status");
		expect(names).not.toContain("propose_set_merchant_aliases");
		expect((await reviewedMcp(token!, "propose_set_merchant_aliases", {
			aliases: [{ merchant: "Fixture Merchant", alias: "Fixture Alias" }], idempotency_key: crypto.randomUUID(),
		})).result?.isError).toBe(true);
		expect(v2.seen).toHaveLength(1);

		const v3 = await connectReviewedPhone(auth, 3);
		const upgraded = await reviewedToolNames(token!);
		expect(upgraded).toEqual([...names.slice(0, -1), "propose_set_merchant_aliases", "get_change_status"]);
		expect(upgraded).not.toContain("set_merchant_aliases");
		expect((await reviewedMcp(token!, "set_merchant_aliases", {
			aliases: [{ merchant: "Fixture Merchant", alias: "Fixture Alias" }],
		})).result?.isError).toBe(true);
		expect(v3.seen).toHaveLength(1);
		v3.ws.close();
	});

	it("forwards complete v3 batches under a live grant and acknowledges one operation only", async () => {
		const { auth } = await registerDevice();
		const grant = await signIn(await pair(auth), "Fixture Review Connector");
		const other = await signIn(await pair(auth), "Fixture Other Connector");
		const phone = await connectReviewedPhone(auth, 3);
		const key = crypto.randomUUID();
		const aliases = [{ merchant: "Fixture Café", alias: "Fixture Bakery" }, { merchant: "Fixture Vendor", alias: "" }];
		const requested = reviewedMcp(grant.token!, "propose_set_merchant_aliases", { aliases, idempotency_key: key });
		const call = await phone.next();
		expect(call).toMatchObject({
			type: "reviewed_propose", version: 3, sessionId: phone.sessionId,
			idempotencyKey: key, name: "set_merchant_aliases", arguments: { aliases },
		});
		const operationId = crypto.randomUUID();
		phone.ws.send(JSON.stringify({ ...staged(call, crypto.randomUUID()), version: 2 }));
		phone.ws.send(JSON.stringify(staged(call, operationId)));
		expect(await phone.next()).toMatchObject({
			type: "reviewed_ack", version: 3, sessionId: phone.sessionId, id: call.id, operationId,
		});
		expect(await requested).toMatchObject({ result: { structuredContent: { operation_id: operationId, status: "pending_confirmation" } } });

		expect((await reviewedMcp(other.token!, "get_change_status", { operation_id: operationId })).result?.isError).toBe(true);
		expect((await reviewedMcp(grant.token!, "propose_create_category", { name: "Fixture Category", idempotency_key: key })).result?.isError).toBe(true);
		expect(phone.seen.filter((packet) => packet.type === "reviewed_propose")).toHaveLength(1);

		const status = reviewedMcp(grant.token!, "get_change_status", { operation_id: operationId });
		const query = await phone.next();
		expect(query).toMatchObject({ type: "reviewed_status", version: 3, sessionId: phone.sessionId, grantId: call.grantId, operationId });
		phone.ws.send(JSON.stringify({
			type: "reviewed_status_result", version: 2, sessionId: phone.sessionId, id: query.id, operationId, status: "refused",
		}));
		phone.ws.send(JSON.stringify({
			type: "reviewed_status_result", version: 3, sessionId: phone.sessionId, id: query.id, operationId, status: "applied",
		}));
		expect(await status).toMatchObject({ result: { structuredContent: { operation_id: operationId, status: "applied" } } });

		const repeated = reviewedMcp(grant.token!, "propose_set_merchant_aliases", { aliases, idempotency_key: key });
		const replay = await phone.next();
		expect(replay.idempotencyKey).toBe(key);
		phone.ws.send(JSON.stringify(staged(replay, operationId, "applied")));
		expect(await repeated).toMatchObject({ result: { structuredContent: { operation_id: operationId, status: "applied" } } });
		expect(phone.seen.filter((packet) => packet.type === "reviewed_ack")).toHaveLength(1);
		phone.ws.close();
	});

	it("checks batch bounds, exact row fields and UTF-16 text before forwarding", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 3);
		const complete = { merchant: "Fixture Vendor", alias: "Fixture Alias" };
		for (const aliases of [
			[], Array.from({ length: 21 }, () => complete), complete, [null], [{ merchant: "Fixture" }],
			[{ ...complete, merchant: "   " }], [{ ...complete, alias: "   " }],
			[{ ...complete, alias: null }], [{ ...complete, alias: false }],
			[{ ...complete, alias: "😀".repeat(51) }], [{ ...complete, merchant: "😀".repeat(51) }],
			[{ ...complete, alias: "Fixture\nLine" }], [{ ...complete, private_note: "Fixture extra field" }],
		]) {
			const result = await reviewedMcp(token!, "propose_set_merchant_aliases", { aliases, idempotency_key: crypto.randomUUID() });
			expect(result.error?.code).toBe(-32602);
		}
		expect((await reviewedMcp(token!, "propose_set_merchant_aliases", {
			aliases: [complete], idempotency_key: "not an opaque UUID",
		})).error?.code).toBe(-32602);
		expect(phone.seen).toHaveLength(1);

		const aliases = Array.from({ length: 20 }, (_, i) => ({ merchant: `Fixture ${i}`, alias: i === 0 ? "😀".repeat(50) : "" }));
		const boundary = reviewedMcp(token!, "propose_set_merchant_aliases", { aliases, idempotency_key: crypto.randomUUID() });
		const call = await phone.next();
		expect(call.arguments).toEqual({ aliases });
		phone.ws.send(JSON.stringify(staged(call, crypto.randomUUID(), "refused")));
		expect(await boundary).toMatchObject({ result: { structuredContent: { status: "refused" } } });
		phone.ws.close();
	});

	it("fences pending aliases if the phone explicitly reconnects in category-only v2 mode", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const v3 = await connectReviewedPhone(auth, 3);
		const aliases = [{ merchant: "Fixture Merchant", alias: "" }];
		const key = crypto.randomUUID();
		const pending = reviewedMcp(token!, "propose_set_merchant_aliases", { aliases, idempotency_key: key });
		await v3.next();
		const v2 = await connectReviewedPhone(auth, 2);
		expect(v2.sessionId).not.toBe(v3.sessionId);
		expect((await pending).result?.isError).toBe(true);
		expect(v3.seen.filter((packet) => packet.type === "reviewed_ack")).toHaveLength(0);
		expect((await reviewedMcp(token!, "propose_set_merchant_aliases", { aliases, idempotency_key: key })).result?.isError).toBe(true);
		expect(v2.seen).toHaveLength(1);
		const category = reviewedMcp(token!, "propose_create_category", { name: "Fixture Category", idempotency_key: key });
		const call = await v2.next();
		expect(call).toMatchObject({ type: "reviewed_propose", version: 2, name: "create_category" });
		v2.ws.send(JSON.stringify(staged(call, crypto.randomUUID(), "refused")));
		expect(await category).toMatchObject({ result: { structuredContent: { status: "refused" } } });
		v2.ws.close();
	});
});

describe("version 4 reviewed transaction edits", () => {
	it("stages only on a v4 phone and forwards all editable metadata with the original string IDs", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const v3 = await connectReviewedPhone(auth, 3);
		const updates = [
			{ id: "9223372036854775807", category: "Groceries", tags: ["Fixture Tag"], excluded_from_analytics: true },
			{ id: "34", tags: [], excluded_from_analytics: false },
		];
		const args = { updates, idempotency_key: crypto.randomUUID() };
		expect(await reviewedToolNames(token!)).not.toContain("propose_update_transactions");
		expect((await reviewedMcp(token!, "propose_update_transactions", args)).result?.isError).toBe(true);
		expect(v3.seen).toHaveLength(1);

		const v4 = await connectReviewedPhone(auth, 4);
		expect(await reviewedToolNames(token!)).toContain("propose_update_transactions");
		const operation = reviewedMcp(token!, "propose_update_transactions", args);
		const frame = await v4.next();
		expect(frame).toMatchObject({ type: "reviewed_propose", version: 4, name: "update_transactions", arguments: { updates } });
		const operationId = crypto.randomUUID();
		v4.ws.send(JSON.stringify(staged(frame, operationId)));
		expect(await v4.next()).toMatchObject({ type: "reviewed_ack", version: 4, operationId });
		expect((await operation).result?.structuredContent).toEqual({ operation_id: operationId, status: "pending_confirmation" });
		v4.ws.close();
	});

	it("rejects noncanonical IDs, duplicate rows, invalid tags and fields that the app cannot change", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 4);
		const invalid = [
			[{ id: "01", category: "Groceries" }],
			[{ id: "9223372036854775808", tags: [] }],
			[{ id: 1, tags: [] }],
			[{ id: "1" }],
			[{ id: "1", amount: 100 }],
			[{ id: "1", tags: [" "] }],
			[{ id: "1", excluded_from_analytics: "false" }],
			[{ id: "1", tags: [] }, { id: "1", category: "Groceries" }],
		];
		for (const updates of invalid) {
			expect((await reviewedMcp(token!, "propose_update_transactions", { updates, idempotency_key: crypto.randomUUID() })).error?.code).toEqual(-32602);
		}
		expect(phone.seen).toHaveLength(1);
		phone.ws.close();
	});
});

describe("version 5 reviewed budget and goal changes", () => {
	const examples = [
		["create_budget", {
			name: "Fixture Budget", limit: "180.500", currency: "JOD", period: "weekly", week_start_day: 1,
			categories: [{ name: "Groceries", limit: "45.250" }], rollover: true,
		}],
		["update_budget", { id: "71", limit: "200.125", categories: [], period: "one_time", start_date: "2028-02-28", end_date: "2028-02-29" }],
		["delete_budget", { id: "71" }],
		["create_goal", { name: "Fixture Goal", target_amount: "100.125", already_saved: "0.000", currency: "JOD", deadline: "2028-02-29" }],
		["update_goal", { id: "4294967296123456", name: "Updated Fixture Goal", deadline: "2028-06-01" }],
		["delete_goal", { id: "4294967296123456" }],
	] as const;

	it("offers planning reviews only in v5 and stages each operation with exact values", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const older = await connectReviewedPhone(auth, 4);
		const before = await reviewedToolNames(token!);
		for (const [name, args] of examples) {
			expect(before).not.toContain(`propose_${name}`);
			expect((await reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() })).result?.isError).toBe(true);
		}
		expect(older.seen).toHaveLength(1);
		const phone = await connectReviewedPhone(auth, 5);
		const after = await reviewedToolNames(token!);
		for (const [name, args] of examples) {
			expect(after).toContain(`propose_${name}`);
			expect(after).not.toContain(name);
			const future = reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() });
			const proposal = await phone.next();
			expect(proposal).toMatchObject({ type: "reviewed_propose", version: 5, name, arguments: args });
			const operationId = crypto.randomUUID();
			phone.ws.send(JSON.stringify(staged(proposal, operationId)));
			expect(await phone.next()).toMatchObject({ type: "reviewed_ack", version: 5, operationId });
			expect((await future).result?.structuredContent).toEqual({ operation_id: operationId, status: "pending_confirmation" });
		}
		phone.ws.close();
	});

	it("refuses untagged amounts outside the decimal syntax, invalid civil dates and unsupported changes", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 5);
		const invalid = [
			["create_budget", { name: "Fixture Budget" }],
			["create_budget", { name: "Fixture Budget", limit: 125.25 }],
			["create_budget", { name: "Fixture Budget", limit: "10,000", currency: "USD" }],
			["create_budget", { name: "Fixture Budget", limit: "100", rollover: "false" }],
			["update_budget", { id: "7", currency: "USD", limit: "100" }],
			["update_budget", { id: "7", categories: [{ name: "Food", limit: "-1" }] }],
			["create_goal", { name: "Fixture Goal", target_amount: "1e3" }],
			["create_goal", { name: "Fixture Goal", target_amount: "100", deadline: "2026-02-29" }],
			["update_goal", { id: "007", target_amount: "100" }],
			["update_goal", { id: "7", already_saved: "0" }],
			["update_goal", { id: "7" }],
			["delete_goal", { id: "7", confirm: true }],
		] as const;
		for (const [name, args] of invalid) {
			expect((await reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() })).error?.code).toBe(-32602);
		}
		expect(phone.seen).toHaveLength(1);
		phone.ws.close();
	});
});

describe("version 6 reviewed merchant categorization and rule changes", () => {
	const conditions = [
		{ field: "MERCHANT", operator: "STARTS_WITH", value: "Fixture Market" },
		{ field: "BANK_NAME", operator: "EQUALS", value: "Fixture Bank", logicalOperator: "OR" },
	];
	const actions = [{ field: "CATEGORY", actionType: "SET", value: "Groceries" }];
	const examples = [
		["categorize_merchants", { mappings: [{ merchant: "Fixture Market", category: "Groceries", from_category: "Shopping" }] }],
		["create_rule", { name: "Fixture rule", priority: 2, conditions, actions, apply_to_past: "uncategorized" }],
		["update_rule", { id: "rule_fixture", name: "Revised fixture rule", priority: 3 }],
		["delete_rule", { id: "rule_fixture" }],
	] as const;

	it("keeps v5 compatibility and stages v6 operations without calling a legacy write", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const older = await connectReviewedPhone(auth, 5);
		const before = await reviewedToolNames(token!);
		expect(before).toContain("propose_create_budget");
		for (const [name, args] of examples) {
			expect(before).not.toContain(`propose_${name}`);
			expect((await reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() })).result?.isError).toBe(true);
		}
		expect(older.seen).toHaveLength(1);
		const phone = await connectReviewedPhone(auth, 6);
		const after = await reviewedToolNames(token!);
		expect(after).toContain("propose_create_budget");
		for (const [name, args] of examples) {
			expect(after).toContain(`propose_${name}`);
			expect(after).not.toContain(name);
			expect((await reviewedMcp(token!, name, args)).result?.isError).toBe(true);
			const future = reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() });
			const proposal = await phone.next();
			expect(proposal).toMatchObject({ type: "reviewed_propose", version: 6, name, arguments: args });
			const operationId = crypto.randomUUID();
			phone.ws.send(JSON.stringify(staged(proposal, operationId)));
			expect(await phone.next()).toMatchObject({ type: "reviewed_ack", version: 6, operationId });
			expect((await future).result?.structuredContent).toEqual({ operation_id: operationId, status: "pending_confirmation" });
		}
		phone.ws.close();
	});

	it("rejects private fields, invalid rule shapes and ambiguous merchant requests", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 6);
		const rule = { name: "Fixture rule", conditions, actions };
		const mapping = { merchant: "Fixture Market", category: "Groceries" };
		const invalid = [
			["categorize_merchants", { mappings: [mapping, { ...mapping, merchant: " Fixture Market" }] }],
			["categorize_merchants", { mappings: [{ ...mapping, from_category: "" }] }],
			["categorize_merchants", { mappings: [{ ...mapping, transaction_ids: ["1"] }] }],
			["create_rule", { ...rule, description: "Unsupported field" }],
			["create_rule", { ...rule, conditions: [{ field: "SMS_TEXT", operator: "CONTAINS", value: "Fixture" }] }],
			["create_rule", { ...rule, conditions: [{ field: "NARRATION", operator: "EQUALS", value: "Fixture" }] }],
			["create_rule", { ...rule, conditions: [{ field: "TYPE", operator: "STARTS_WITH", value: "EXPENSE" }] }],
			["create_rule", { ...rule, conditions: [{ field: "TYPE", operator: "EQUALS", value: "INVALID" }] }],
			["create_rule", { ...rule, conditions: [{ field: "MERCHANT", operator: "CONTAINS", value: "\u202EerutxiF" }] }],
			["create_rule", { ...rule, actions: [{ field: "TYPE", actionType: "SET", value: "INCOME" }], apply_to_past: "all" }],
			["create_rule", { ...rule, actions: [...actions, ...actions] }],
			["create_rule", { ...rule, actions: [{ field: "CATEGORY", actionType: "BLOCK", value: "" }] }],
			["update_rule", { id: "rule_fixture" }],
			["update_rule", { id: "rule_fixture", priority: 2147483648 }],
			["delete_rule", { id: "rule_fixture", confirm: true }],
		] as const;
		for (const [name, args] of invalid) {
			expect((await reviewedMcp(token!, `propose_${name}`, { ...args, idempotency_key: crypto.randomUUID() })).error?.code).toBe(-32602);
		}
		expect(phone.seen).toHaveLength(1);
		phone.ws.close();
	});
});

describe("version 7 reviewed transaction-type budget buckets", () => {
	const ordinary = { name: "Investments", limit: "12.050" };
	const typed = { name: "Investments", match_type: "INVESTMENT", limit: "75.005" };
	const create = {
		name: "Fixture Budget", limit: "87.055", currency: "JOD", categories: [ordinary, typed],
	};
	const update = { id: "71", categories: [ordinary, { name: typed.name, match_type: typed.match_type }] };
	const budgetTools = ["propose_create_budget", "propose_update_budget"];

	it("advertises typed buckets only on v7 while preserving the Android and v5/v6 schemas", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 7);
		const v7 = await reviewedToolList(token!);
		for (const name of budgetTools) {
			const categories = v7.find((tool) => tool.name === name)?.inputSchema.properties.categories;
			expect(categories).toMatchObject({
				type: "array", maxItems: 50,
				items: { required: ["name"], additionalProperties: false, properties: { match_type: { enum: ["INVESTMENT"] } } },
			});
		}
		expect(v7.map((tool) => tool.name)).toContain("propose_update_rule");

		for (const version of [5, 6] as const) {
			const older = await connectReviewedPhone(auth, version);
			const tools = await reviewedToolList(token!);
			for (const name of budgetTools) {
				const categories = tools.find((tool) => tool.name === name)?.inputSchema.properties.categories;
				const legacy = TOOLS.find((tool) => tool.name === name.slice("propose_".length));
				expect(categories).toEqual((legacy!.inputSchema.properties as Record<string, unknown>).categories);
			}
			expect((await reviewedMcp(token!, budgetTools[0], { ...create, idempotency_key: crypto.randomUUID() })).result?.isError).toBe(true);
			expect((await reviewedMcp(token!, budgetTools[1], { ...update, idempotency_key: crypto.randomUUID() })).result?.isError).toBe(true);
			expect(older.seen).toHaveLength(1);

			const ordinaryUpdate = { id: "71", categories: [ordinary] };
			const response = reviewedMcp(token!, budgetTools[1], { ...ordinaryUpdate, idempotency_key: crypto.randomUUID() });
			const forwarded = await older.next();
			expect(forwarded).toMatchObject({ type: "reviewed_propose", version, name: "update_budget", arguments: ordinaryUpdate });
			const operationId = crypto.randomUUID();
			older.ws.send(JSON.stringify(staged(forwarded, operationId)));
			expect(await older.next()).toMatchObject({ type: "reviewed_ack", version, operationId });
			expect((await response).result?.structuredContent?.status).toBe("pending_confirmation");
			older.ws.close();
		}
		expect(phone.seen).toHaveLength(1);
	});

	it("stages exact mixed bucket payloads, budget metadata and deletion for phone approval", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 7);
		const operations = [
			["create_budget", create],
			["update_budget", update],
			["update_budget", { id: "71", name: "Renamed Fixture Budget" }],
			["delete_budget", { id: "71" }],
		] as const;
		expect((await reviewedMcp(token!, "create_budget", create)).result?.isError).toBe(true);
		for (const [operation, args] of operations) {
			const idempotencyKey = crypto.randomUUID();
			const response = reviewedMcp(token!, `propose_${operation}`, { ...args, idempotency_key: idempotencyKey });
			const proposal = await phone.next();
			expect(proposal).toMatchObject({
				type: "reviewed_propose", version: 7, sessionId: phone.sessionId, name: operation,
				idempotencyKey, grantId: expect.stringMatching(/^[0-9a-f]{32}$/),
			});
			expect(proposal.arguments).toEqual(args);
			const operationId = crypto.randomUUID();
			phone.ws.send(JSON.stringify(staged(proposal, operationId)));
			expect(await phone.next()).toMatchObject({ type: "reviewed_ack", version: 7, sessionId: phone.sessionId, id: proposal.id, operationId });
			expect((await response).result?.structuredContent).toEqual({ operation_id: operationId, status: "pending_confirmation" });
		}
		phone.ws.close();
	});

	it("refuses unsupported or repeated types and malformed typed fields before staging", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectReviewedPhone(auth, 7);
		for (const categories of [
			[typed, { ...typed, name: "Other Fixture Name" }],
			[{ ...typed, match_type: "INCOME" }],
			[{ ...typed, match_type: "investment" }],
			[{ ...typed, match_type: null }],
			[{ ...typed, match_type: "" }],
			[{ ...typed, match_type: false }],
			[{ ...typed, name: " " }],
			[{ ...typed, limit: 75.005 }],
			[{ ...typed, limit: "1e5" }],
			[{ ...typed, currency: "USD" }],
		]) {
			const refusal = await reviewedMcp(token!, "propose_update_budget", { ...update, categories, idempotency_key: crypto.randomUUID() });
			expect(refusal.error?.code).toBe(-32602);
		}
		expect(phone.seen).toHaveLength(1);
		phone.ws.close();
	});
});

describe("AI relay", () => {
	it("passes a tool call from an AI app to the phone and back", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));

		const init = (await (await mcp(token!, { jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2025-06-18" } })).json()) as any;
		expect(init.result.protocolVersion).toBe("2025-06-18");
		// The connector's picture: named in serverInfo and served from this host.
		const icon = init.result.serverInfo.icons[0].src as string;
		expect(new URL(icon).pathname).toBe("/icon.png");
		for (const path of ["/icon.png", "/favicon.ico"]) {
			const res = await call(path);
			expect(res.status).toBe(200);
			expect(res.headers.get("Content-Type")).toMatch(/^image\//);
		}
		const list = (await (await mcp(token!, { jsonrpc: "2.0", id: 2, method: "tools/list" })).json()) as any;
		expect(list.result.tools.map((t: { name: string }) => t.name)).toContain("spending_summary");

		// No AI session yet: the AI is told how to connect.
		const offline = (await (await mcp(token!, { jsonrpc: "2.0", id: 3, method: "tools/call", params: { name: "list_accounts" } })).json()) as any;
		expect(offline.result.isError).toBe(true);
		expect(offline.result.content[0].text).toContain("start an AI session");

		const phone = await connectPhone(auth);
		const res = (await (await mcp(token!, { jsonrpc: "2.0", id: 4, method: "tools/call", params: { name: "spending_summary", arguments: { from: "2026-09-01", to: "2026-09-30" } } })).json()) as any;
		expect(res.result.content[0].text).toBe("answered spending_summary");
		expect(phone.calls[0]).toMatchObject({ type: "call", name: "spending_summary", arguments: { from: "2026-09-01", to: "2026-09-30" } });
		phone.ws.close();
	});

	it("advertises the budget and goal tools with the right write hints and closed schemas", () => {
		const by = (n: string) => TOOLS.find((t) => t.name === n) as any;
		for (const n of ["list_budgets", "list_goals"]) expect(by(n).annotations.readOnlyHint).toBe(true);
		for (const n of ["create_budget", "update_budget", "delete_budget", "create_goal", "update_goal", "delete_goal"]) {
			expect(by(n).annotations.readOnlyHint).toBe(false);
			expect(by(n).description).toContain("Let AI apps make changes");
			expect(by(n).inputSchema.additionalProperties).toBe(false);
		}
		for (const n of ["delete_budget", "delete_goal"]) expect(by(n).annotations.destructiveHint).toBe(true);
		for (const n of ["create_budget", "create_goal"]) expect(by(n).annotations.idempotentHint).toBe(false);
		for (const n of ["update_budget", "delete_budget"]) expect(by(n).inputSchema.required).toEqual(["id"]);
		expect(by("create_budget").inputSchema.required).toEqual(["name", "limit"]);
		expect(by("create_goal").inputSchema.required).toEqual(["name", "target_amount"]);
		expect(Object.keys(by("update_goal").inputSchema.properties)).not.toContain("already_saved");
	});

	it("passes budget and goal calls to the phone", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const phone = await connectPhone(auth);
		const args = { id: "7", limit: "1500.50" };
		for (const name of ["list_budgets", "update_budget", "delete_goal"]) {
			const res = (await (await mcp(token!, { jsonrpc: "2.0", id: 9, method: "tools/call", params: { name, arguments: args } })).json()) as any;
			expect(res.result.content[0].text).toBe(`answered ${name}`);
		}
		expect(phone.calls.map((c) => c.name)).toEqual(["list_budgets", "update_budget", "delete_goal"]);
		phone.ws.close();
	});

	it("needs a valid token, a known tool, and accepts notifications", async () => {
		expect((await mcp("not-a-token", { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(401);
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const bad = (await (await mcp(token!, { jsonrpc: "2.0", id: 1, method: "tools/call", params: { name: "delete_everything" } })).json()) as any;
		expect(bad.error.code).toBe(-32602);
		expect((await mcp(token!, { jsonrpc: "2.0", method: "notifications/initialized" })).status).toBe(202);
	});

	it("rejects a wrong pairing code and a used one", async () => {
		const { auth } = await registerDevice();
		const code = await pair(auth);
		const wrong = code === "000000" ? "111111" : "000000";
		expect((await signIn(wrong)).status).toBe(400);
		expect((await signIn(code)).status).toBe(302);
		expect((await signIn(code)).status).toBe(400); // single use
	});

	it("lets only one of two simultaneous sign-ins use a code", async () => {
		const { auth } = await registerDevice();
		const code = await pair(auth);
		const statuses = (await Promise.all([signIn(code), signIn(code)])).map((r) => r.status).sort();
		expect(statuses).toEqual([302, 400]);
	});

	it("lists AI connections and revoking one cuts its token off", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Claude");
		const { connections } = (await (await call("/device/connections", { headers: auth })).json()) as any;
		expect(connections).toHaveLength(1);
		expect(connections[0].clientName).toBe("Claude");
		expect((await call(`/device/connections/${connections[0].id}`, { method: "DELETE", headers: auth })).status).toBe(204);
		expect((await mcp(token!, { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(401);
	});

	it("asks the AI app to sign in again once its phone has been silent for 30 days", async () => {
		const { deviceId, auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Claude");
		expect((await mcp(token!, { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(200); // offline but recent: fine

		await runInDurableObject(env.PHONE.getByName(deviceId), (_phone, state) => {
			state.storage.sql.exec("UPDATE device SET last_seen = ?", Date.now() - 31 * 24 * 60 * 60 * 1000);
		});
		const res = await mcp(token!, { jsonrpc: "2.0", id: 2, method: "tools/list" });
		expect(res.status).toBe(401);
		expect(res.headers.get("WWW-Authenticate")).toContain("resource_metadata=");
		const { connections } = (await (await call("/device/connections", { headers: auth })).json()) as any;
		expect(connections).toHaveLength(0);

		// Pairing again proves the phone is alive, so the new connection works before any AI session.
		await runInDurableObject(env.PHONE.getByName(deviceId), (_phone, state) => {
			state.storage.sql.exec("UPDATE device SET last_seen = ?", Date.now() - 31 * 24 * 60 * 60 * 1000);
		});
		const again = await signIn(await pair(auth), "Claude");
		expect((await mcp(again.token!, { jsonrpc: "2.0", id: 3, method: "tools/list" })).status).toBe(200);
	});

	it("refuses device routes without the device secret", async () => {
		const { deviceId } = await registerDevice();
		const forged = { Authorization: `Device ${deviceId}.${"x".repeat(43)}` };
		expect((await call("/device/pair", { method: "POST", headers: forged })).status).toBe(401);
		expect((await call("/device/connect", { headers: { ...forged, Upgrade: "websocket" } })).status).toBe(401);
	});
});

describe("dashboard", () => {
	it("is served with a strict content security policy", async () => {
		const res = await call("/dashboard/");
		expect(res.status).toBe(200);
		expect(await res.text()).toContain("PennyWise Dashboard");
		expect(res.headers.get("Content-Security-Policy")).toContain("frame-ancestors 'none'");
	});

	it("replaces an earlier dashboard sign-in instead of adding another connection", async () => {
		const { auth } = await registerDevice();
		const dashboard = await registerClient("PennyWise dashboard"); // the page keeps its client id in localStorage
		await signIn(await pair(auth), "PennyWise dashboard", dashboard);
		await signIn(await pair(auth), "PennyWise dashboard", dashboard);
		await signIn(await pair(auth), "Claude");
		const { connections } = (await (await call("/device/connections", { headers: auth })).json()) as any;
		expect(connections.map((c: any) => c.clientName).sort()).toEqual(["Claude", "PennyWise dashboard"]);
	});
});

describe("older apps behind the relay", () => {
	const answer = (body: object) => ({ content: [{ type: "text" as const, text: JSON.stringify(body) }] });

	it("refuses create_rule and update_rule with a condition on SMS text or a note, and passes the rest", () => {
		for (const name of ["create_rule", "update_rule"]) {
			for (const field of ["SMS_TEXT", "NARRATION"]) {
				const out = refuseHiddenConditions(name, { conditions: [{ field: "MERCHANT" }, { field, operator: "CONTAINS", value: "x" }] });
				expect(out?.isError).toBe(true);
				expect(out?.content[0].text).toContain("hidden from AI apps");
			}
			expect(refuseHiddenConditions(name, { conditions: [{ field: "MERCHANT", operator: "CONTAINS", value: "x" }] })).toBeNull();
			for (const conditions of ["SMS_TEXT", { field: "SMS_TEXT" }, [null, 3, "NARRATION"], []]) expect(refuseHiddenConditions(name, { conditions })).toBeNull();
			expect(refuseHiddenConditions(name, null)).toBeNull();
			expect(refuseHiddenConditions(name, undefined)).toBeNull();
		}
		expect(refuseHiddenConditions("preview_rule", { conditions: [{ field: "SMS_TEXT" }] })).toBeNull();
	});

	it("refuses a rule that writes a note, and hides note condition text an older app lists", () => {
		const out = refuseHiddenConditions("create_rule", { conditions: [{ field: "MERCHANT" }], actions: [{ field: "NARRATION", actionType: "SET", value: "x" }] });
		expect(out?.content[0].text).toContain("write a transaction's note");
		expect(refuseHiddenConditions("update_rule", { actions: [{ field: "CATEGORY", actionType: "SET", value: "Food" }] })).toBeNull();
		const listed = (value: string) => ({ content: [{ type: "text" as const, text: JSON.stringify({ rules: [{ name: "N", conditions: [{ field: "NARRATION", value }, { field: "MERCHANT", value: "cafe" }], actions: [{ field: "NARRATION", actionType: "SET", value }] }] }) }] });
		const shown = hideNoteConditions("list_rules", listed("my private note"));
		expect(shown.content[0].text).not.toContain("my private note");
		expect(shown.content[0].text).toContain("(note hidden)");
		expect(shown.content[0].text).toContain("cafe");
		const already = listed("(note hidden)");
		expect(hideNoteConditions("list_rules", already)).toBe(already);
		const other = listed("my private note");
		expect(hideNoteConditions("search_transactions", other)).toBe(other);
	});

	it("refuses dry_run on create_rule and update_rule, and nothing else", () => {
		for (const name of ["create_rule", "update_rule"]) {
			const out = refuseDryRun(name, { dry_run: false });
			expect(out?.isError).toBe(true);
			expect(out?.content[0].text).toContain("preview_rule");
		}
		expect(refuseDryRun("create_rule", { name: "x" })).toBeNull();
		expect(refuseDryRun("preview_rule", { dry_run: true })).toBeNull();
		expect(refuseDryRun("create_rule", undefined)).toBeNull();
	});

	it("says so when an older app created the rule but applied nothing", () => {
		const out = requireAppliedToPast("create_rule", { apply_to_past: "all" }, answer({ created: "Cafe" }));
		expect(out.isError).toBeFalsy();
		expect(out.content[0].text).toContain('"created":"Cafe"');
		expect(out.content[0].text).toContain("needs a newer version of the PennyWise app");
	});

	it("passes results that are counted, errors, or not asked to apply", () => {
		const counted = answer({ created: "Cafe", past_transactions_updated: 0 });
		expect(requireAppliedToPast("create_rule", { apply_to_past: "all" }, counted)).toBe(counted);
		const created = answer({ created: "Cafe" });
		expect(requireAppliedToPast("create_rule", { apply_to_past: "none" }, created)).toBe(created);
		expect(requireAppliedToPast("create_rule", {}, created)).toBe(created);
		const failed = { ...created, isError: true };
		expect(requireAppliedToPast("create_rule", { apply_to_past: "all" }, failed)).toBe(failed);
		expect(requireAppliedToPast("update_rule", { apply_to_past: "all" }, created)).toBe(created);
		const pastFailed = answer({ created: "Cafe", past_error: "failed" });
		expect(requireAppliedToPast("create_rule", { apply_to_past: "all" }, pastFailed)).toBe(pastFailed);
	});
});

describe("requireFilterEcho", () => {
	const answer = (body: object) => ({ content: [{ type: "text" as const, text: JSON.stringify(body) }] });
	const args = { from: "2026-09-01", to: "2026-09-30", exclude_categories: ["Shopping"] };

	it("refuses an unfiltered answer to a filtered request", () => {
		const out = requireFilterEcho("spending_summary", args, answer({ grand_total: [] }));
		expect(out.isError).toBe(true);
		expect(out.content[0].text).toContain("needs a newer version of the PennyWise app");
	});

	it("passes an answer that echoes the filters", () => {
		const result = answer({ grand_total: [], filters: { tag: [], exclude_categories: ["Shopping"], exclude_tags: [] } });
		expect(requireFilterEcho("search_transactions", args, result)).toBe(result);
	});

	it("passes an answer when no filter was asked for", () => {
		const result = answer({ grand_total: [] });
		expect(requireFilterEcho("spending_summary", { from: "2026-09-01", to: "2026-09-30", exclude_tags: [] }, result)).toBe(result);
		expect(requireFilterEcho("list_accounts", args, result)).toBe(result);
		// Not names to the app either: numbers, nested lists, blanks.
		for (const tag of [5, true, [["Trip"]], [1, null, ""], "  ", "\ufeff", "\u001f", "\u0085", "\u180e"]) {
			expect(requireFilterEcho("spending_summary", { tag }, result)).toBe(result);
		}
	});
});
