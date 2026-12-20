import type { IncomingMessage } from "node:http";
import type { Duplex } from "node:stream";
import { serveStatic } from "@hono/node-server/serve-static";
import { Hono, type Context } from "hono";
import { WebSocketServer } from "ws";
import { PAIR_TTL_SECONDS, type RelayStore } from "./db.js";
import type { PhoneHub } from "./hub.js";
import {
	AuthorizationError,
	CimdFetchError,
	OAuthService,
	randomBase64Url,
	randomHex,
	sha256Hex,
} from "./oauth.js";
import { BRAND } from "./brand.js";
import { authorizePage, messagePage } from "./pages.js";
import { RateLimiter, resolveClientIp } from "./ratelimit.js";
import type { SafeFetcher } from "./ssrf.js";
import {
	TOOL_NAMES,
	TOOLS,
	hideNoteConditions,
	refuseDryRun,
	refuseHiddenConditions,
	requireAppliedToPast,
	requireFilterEcho,
} from "./tools.js";
import {
	AUTOCENT_REVIEWED_HEADER,
	CHANGE_STATUS,
	PROPOSE_ALIASES,
	PROPOSE_CATEGORY,
	PROPOSE_TRANSACTIONS,
	REVIEWED_HEADER,
	categoryProposal,
	classificationActionForTool,
	classificationProposal,
	merchantAliasProposal,
	planningActionForTool,
	planningProposal,
	requestedReviewedVersion,
	reviewedTools,
	reviewedUnavailable,
	statusOperation,
	transactionEditProposal,
} from "./reviewed.js";

const PROTOCOL_VERSIONS = ["2025-06-18", "2025-03-26"];
const DASHBOARD_CLIENT = BRAND.dashboardClient;

const INSTRUCTIONS =
	`Read-only access to the user's ${BRAND.appName} expense data, answered live by their phone. ` +
	"Amounts always come with a currency code: never add or compare amounts in different currencies as one number. " +
	`Dates are YYYY-MM-DD in the user's local time. If a tool says ${BRAND.appName} isn't connected, tell the user how to connect and stop.`;

export type RelayAppOptions = {
	baseUrl: string;
	db: RelayStore;
	hub: PhoneHub;
	publicDir: string;
	trustProxy?: boolean;
	fetcher?: SafeFetcher;
	reviewedWrites?: boolean;
};

