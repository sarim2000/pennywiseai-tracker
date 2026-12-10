import { BUCKETS, type Registration } from "./household";
import { CHALLENGE_TTL_MS } from "./registry";
import { b64url, fromB64url, json, randomHex, sha256Hex } from "./util";

export { Household } from "./household";
export { Registry } from "./registry";

const MAX_DEVICES = 8;
const HOUSEHOLD_ID = /^[0-9a-f]{32}$/;
const MAX_JSON_BYTES = 8 * 1024;
// A missing Content-Length counts as too big: every body here is small and sent in one piece.
const contentLength = (request: Request) => Number(request.headers.get("Content-Length") ?? Infinity);

export default {
	async fetch(request: Request, env: Env): Promise<Response> {
		const { pathname } = new URL(request.url);
		const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
		const registry = env.REGISTRY.getByName("global");
		const cap = Number(env.MAX_NEW_HOUSEHOLDS_PER_DAY);

		if (request.method === "POST" && (pathname === "/hh/challenge" || pathname === "/hh")) {
			if (!(await env.REGISTER_LIMIT.limit({ key: ip })).success) return json({ error: "rate_limited" }, 429);
			if (pathname === "/hh") return contentLength(request) > MAX_JSON_BYTES ? json({ error: "too_large" }, 413) : create(request, env, cap);
			const householdId = randomHex(16);
			const challenge = b64url(crypto.getRandomValues(new Uint8Array(32)));
			if (!(await registry.issue(householdId, challenge, cap))) return json({ error: "capacity" }, 503);
			return json({ householdId, challenge, expiresIn: CHALLENGE_TTL_MS / 1000 }, 201);
		}

		const mailbox = pathname.match(/^\/hh\/([0-9a-f]{32})(\/batch|\/ack|\/device)?$/);
		if (mailbox) {
			if (!(await env.API_LIMIT.limit({ key: ip })).success) return json({ error: "rate_limited" }, 429);
			// Refuse oversized bodies before anything buffers them.
			if (request.method === "PUT" && !BUCKETS.includes(contentLength(request))) return json({ error: "bad_size" }, 400);
			if (request.method === "POST" && contentLength(request) > MAX_JSON_BYTES) return json({ error: "too_large" }, 413);
			return env.HOUSEHOLD.getByName(mailbox[1]).fetch(request);
		}

		if (pathname === "/") return new Response("PennyWise household mailbox. Holds encrypted batches it can't read.\n");
		return new Response("Not found", { status: 404 });
	},
} satisfies ExportedHandler<Env>;

/** `POST /hh`: every device signed the same roster under the issued challenge. See README for the bytes. */
async function create(request: Request, env: Env, cap: number): Promise<Response> {
	const body = (await request.json().catch(() => null)) as { householdId?: unknown; challenge?: unknown; devices?: unknown } | null;
	const { householdId, challenge, devices } = body ?? {};
	if (typeof householdId !== "string" || !HOUSEHOLD_ID.test(householdId) || typeof challenge !== "string" || challenge.length > 64) {
		return json({ error: "bad_request" }, 400);
	}
	if (!Array.isArray(devices) || devices.length < 2 || devices.length > MAX_DEVICES) return json({ error: "bad_request" }, 400);

	const parsed: Parsed[] = [];
	for (const device of devices) {
		const p = await parseDevice(device);
		if (!p) return json({ error: "bad_signature" }, 401);
		parsed.push(p);
	}
	const registrations: Registration[] = parsed.map(({ deviceId, tokenHash }) => ({ deviceId, tokenHash }));
	const distinct = (key: keyof Registration) => new Set(registrations.map((r) => r[key])).size === registrations.length;
	if (!distinct("deviceId") || !distinct("tokenHash")) return json({ error: "bad_request" }, 400);

	// Each signature covers the whole roster, so nobody can add, drop or swap a device after the others signed.
	const roster = registrations.map((r) => `${r.deviceId} ${r.tokenHash}`).sort();
	const message = new TextEncoder().encode(["pennywise-household-register-v1", householdId, challenge, ...roster].join("\n"));
	for (const { key, sig } of parsed) {
		if (!(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sig, message))) return json({ error: "bad_signature" }, 401);
	}

	const spent = await env.REGISTRY.getByName("global").consume(householdId, challenge, await sha256Hex(roster.join("\n")), cap);
	if (spent !== "ok") return json({ error: spent }, spent === "capacity" ? 503 : 401);
	if (!(await env.HOUSEHOLD.getByName(householdId).create(registrations))) return json({ error: "household_ended" }, 410);
	return json({ householdId, devices: registrations.map((r) => r.deviceId) }, 201);
}

type Parsed = Registration & { key: CryptoKey; sig: Uint8Array };

async function parseDevice(device: unknown): Promise<Parsed | null> {
	if (typeof device !== "object" || device === null) return null;
	const { publicKey, tokenHash, signature } = device as Record<string, unknown>;
	if (typeof publicKey !== "string" || publicKey.length > 200 || typeof signature !== "string" || signature.length > 200) return null;
	if (typeof tokenHash !== "string" || !/^[0-9a-f]{64}$/.test(tokenHash)) return null;
	try {
		const spki = fromB64url(publicKey);
		const key = await crypto.subtle.importKey("spki", spki, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
		const sig = derToRaw(fromB64url(signature));
		if (!sig) return null;
		return { deviceId: (await sha256Hex(spki)).slice(0, 32), tokenHash, key, sig };
	} catch {
		return null;
	}
}

/** Android's `SHA256withECDSA` signs in DER; WebCrypto verifies r‖s (32 bytes each). */
function derToRaw(der: Uint8Array): Uint8Array | null {
	// P-256 signatures are shorter than 128 bytes, so every length is a single byte.
	if (der.length < 8 || der[0] !== 0x30 || der[1] !== der.length - 2) return null;
	const raw = new Uint8Array(64);
	let i = 2;
	for (const offset of [0, 32]) {
		if (der[i] !== 0x02) return null;
		const len = der[i + 1];
		let int = der.subarray(i + 2, i + 2 + len);
		if (int.length !== len) return null;
		while (int.length > 32 && int[0] === 0) int = int.subarray(1);
		if (int.length > 32) return null;
		raw.set(int, offset + 32 - int.length);
		i += 2 + len;
	}
	return i === der.length ? raw : null;
}
