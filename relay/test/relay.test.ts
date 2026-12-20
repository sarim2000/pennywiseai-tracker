import { createHash, randomUUID } from "node:crypto";
import path from "node:path";
import { serve } from "@hono/node-server";
import { exportJWK, generateKeyPair, SignJWT } from "jose";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import WebSocket from "ws";
import { RelayDb, SqliteRelayStore } from "../src/db.js";
import { PhoneHub } from "../src/hub.js";
import { createRelayApp } from "../src/index.js";
import { isDisallowedIp, ssrfSafeFetch, type SafeFetcher } from "../src/ssrf.js";

const REDIRECT = "https://client.test/callback";

let baseUrl = "";
let db: RelayDb;
let hub: PhoneHub;
let server: ReturnType<typeof serve>;
let closeRelay: () => void;
const cimdDocs = new Map<string, string>();

const testFetcher: SafeFetcher = async (url) => {
	const body = cimdDocs.get(url);
	if (!body) return { status: 404, headers: {} as Record<string, string>, body: "Not found" };
	return { status: 200, headers: { "cache-control": "max-age=60" }, body };
};

beforeAll(async () => {
	db = new RelayDb(":memory:");
	hub = new PhoneHub();
	const publicDir = path.resolve(import.meta.dirname, "../public");

	let relay!: ReturnType<typeof createRelayApp>;
	await new Promise<void>((resolve) => {
		server = serve({ fetch: (req, env) => relay.app.fetch(req, env), port: 0, hostname: "127.0.0.1" }, (info) => {
			baseUrl = `http://127.0.0.1:${info.port}`;
			relay = createRelayApp({
				baseUrl,
				db: new SqliteRelayStore(db),
				hub,
				publicDir,
				trustProxy: true,
				fetcher: testFetcher,
			});
			closeRelay = relay.close;
			server.on("upgrade", relay.handleUpgrade);
			resolve();
		});
	});
});

afterAll(async () => {
	closeRelay?.();
	await new Promise<void>((resolve) => server.close(() => resolve()));
	db.close();
});

const call = (reqPath: string, init: RequestInit = {}) =>
	fetch(baseUrl + reqPath, { redirect: "manual", ...init });

const randomIp = () => `10.0.${Math.floor(Math.random() * 250)}.${Math.floor(Math.random() * 250)}`;

async function registerDevice() {
	const res = await call("/device", { method: "POST", headers: { "X-Forwarded-For": randomIp() } });
	expect(res.status).toBe(201);
	const { deviceId, secret } = (await res.json()) as { deviceId: string; secret: string };
	return { deviceId, auth: { Authorization: `Device ${deviceId}.${secret}` } };
}

/** A fake phone: answers every tool call with the tool name it was asked for. */
async function connectPhone(auth: Record<string, string>) {
	const wsUrl = baseUrl.replace(/^http/, "ws") + "/device/connect";
	const ws = new WebSocket(wsUrl, { headers: auth });
	await new Promise<void>((resolve, reject) => {
		ws.once("open", () => resolve());
		ws.once("error", reject);
	});
	const calls: { name: string; arguments: unknown }[] = [];
	const closed = new Promise<{ code: number; reason: string }>((resolve) => {
		ws.once("close", (code, reason) => resolve({ code, reason: reason.toString() }));
	});
	ws.on("message", (data) => {
		const raw = data.toString();
		if (raw === "pong") return;
		const msg = JSON.parse(raw);
		calls.push(msg);
		ws.send(
			JSON.stringify({
				type: "result",
				id: msg.id,
				result: { content: [{ type: "text", text: `answered ${msg.name}` }] },
			}),
		);
	});
	return { ws, calls, closed };
}

const b64url = (bytes: Uint8Array) => Buffer.from(bytes).toString("base64url");

async function registerClient(clientName: string) {
	const reg = await call("/oauth/register", {
		method: "POST",
		headers: { "Content-Type": "application/json" },
		body: JSON.stringify({ redirect_uris: [REDIRECT], token_endpoint_auth_method: "none", client_name: clientName }),
	});
	expect(reg.status).toBe(201);
	return ((await reg.json()) as { client_id: string }).client_id;
}