export function createRelayApp(options: RelayAppOptions) {
	const { db, hub, publicDir, trustProxy = false, reviewedWrites = true } = options;
	const oauth = new OAuthService(options.baseUrl, db, options.fetcher);
	const limiter = new RateLimiter();
	const wss = new WebSocketServer({ noServer: true });
	const app = new Hono();

	const sweepTimer = setInterval(() => {
		void db.purgeExpired().catch((err) => console.error("purgeExpired failed:", err));
		limiter.prune();
	}, 10 * 60 * 1000);
	sweepTimer.unref();

	// ── Health & Landing ──────────────────────────────────────────────────────────────────────
	app.get("/healthz", (c) => c.text("ok"));
	app.get("/", (c) => c.text(`${BRAND.relayTitle}. Passes questions to your phone; stores none of them.\n`));

	// ── OAuth 2.1 & MCP Discovery ─────────────────────────────────────────────────────────────
	app.get("/.well-known/oauth-protected-resource/mcp", (c) => c.json(oauth.protectedResourceMetadata()));
	app.get("/.well-known/oauth-protected-resource", (c) => c.json(oauth.protectedResourceMetadata()));
	app.get("/.well-known/oauth-authorization-server", (c) => c.json(oauth.authorizationServerMetadata()));

	app.post("/oauth/register", async (c) => {
		let body: unknown;
		try {
			body = await c.req.json();
		} catch {
			return c.json({ error: "invalid_client_metadata", error_description: "Invalid JSON body." }, 400);
		}
		const { status, payload } = await oauth.registerClient(body);
		return c.json(payload, status as 201 | 400);
	});

	app.post("/oauth/token", (c) => oauth.handleToken(c));

	app.get("/authorize", async (c) => handleAuthorizeGet(c, oauth));
	app.post("/authorize", async (c) => handleAuthorizePost(c, oauth, db, hub, limiter, trustProxy));

	// ── Dashboard (static assets + strict CSP) ────────────────────────────────────────────────
	app.get("/dashboard", (c) => c.redirect(`${new URL(c.req.url).origin}/dashboard/`, 301));
	app.use("/dashboard/*", async (c, next) => {
		c.header(
			"Content-Security-Policy",
			"default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; connect-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
		);
		c.header("X-Frame-Options", "DENY");
		c.header("Referrer-Policy", "no-referrer");
		c.header("X-Content-Type-Options", "nosniff");
		await next();
	});
	app.get("/dashboard/*", serveStatic({ root: publicDir }));

	// ── MCP (Streamable HTTP, stateless JSON) ─────────────────────────────────────────────────
	app.all("/mcp", async (c) => {
		if (c.req.method !== "POST") {
			return new Response(null, { status: 405, headers: { Allow: "POST" } });
		}
		const auth = await oauth.authenticateBearer(c);
		if (!auth) return oauth.unauthorizedResponse();

		const { deviceId, grant } = auth;
		const grantId = grant.grantId;
		if (!limiter.limit(`mcp:${deviceId}`, 120, 60_000)) {
			return rpcError(null, -32000, "Too many requests, slow down.", 429);
		}

		if (await db.isDeviceStale(deviceId)) {
			await db.revokeAllGrantsForDevice(deviceId);
			return oauth.unauthorizedResponse(
				`This connection's phone is no longer linked. Sign in again with a pairing code from ${BRAND.appName}.`,
			);
		}

		let msg: { jsonrpc?: string; id?: string | number | null; method?: string; params?: Record<string, unknown> };
		try {
			msg = await c.req.json();
		} catch {
			return rpcError(null, -32700, "Parse error");
		}
		if (Array.isArray(msg) || typeof msg !== "object" || msg === null) {
			return rpcError(null, -32600, "Invalid request");
		}
		const { id, method, params = {} } = msg;
		if (id === undefined) return new Response(null, { status: 202 });

		switch (method) {
			case "initialize": {
				const asked = String(params.protocolVersion ?? "");
				return rpcResult(id, {
					protocolVersion: PROTOCOL_VERSIONS.includes(asked) ? asked : PROTOCOL_VERSIONS[0],
					capabilities: { tools: { listChanged: false } },
					serverInfo: { name: BRAND.appSlug, title: BRAND.appName, version: "1.0.0" },
					instructions: INSTRUCTIONS,
				});
			}
			case "ping":
				return rpcResult(id, {});
			case "tools/list": {
				const version = hub.reviewedSocketVersion(deviceId);
				if (version === null) return rpcResult(id, { tools: TOOLS });
				const readable = TOOLS.filter((tool) => tool.annotations.readOnlyHint);
				const allowReviewed = reviewedWrites && grant.clientName !== DASHBOARD_CLIENT;
				return rpcResult(id, { tools: allowReviewed ? [...readable, ...reviewedTools(version)] : readable });
			}
			case "tools/call": {
				const name = String(params.name ?? "");
				const planning = planningActionForTool(name);
				const classification = classificationActionForTool(name);
				if (
					name === PROPOSE_CATEGORY ||
					name === PROPOSE_ALIASES ||
					name === PROPOSE_TRANSACTIONS ||
					name === CHANGE_STATUS ||
					planning ||
					classification
				) {
					if (!reviewedWrites || grant.clientName === DASHBOARD_CLIENT) {
						return rpcResult(id, reviewedUnavailable());
					}
					if (name === PROPOSE_CATEGORY) {
						const proposal = categoryProposal(params.arguments);
						if (!proposal) return rpcError(id, -32602, "Give a category name and a UUID idempotency key.");
						return rpcResult(id, await hub.proposeReviewed(deviceId, grantId, proposal));
					}
					if (name === PROPOSE_ALIASES) {
						const proposal = merchantAliasProposal(params.arguments);
						if (!proposal) return rpcError(id, -32602, "Give 1 to 20 merchant aliases and a UUID idempotency key.");
						return rpcResult(id, await hub.proposeReviewed(deviceId, grantId, proposal));
					}
					if (name === PROPOSE_TRANSACTIONS) {
						const proposal = transactionEditProposal(params.arguments);
						if (!proposal) return rpcError(id, -32602, "Give up to 100 transaction updates and a UUID idempotency key.");
						return rpcResult(id, await hub.proposeReviewed(deviceId, grantId, proposal));
					}
					if (planning) {
						const proposal = planningProposal(planning, params.arguments);
						if (!proposal) return rpcError(id, -32602, "Give valid budget or goal fields and a UUID idempotency key.");
						return rpcResult(id, await hub.proposeReviewed(deviceId, grantId, proposal));
					}
					if (classification) {
						const proposal = classificationProposal(classification, params.arguments);
						if (!proposal) return rpcError(id, -32602, "Give supported merchant category or rule fields and a UUID idempotency key.");
						return rpcResult(id, await hub.proposeReviewed(deviceId, grantId, proposal));
					}
					const operationId = statusOperation(params.arguments);
					if (!operationId) return rpcError(id, -32602, "Give the UUID returned for this proposal.");
					return rpcResult(id, await hub.reviewedStatus(deviceId, grantId, operationId));
				}
				if (!TOOL_NAMES.has(name)) return rpcError(id, -32602, `Unknown tool: ${name}`);
				const refused = refuseDryRun(name, params.arguments) ?? refuseHiddenConditions(name, params.arguments);
				if (refused) return rpcResult(id, refused);
				const result = await hub.callTool(deviceId, name, params.arguments ?? {});
				return rpcResult(
					id,
					hideNoteConditions(name, requireAppliedToPast(name, params.arguments, requireFilterEcho(name, params.arguments, result))),
				);
			}
			default:
				return rpcError(id, -32601, `Method not found: ${method}`);
		}
	});

	// ── Phone Device API ──────────────────────────────────────────────────────────────────────
	app.post("/device", async (c) => {
		const ip = resolveClientIp(c, trustProxy);
		if (!limiter.limit(`register:${ip}`, 5, 60_000)) {
			return c.json({ error: "rate_limited" }, 429);
		}
		const deviceId = randomHex(16);
		const secret = randomBase64Url(32);
		await db.registerDevice(deviceId, sha256Hex(secret));
		return c.json({ deviceId, secret }, 201);
	});

	app.delete("/device", async (c) => {
		const deviceId = await authenticateDeviceHeader(c.req.header("authorization"), db);
		if (!deviceId) return c.json({ error: "unauthorized" }, 401);
		hub.disconnectDevice(deviceId, 4001, "reset");
		await db.wipeDevice(deviceId);
		return new Response(null, { status: 204 });
	});

	app.get("/device/connect", async (c) => {
		const deviceId = await authenticateDeviceHeader(c.req.header("authorization"), db);
		if (!deviceId) return c.json({ error: "unauthorized" }, 401);
		return c.text("Expected WebSocket", 426);
	});

	app.post("/device/pair", async (c) => {
		const deviceId = await authenticateDeviceHeader(c.req.header("authorization"), db);
		if (!deviceId) return c.json({ error: "unauthorized" }, 401);
		const code = await db.issuePairCode(deviceId);
		return c.json({ code, expiresIn: PAIR_TTL_SECONDS });
	});

	app.get("/device/connections", async (c) => {
		const deviceId = await authenticateDeviceHeader(c.req.header("authorization"), db);
		if (!deviceId) return c.json({ error: "unauthorized" }, 401);
		const items = (await db.listGrants(deviceId)).map((g) => ({
			id: g.grantId,
			clientName: g.clientName,
			createdAt: g.createdAt,
		}));
		return c.json({ connections: items });
	});

	app.delete("/device/connections/:id", async (c) => {
		const deviceId = await authenticateDeviceHeader(c.req.header("authorization"), db);
		if (!deviceId) return c.json({ error: "unauthorized" }, 401);
		const id = c.req.param("id");
		if (!/^[A-Za-z0-9_-]+$/.test(id)) return c.json({ error: "invalid_id" }, 400);
		hub.stopReviewedSession(deviceId);
		await db.revokeGrant(id, deviceId);
		return new Response(null, { status: 204 });
	});

	function handleUpgrade(req: IncomingMessage, socket: Duplex, head: Buffer): void {
		void (async () => {
			const url = new URL(req.url ?? "/", oauth.baseUrl);
			if (url.pathname !== "/device/connect") {
				socket.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n");
				socket.destroy();
				return;
			}
			const deviceId = await authenticateDeviceHeader(req.headers.authorization, db);
			if (!deviceId) {
				socket.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n");
				socket.destroy();
				return;
			}
			const rawReviewed =
				req.headers[AUTOCENT_REVIEWED_HEADER.toLowerCase()] ??
				req.headers[REVIEWED_HEADER.toLowerCase()];
			const reviewedHeader = Array.isArray(rawReviewed) ? rawReviewed[0] : rawReviewed ?? null;
			const reviewedVersion = reviewedHeader !== null ? requestedReviewedVersion(reviewedHeader) : null;
			if (reviewedHeader !== null && (reviewedVersion === null || !reviewedWrites)) {
				socket.write(
					`HTTP/1.1 403 Forbidden\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n${JSON.stringify({ error: "reviewed_writes_unavailable" })}`,
				);
				socket.destroy();
				return;
			}
			wss.handleUpgrade(req, socket, head, (ws) => {
				hub.attachSocket(deviceId, ws, reviewedVersion);
			});
		})().catch((err) => {
			console.error("WebSocket upgrade failed:", err);
			try {
				socket.write("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\n\r\n");
				socket.destroy();
			} catch {
				// socket already closed
			}
		});
	}

	function close(): void {
		clearInterval(sweepTimer);
		hub.closeAll();
		wss.close();
	}

	return { app, handleUpgrade, close };
}