async function signIn(code: string, clientName = "Test AI", existingClientId?: string) {
	const client_id = existingClientId ?? (await registerClient(clientName));
	const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
	const challenge = createHash("sha256").update(verifier).digest("base64url");
	const q = new URLSearchParams({
		response_type: "code",
		client_id,
		redirect_uri: REDIRECT,
		state: "s1",
		scope: "read",
		code_challenge: challenge,
		code_challenge_method: "S256",
		resource: `${baseUrl}/mcp`,
	});
	const page = await call(`/authorize?${q}`);
	expect(page.status).toBe(200);
	const html = await page.text();
	expect(html).toContain(clientName);
	const handle = html.match(/name="handle" value="([^"]+)"/)![1];
	const cookie = page.headers.getSetCookie().map((c) => c.split(";")[0]).join("; ");

	const submit = await call("/authorize", {
		method: "POST",
		headers: {
			Cookie: cookie,
			Origin: baseUrl,
			"Content-Type": "application/x-www-form-urlencoded",
			"X-Forwarded-For": randomIp(),
		},
		body: new URLSearchParams({ handle, code, decision: "approve" }),
	});
	if (submit.status !== 302) return { status: submit.status, token: undefined, refreshToken: undefined, clientId: client_id, cookie, handle };
	const back = new URL(submit.headers.get("Location")!);
	expect(back.origin + back.pathname).toBe(REDIRECT);
	expect(back.searchParams.get("state")).toBe("s1");
	expect(back.searchParams.get("iss")).toBe(baseUrl);

	const tok = await call("/oauth/token", {
		method: "POST",
		headers: { "Content-Type": "application/x-www-form-urlencoded" },
		body: new URLSearchParams({
			grant_type: "authorization_code",
			code: back.searchParams.get("code")!,
			redirect_uri: REDIRECT,
			client_id,
			code_verifier: verifier,
			resource: `${baseUrl}/mcp`,
		}),
	});
	expect(tok.status).toBe(200);
	const { access_token, refresh_token } = (await tok.json()) as { access_token: string; refresh_token: string };
	return { status: 302, token: access_token, refreshToken: refresh_token, clientId: client_id, cookie, handle };
}

const mcp = (token: string, body: unknown) =>
	call("/mcp", {
		method: "POST",
		headers: {
			Authorization: `Bearer ${token}`,
			"Content-Type": "application/json",
			Accept: "application/json, text/event-stream",
		},
		body: JSON.stringify(body),
	});

const pair = async (auth: Record<string, string>) =>
	((await (await call("/device/pair", { method: "POST", headers: auth })).json()) as { code: string }).code;