async function handleAuthorizeGet(c: Context, oauth: OAuthService): Promise<Response> {
	try {
		const req = await oauth.parseAuthRequest(new URL(c.req.url));
		const details = oauth.describeConsent(req);
		const handle = await oauth.beginConsent(c, req);
		const firstParty =
			details.clientName === DASHBOARD_CLIENT && req.redirectUri === `${oauth.baseUrl}/dashboard/`;
		return c.html(authorizePage(details, handle, firstParty));
	} catch (error) {
		return handleAuthorizeError(error);
	}
}

async function handleAuthorizePost(
	c: Context,
	oauth: OAuthService,
	db: RelayStore,
	hub: PhoneHub,
	limiter: RateLimiter,
	trustProxy: boolean,
): Promise<Response> {
	try {
		const inPage =
			c.req.header(BRAND.submitHeader.toLowerCase()) === "1" ||
			c.req.header(BRAND.legacySubmitHeader.toLowerCase()) === "1";
		const go = (url: string) => {
			if (inPage) return c.json({ redirectTo: url });
			return c.redirect(url, 302);
		};
		const fail = (title: string, message: string, status = 400) =>
			inPage ? c.json({ error: message }, status as 400 | 429) : messagePage(title, message, status);
		const badCode = () =>
			fail(
				"That code didn't work",
				inPage
					? `That code didn't work. Codes last 5 minutes and work once; get a new one in ${BRAND.appName}.`
					: `Codes last 5 minutes and work once. Go back, get a new code in ${BRAND.appName} and try again.`,
			);

		const body = await c.req.parseBody();
		const handle = typeof body.handle === "string" ? body.handle : "";
		const decision = typeof body.decision === "string" ? body.decision : "";

		if (!(await oauth.verifyConsentBrowser(c, handle))) {
			throw new AuthorizationError("invalid_request", "This sign-in page has expired or was already used. Start connecting again.");
		}
		if (decision !== "approve") {
			return go(await oauth.denyConsent(c, handle));
		}

		const ip = resolveClientIp(c, trustProxy);
		if (!limiter.limit(`pair:${ip}`, 10, 60_000)) {
			return fail("Too many attempts", "Too many attempts. Wait a minute, then try again.", 429);
		}

		const code = typeof body.code === "string" ? body.code.trim() : "";
		if (!/^\d{6}$/.test(code)) return badCode();

		const deviceId = await db.consumePairCode(code);
		if (!deviceId) return badCode();

		// Look up client name before consuming consent so grant metadata has the verified client name.
		const clientId = await db.getConsentClientId(handle);
		const client = clientId ? await oauth.lookupClient(clientId) : null;
		const clientName = client?.clientName ?? "AI app";
		if (clientName === DASHBOARD_CLIENT) hub.stopReviewedSession(deviceId);
		const redirectTo = await oauth.completeAuthorization(c, handle, deviceId, clientName, clientName === DASHBOARD_CLIENT);
		return go(redirectTo);
	} catch (error) {
		return handleAuthorizeError(error);
	}
}

function handleAuthorizeError(error: unknown): Response {
	if (error instanceof AuthorizationError && error.redirectTo) {
		return Response.redirect(error.redirectTo, 302);
	}
	if (error instanceof AuthorizationError) {
		return messagePage("Can't connect", error.description || "This sign-in request isn't valid.");
	}
	if (error instanceof CimdFetchError) {
		return messagePage("Can't connect", "This AI app could not be verified.");
	}
	throw error;
}

/** `Authorization: Device <deviceId>.<secret>` */
async function authenticateDeviceHeader(header: string | undefined, db: RelayStore): Promise<string | null> {
	const m = (header ?? "").match(/^Device ([0-9a-f]{32})\.([A-Za-z0-9_-]{43})$/);
	if (!m) return null;
	return (await db.verifyDevice(m[1], sha256Hex(m[2]))) ? m[1] : null;
}

const rpcResult = (id: string | number | null, result: unknown) => Response.json({ jsonrpc: "2.0", id, result });
const rpcError = (id: string | number | null, code: number, message: string, status = 200) =>
	Response.json({ jsonrpc: "2.0", id, error: { code, message } }, { status });