describe("AI relay", () => {
	it("exposes healthz and OAuth/MCP discovery metadata", async () => {
		const health = await call("/healthz");
		expect(health.status).toBe(200);
		expect(await health.text()).toBe("ok");

		const prm = (await (await call("/.well-known/oauth-protected-resource/mcp")).json()) as any;
		expect(prm.resource).toBe(`${baseUrl}/mcp`);
		expect(prm.authorization_servers).toEqual([baseUrl]);

		const asm = (await (await call("/.well-known/oauth-authorization-server")).json()) as any;
		expect(asm.issuer).toBe(baseUrl);
		expect(asm.client_id_metadata_document_supported).toBe(true);
		expect(asm.code_challenge_methods_supported).toEqual(["S256"]);
	});

	it("passes a tool call from an AI app to the phone and back", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));

		const init = (await (await mcp(token!, { jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2025-06-18" } })).json()) as any;
		expect(init.result.protocolVersion).toBe("2025-06-18");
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

	it("answers ping with pong, replaces older socket with 4000, and closes with 4001 on wipe", async () => {
		const { auth } = await registerDevice();
		const p1 = await connectPhone(auth);
		const pong = new Promise<string>((resolve) => {
			p1.ws.once("message", (d) => resolve(d.toString()));
		});
		p1.ws.send("ping");
		expect(await pong).toBe("pong");

		const p2 = await connectPhone(auth);
		expect((await p1.closed).code).toBe(4000);

		const del = await call("/device", { method: "DELETE", headers: auth });
		expect(del.status).toBe(204);
		expect((await p2.closed).code).toBe(4001);
	});

	it("needs a valid token, a known tool, and accepts notifications", async () => {
		expect((await mcp("not-a-token", { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(401);
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth));
		const bad = (await (await mcp(token!, { jsonrpc: "2.0", id: 1, method: "tools/call", params: { name: "delete_everything" } })).json()) as any;
		expect(bad.error.code).toBe(-32602);
		expect((await mcp(token!, { jsonrpc: "2.0", method: "notifications/initialized" })).status).toBe(202);
	});

	it("rejects a wrong pairing code, keeps handle alive for retry, and enforces single use", async () => {
		const { auth } = await registerDevice();
		const code = await pair(auth);
		const wrong = code === "000000" ? "111111" : "000000";

		// Browser X-PennyWise-Submit retry flow using the same handle & cookie
		const clientId = await registerClient("Retry App");
		const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
		const challenge = createHash("sha256").update(verifier).digest("base64url");
		const q = new URLSearchParams({
			response_type: "code",
			client_id: clientId,
			redirect_uri: REDIRECT,
			state: "s1",
			scope: "read",
			code_challenge: challenge,
			code_challenge_method: "S256",
		});
		const page = await call(`/authorize?${q}`);
		const html = await page.text();
		const handle = html.match(/name="handle" value="([^"]+)"/)![1];
		const cookie = page.headers.getSetCookie().map((c) => c.split(";")[0]).join("; ");

		const badRes = await call("/authorize", {
			method: "POST",
			headers: { Cookie: cookie, "Content-Type": "application/x-www-form-urlencoded", "X-PennyWise-Submit": "1", "X-Forwarded-For": randomIp() },
			body: new URLSearchParams({ handle, code: wrong, decision: "approve" }),
		});
		expect(badRes.status).toBe(400);

		const goodRes = await call("/authorize", {
			method: "POST",
			headers: { Cookie: cookie, "Content-Type": "application/x-www-form-urlencoded", "X-PennyWise-Submit": "1", "X-Forwarded-For": randomIp() },
			body: new URLSearchParams({ handle, code, decision: "approve" }),
		});
		expect(goodRes.status).toBe(200);
		const { redirectTo } = (await goodRes.json()) as { redirectTo: string };
		expect(redirectTo.startsWith(REDIRECT)).toBe(true);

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

	it("rotates refresh tokens and grants retry grace for the immediately previous token", async () => {
		const { auth } = await registerDevice();
		const { refreshToken: r1, clientId } = await signIn(await pair(auth), "Claude");

		const t1 = await call("/oauth/token", {
			method: "POST",
			headers: { "Content-Type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: r1!, client_id: clientId }),
		});
		expect(t1.status).toBe(200);
		const { access_token: a2, refresh_token: r2 } = (await t1.json()) as { access_token: string; refresh_token: string };
		expect(r2).not.toBe(r1);
		expect((await mcp(a2, { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(200);

		// Retrying r1 still works before the replacement token is used
		const retry = await call("/oauth/token", {
			method: "POST",
			headers: { "Content-Type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: r1!, client_id: clientId }),
		});
		expect(retry.status).toBe(200);
		const { refresh_token: r3 } = (await retry.json()) as { refresh_token: string };

		// Using the replacement token r3 supersedes r1
		const next = await call("/oauth/token", {
			method: "POST",
			headers: { "Content-Type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: r3, client_id: clientId }),
		});
		expect(next.status).toBe(200);

		const stale = await call("/oauth/token", {
			method: "POST",
			headers: { "Content-Type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: r1!, client_id: clientId }),
		});
		expect(stale.status).toBe(400);
	});

	it("supports CIMD with private_key_jwt and blocks private/metadata IPs for SSRF", async () => {
		expect(isDisallowedIp("127.0.0.1")).toBe(true);
		expect(isDisallowedIp("10.0.0.1")).toBe(true);
		expect(isDisallowedIp("172.16.0.5")).toBe(true);
		expect(isDisallowedIp("192.168.1.1")).toBe(true);
		expect(isDisallowedIp("169.254.169.254")).toBe(true);
		expect(isDisallowedIp("::1")).toBe(true);
		expect(isDisallowedIp("::ffff:127.0.0.1")).toBe(true);
		expect(isDisallowedIp("fe80::1")).toBe(true);
		expect(isDisallowedIp("8.8.8.8")).toBe(false);
		await expect(ssrfSafeFetch("https://169.254.169.254/latest/meta-data/", { maxBytes: 1024, timeoutMs: 1000 })).rejects.toThrow();

		const { publicKey, privateKey } = await generateKeyPair("ES256");
		const jwk = await exportJWK(publicKey);
		jwk.kid = "k1";
		jwk.use = "sig";
		jwk.alg = "ES256";

		const cimdId = "https://cimd.example.com/oauth/client.json";
		cimdDocs.set(
			cimdId,
			JSON.stringify({
				client_id: cimdId,
				client_name: "CIMD Assistant",
				redirect_uris: [REDIRECT],
				token_endpoint_auth_methods_supported: ["private_key_jwt"],
				jwks: { keys: [jwk] },
			}),
		);

		const { auth } = await registerDevice();
		const code = await pair(auth);
		const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
		const challenge = createHash("sha256").update(verifier).digest("base64url");
		const q = new URLSearchParams({
			response_type: "code",
			client_id: cimdId,
			redirect_uri: REDIRECT,
			state: "c1",
			scope: "read",
			code_challenge: challenge,
			code_challenge_method: "S256",
		});
		const page = await call(`/authorize?${q}`);
		expect(page.status).toBe(200);
		const html = await page.text();
		expect(html).toContain("cimd.example.com");
		const handle = html.match(/name="handle" value="([^"]+)"/)![1];
		const cookie = page.headers.getSetCookie().map((c) => c.split(";")[0]).join("; ");

		const submit = await call("/authorize", {
			method: "POST",
			headers: { Cookie: cookie, "Content-Type": "application/x-www-form-urlencoded", "X-Forwarded-For": randomIp() },
			body: new URLSearchParams({ handle, code, decision: "approve" }),
		});
		expect(submit.status).toBe(302);
		const authCode = new URL(submit.headers.get("Location")!).searchParams.get("code")!;

		const assertion = await new SignJWT({})
			.setProtectedHeader({ alg: "ES256", kid: "k1" })
			.setIssuer(cimdId)
			.setSubject(cimdId)
			.setAudience(`${baseUrl}/oauth/token`)
			.setJti(crypto.randomUUID())
			.setExpirationTime("5m")
			.sign(privateKey);

		const tok = await call("/oauth/token", {
			method: "POST",
			headers: { "Content-Type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({
				grant_type: "authorization_code",
				code: authCode,
				redirect_uri: REDIRECT,
				code_verifier: verifier,
				client_assertion_type: "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
				client_assertion: assertion,
			}),
		});
		expect(tok.status).toBe(200);
		const { access_token } = (await tok.json()) as { access_token: string };
		expect((await mcp(access_token, { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(200);
	});

	it("asks the AI app to sign in again once its phone has been silent for 30 days", async () => {
		const { deviceId, auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Claude");
		expect((await mcp(token!, { jsonrpc: "2.0", id: 1, method: "tools/list" })).status).toBe(200);

		db.setDeviceLastSeen(deviceId, Date.now() - 31 * 24 * 60 * 60 * 1000);
		const res = await mcp(token!, { jsonrpc: "2.0", id: 2, method: "tools/list" });
		expect(res.status).toBe(401);
		expect(res.headers.get("WWW-Authenticate")).toContain("resource_metadata=");
		const { connections } = (await (await call("/device/connections", { headers: auth })).json()) as any;
		expect(connections).toHaveLength(0);

		db.setDeviceLastSeen(deviceId, Date.now() - 31 * 24 * 60 * 60 * 1000);
		const again = await signIn(await pair(auth), "Claude");
		expect((await mcp(again.token!, { jsonrpc: "2.0", id: 3, method: "tools/list" })).status).toBe(200);
	});

	it("refuses device routes without the device secret", async () => {
		const { deviceId } = await registerDevice();
		const forged = { Authorization: `Device ${deviceId}.${"x".repeat(43)}` };
		expect((await call("/device/pair", { method: "POST", headers: forged })).status).toBe(401);
		expect((await call("/device/connect", { headers: forged })).status).toBe(401);

		const wsStatus = await new Promise<number>((resolve, reject) => {
			const ws = new WebSocket(baseUrl.replace(/^http/, "ws") + "/device/connect", { headers: forged });
			ws.once("unexpected-response", (_req, res) => {
				res.resume();
				resolve(res.statusCode ?? 0);
			});
			ws.once("open", () => reject(new Error("Should not have connected")));
		});
		expect(wsStatus).toBe(401);
	});
});

describe("dashboard", () => {
	it("is served with a strict content security policy", async () => {
		const res = await call("/dashboard/");
		expect(res.status).toBe(200);
		expect(await res.text()).toContain("Autocent Dashboard");
		expect(res.headers.get("Content-Security-Policy")).toContain("frame-ancestors 'none'");
	});

	it("replaces an earlier dashboard sign-in instead of adding another connection", async () => {
		const { auth } = await registerDevice();
		const dashboard = await registerClient("Autocent dashboard");
		await signIn(await pair(auth), "Autocent dashboard", dashboard);
		await signIn(await pair(auth), "Autocent dashboard", dashboard);
		await signIn(await pair(auth), "Claude");
		const { connections } = (await (await call("/device/connections", { headers: auth })).json()) as any;
		expect(connections.map((c: any) => c.clientName).sort()).toEqual(["Autocent dashboard", "Claude"]);
	});

	it("includes PennyWise attribution link on OAuth consent and error pages", async () => {
		const clientId = await registerClient("Attribution Test");
		const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
		const challenge = createHash("sha256").update(verifier).digest("base64url");
		const q = new URLSearchParams({
			response_type: "code",
			client_id: clientId,
			redirect_uri: REDIRECT,
			state: "s-attr",
			scope: "read",
			code_challenge: challenge,
			code_challenge_method: "S256",
		});
		const page = await call(`/authorize?${q}`);
		const html = await page.text();
		expect(html).toContain("Autocent");
		expect(html).toContain("https://pennywise.zynth.dev");
		expect(html).toContain("PennyWise");

		const errPage = await call("/authorize");
		const errHtml = await errPage.text();
		expect(errHtml).toContain("https://pennywise.zynth.dev");
	});
});

describe("reviewed write proposals (#1655)", () => {
	type Packet = {
		type: string;
		version: number;
		sessionId: string;
		id: string;
		grantId?: string;
		name?: string;
		idempotencyKey?: string;
		arguments?: Record<string, unknown>;
		operationId?: string;
	};

	async function connectReviewedPhone(auth: Record<string, string>, version = 7) {
		const wsUrl = baseUrl.replace(/^http/, "ws") + "/device/connect";
		const ws = new WebSocket(wsUrl, {
			headers: { ...auth, "X-PennyWise-Reviewed-Writes": String(version) },
		});
		const seen: Packet[] = [];
		const frames: Packet[] = [];
		const waiting: Array<(frame: Packet) => void> = [];
		ws.on("message", (data) => {
			const raw = data.toString();
			if (raw === "pong") return;
			const packet = JSON.parse(raw) as Packet;
			seen.push(packet);
			const listener = waiting.shift();
			if (listener) listener(packet);
			else frames.push(packet);
		});
		await new Promise<void>((resolve, reject) => {
			ws.once("open", () => resolve());
			ws.once("error", reject);
		});
		const next = () =>
			frames.length
				? Promise.resolve(frames.shift()!)
				: new Promise<Packet>((resolve) => waiting.push(resolve));
		const ready = await next();
		expect(ready).toMatchObject({ type: "reviewed_ready", version, sessionId: expect.any(String) });
		return { ws, seen, next, sessionId: ready.sessionId, version };
	}

	async function mcpCall(token: string, body: unknown) {
		const res = await mcp(token, body);
		expect(res.status).toBe(200);
		return (await res.json()) as {
			result?: { isError?: boolean; content?: { text: string }[]; structuredContent?: { operation_id: string; status: string } };
			error?: { code: number; message: string };
		};
	}

	it("advertises read tools + v7 reviewed proposal tools and blocks legacy direct writes", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Claude");
		const phone = await connectReviewedPhone(auth, 7);

		const list = (await mcpCall(token!, { jsonrpc: "2.0", id: 1, method: "tools/list" })) as {
			result: { tools: { name: string }[] };
		};
		const names = list.result.tools.map((t) => t.name);
		expect(names).toContain("search_transactions");
		expect(names).toContain("propose_create_category");
		expect(names).toContain("propose_update_transactions");
		expect(names).toContain("propose_create_budget");
		expect(names).toContain("propose_create_rule");
		expect(names).toContain("get_change_status");
		expect(names).not.toContain("create_category");

		const legacy = await mcpCall(token!, {
			jsonrpc: "2.0",
			id: 2,
			method: "tools/call",
			params: { name: "create_category", arguments: { name: "Blocked" } },
		});
		expect(legacy.result?.isError).toBe(true);
		phone.ws.close();
	});

	it("stages proposals with idempotency, acknowledges once, isolates grants, and polls terminal status", async () => {
		const { auth } = await registerDevice();
		const grant = await signIn(await pair(auth), "Grant A");
		const other = await signIn(await pair(auth), "Grant B");
		const phone = await connectReviewedPhone(auth, 7);

		const key = randomUUID();
		const stagePromise = mcpCall(grant.token!, {
			jsonrpc: "2.0",
			id: 10,
			method: "tools/call",
			params: {
				name: "propose_set_merchant_aliases",
				arguments: { aliases: [{ merchant: "AMZN PAY", alias: "Amazon" }], idempotency_key: key },
			},
		});
		const proposeFrame = await phone.next();
		expect(proposeFrame).toMatchObject({
			type: "reviewed_propose",
			version: 7,
			sessionId: phone.sessionId,
			idempotencyKey: key,
			name: "set_merchant_aliases",
		});

		const operationId = randomUUID();
		phone.ws.send(
			JSON.stringify({
				type: "reviewed_staged",
				version: 7,
				sessionId: phone.sessionId,
				id: proposeFrame.id,
				operationId,
				status: "pending_confirmation",
			}),
		);
		const ackFrame = await phone.next();
		expect(ackFrame).toMatchObject({
			type: "reviewed_ack",
			version: 7,
			sessionId: phone.sessionId,
			id: proposeFrame.id,
			operationId,
		});
		const stagedRes = await stagePromise;
		expect(stagedRes.result?.structuredContent).toEqual({ operation_id: operationId, status: "pending_confirmation" });

		// Grant isolation & idempotency key mismatch check
		const otherPoll = await mcpCall(other.token!, {
			jsonrpc: "2.0",
			id: 11,
			method: "tools/call",
			params: { name: "get_change_status", arguments: { operation_id: operationId } },
		});
		expect(otherPoll.result?.isError).toBe(true);

		const keyReuseMismatch = await mcpCall(grant.token!, {
			jsonrpc: "2.0",
			id: 12,
			method: "tools/call",
			params: { name: "propose_create_category", arguments: { name: "Other", idempotency_key: key } },
		});
		expect(keyReuseMismatch.result?.isError).toBe(true);

		// Poll status -> phone answers applied -> cached terminal result on second poll
		const statusPromise = mcpCall(grant.token!, {
			jsonrpc: "2.0",
			id: 13,
			method: "tools/call",
			params: { name: "get_change_status", arguments: { operation_id: operationId } },
		});
		const statusQuery = await phone.next();
		expect(statusQuery).toMatchObject({ type: "reviewed_status", operationId });
		phone.ws.send(
			JSON.stringify({
				type: "reviewed_status_result",
				version: 7,
				sessionId: phone.sessionId,
				id: statusQuery.id,
				operationId,
				status: "applied",
			}),
		);
		expect((await statusPromise).result?.structuredContent).toEqual({ operation_id: operationId, status: "applied" });

		const cachedRes = await mcpCall(grant.token!, {
			jsonrpc: "2.0",
			id: 14,
			method: "tools/call",
			params: { name: "get_change_status", arguments: { operation_id: operationId } },
		});
		expect(cachedRes.result?.structuredContent).toEqual({ operation_id: operationId, status: "applied" });
		expect(phone.seen.filter((p) => p.type === "reviewed_status")).toHaveLength(1);
		phone.ws.close();
	});

	it("rejects bidi override and control characters in proposal inputs", async () => {
		const { auth } = await registerDevice();
		const { token } = await signIn(await pair(auth), "Claude");
		const phone = await connectReviewedPhone(auth, 7);

		const bad = await mcpCall(token!, {
			jsonrpc: "2.0",
			id: 20,
			method: "tools/call",
			params: {
				name: "propose_create_category",
				arguments: { name: "Coffee\u202e", idempotency_key: randomUUID() },
			},
		});
		expect(bad.error?.code).toBe(-32602);
		expect(phone.seen.filter((p) => p.type === "reviewed_propose")).toHaveLength(0);
		phone.ws.close();
	});
});
