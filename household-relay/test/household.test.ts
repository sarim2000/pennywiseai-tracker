import { runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import { BATCH_TTL_MS, MAX_DAILY_REQUESTS, MAX_STORED_BYTES } from "../src/household";

const BASE = "https://household.test";
const worker = () => (exports as unknown as { default: { fetch: (r: Request) => Promise<Response> } }).default;
const call = (path: string, init: RequestInit = {}) => worker().fetch(new Request(BASE + path, init));
// Each test from its own address, so the per-IP limits don't trip across tests.
const randomIp = () => `10.1.${Math.floor(Math.random() * 250)}.${Math.floor(Math.random() * 250)}`;

const b64url = (bytes: ArrayBuffer | Uint8Array) =>
	btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const hex = (bytes: ArrayBuffer) => [...new Uint8Array(bytes)].map((b) => b.toString(16).padStart(2, "0")).join("");

/** WebCrypto signs r‖s; phones send DER, as Android's SHA256withECDSA does. */
function toDer(raw: Uint8Array): Uint8Array {
	const int = (b: Uint8Array) => {
		let i = 0;
		while (i < 31 && b[i] === 0) i++;
		const v = [...b.subarray(i)];
		if (v[0] & 0x80) v.unshift(0);
		return [0x02, v.length, ...v];
	};
	const body = [...int(raw.subarray(0, 32)), ...int(raw.subarray(32))];
	return Uint8Array.from([0x30, body.length, ...body]);
}

type Phone = { keys: CryptoKeyPair; publicKey: string; deviceId: string; token: string; tokenHash: string };

async function newPhone(): Promise<Phone> {
	const keys = (await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"])) as CryptoKeyPair;
	const spki = (await crypto.subtle.exportKey("spki", keys.publicKey)) as ArrayBuffer;
	const publicKey = b64url(spki);
	const deviceId = hex(await crypto.subtle.digest("SHA-256", spki)).slice(0, 32);
	const token = b64url(crypto.getRandomValues(new Uint8Array(32)));
	const tokenHash = hex(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token)));
	return { keys, publicKey, deviceId, token, tokenHash };
}

/** What each phone sends for `POST /hh`, signed over the `roster` it saw; `signer` lets a test sign with the wrong key. */
async function registration(phone: Phone, householdId: string, challenge: string, roster: Phone[], signer = phone) {
	const lines = roster.map((p) => `${p.deviceId} ${p.tokenHash}`).sort();
	const message = new TextEncoder().encode(["pennywise-household-register-v1", householdId, challenge, ...lines].join("\n"));
	const raw = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signer.keys.privateKey, message));
	return { publicKey: phone.publicKey, tokenHash: phone.tokenHash, signature: b64url(toDer(raw)) };
}

const post = (path: string, body: unknown, ip = randomIp()) => {
	const text = JSON.stringify(body);
	return call(path, { method: "POST", headers: { "Content-Type": "application/json", "Content-Length": String(text.length), "CF-Connecting-IP": ip }, body: text });
};

async function challenge(ip = randomIp()) {
	const res = await call("/hh/challenge", { method: "POST", headers: { "CF-Connecting-IP": ip } });
	expect(res.status).toBe(201);
	return (await res.json()) as { householdId: string; challenge: string };
}

/** Pairs two fresh phones into a new household. */
async function newHousehold() {
	const phones = [await newPhone(), await newPhone()];
	const { householdId, challenge: c } = await challenge();
	const register = { householdId, challenge: c, devices: await Promise.all(phones.map((p) => registration(p, householdId, c, phones))) };
	const res = await post("/hh", register);
	expect(res.status).toBe(201);
	const { devices } = (await res.json()) as { devices: string[] };
	const [a, b] = phones.map((p, i) => ({ deviceId: devices[i], auth: { Authorization: `Bearer ${p.token}`, "CF-Connecting-IP": randomIp() } }));
	return { householdId, register, a, b };
}

type Device = { auth: Record<string, string> };
const upload = (id: string, d: Device, size = 1024, epoch = 0, fill = 7) =>
	call(`/hh/${id}/batch`, {
		method: "PUT",
		headers: { ...d.auth, "X-Epoch": String(epoch), "Content-Type": "application/octet-stream", "Content-Length": String(size) },
		body: new Uint8Array(size).fill(fill),
	});
const fetchBatches = async (id: string, d: Device, after = 0) => {
	const res = await call(`/hh/${id}/batch?after=${after}`, { headers: d.auth });
	expect(res.status).toBe(200);
	return (await res.json()) as { epoch: number; batches: { seq: number; author: string; epoch: number; data: string }[]; more: boolean };
};
const ack = (id: string, d: Device, cursor: number) => {
	const text = JSON.stringify({ cursor });
	return call(`/hh/${id}/ack`, { method: "POST", headers: { ...d.auth, "Content-Type": "application/json", "Content-Length": String(text.length) }, body: text });
};
const seqOf = async (res: Response) => ((await res.json()) as { seq: number }).seq;
const storedBatches = (id: string) =>
	runInDurableObject(env.HOUSEHOLD.getByName(id), (_, state) => state.storage.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM batch").one().n);

describe("household mailbox", () => {
	it("relays batches to the other device by cursor and deletes them once acknowledged", async () => {
		const { householdId: id, a, b } = await newHousehold();
		const first = ((await (await upload(id, a, 1024, 0, 1)).json()) as { seq: number }).seq;
		const second = ((await (await upload(id, a, 4096, 0, 2)).json()) as { seq: number }).seq;
		expect(second).toBeGreaterThan(first);

		// The author isn't sent its own batches back.
		expect((await fetchBatches(id, a)).batches).toEqual([]);
		const all = await fetchBatches(id, b);
		expect(all.batches.map((x) => [x.seq, x.author])).toEqual([[first, a.deviceId], [second, a.deviceId]]);
		expect(all.batches[0].data).toBe(b64url(new Uint8Array(1024).fill(1)));
		expect((await fetchBatches(id, b, first)).batches.map((x) => x.seq)).toEqual([second]);

		expect((await ack(id, b, first)).status).toBe(204);
		expect(await storedBatches(id)).toBe(1);
		// A cursor never moves back, and can't run ahead of the batches handed out.
		const cursorOfB = () =>
			runInDurableObject(env.HOUSEHOLD.getByName(id), (_, state) =>
				state.storage.sql.exec<{ cursor: number }>("SELECT cursor FROM device WHERE device_id = ?", b.deviceId).one().cursor,
			);
		await ack(id, b, 0);
		expect(await cursorOfB()).toBe(first);
		await ack(id, b, 1_000_000);
		expect(await cursorOfB()).toBe(second);
		expect(await storedBatches(id)).toBe(0);
		const third = ((await (await upload(id, a)).json()) as { seq: number }).seq;
		expect((await fetchBatches(id, b, second)).batches.map((x) => x.seq)).toEqual([third]);
	});

	it("never lets an ack pass a batch the device hasn't been sent", async () => {
		const { householdId: id, a, b } = await newHousehold();
		const fromA = await seqOf(await upload(id, a));
		const fromB = await seqOf(await upload(id, b));
		// B acks the seq of its own upload before fetching: A's earlier batch must survive.
		expect((await ack(id, b, fromB)).status).toBe(204);
		expect(await storedBatches(id)).toBe(2);
		expect((await fetchBatches(id, b)).batches.map((x) => x.seq)).toEqual([fromA]);
		await ack(id, b, fromB);
		expect(await storedBatches(id)).toBe(1);
	});

	it("never lets a fetch skip past a batch the device hasn't been sent", async () => {
		const { householdId: id, a, b } = await newHousehold();
		const skipped = await seqOf(await upload(id, a));
		const own = await seqOf(await upload(id, b));
		const later = await seqOf(await upload(id, a));
		// B pages from its own upload's seq: the server starts from what B was actually sent.
		expect((await fetchBatches(id, b, own)).batches.map((x) => x.seq)).toEqual([skipped, later]);
		await ack(id, b, later);
		expect(await storedBatches(id)).toBe(1);
	});

	it("refuses forged, replayed and unauthenticated registrations", async () => {
		const [alice, bob, mallory] = [await newPhone(), await newPhone(), await newPhone()];
		const pair = [alice, bob];
		const { householdId, challenge: c } = await challenge();
		const create = async (devices: unknown[], body: Record<string, unknown> = {}) =>
			(await post("/hh", { householdId, challenge: c, devices, ...body })).status;

		// Bob's key, someone else's signature.
		expect(await create([await registration(alice, householdId, c, pair), await registration(bob, householdId, c, pair, mallory)])).toBe(401);
		// A token hash swapped after signing.
		expect(await create([await registration(alice, householdId, c, pair), { ...(await registration(bob, householdId, c, pair)), tokenHash: mallory.tokenHash }])).toBe(401);
		// The submitting phone slips in a third device, or swaps the partner, after the others signed the pair.
		const trio = [alice, bob, mallory];
		expect(await create([await registration(alice, householdId, c, pair), await registration(bob, householdId, c, pair), await registration(mallory, householdId, c, trio)])).toBe(401);
		const swapped = [alice, mallory];
		expect(await create([await registration(alice, householdId, c, pair), await registration(mallory, householdId, c, swapped)])).toBe(401);
		// Signed over a challenge the server never issued, for this or another household.
		const fake = b64url(crypto.getRandomValues(new Uint8Array(32)));
		expect(await create([await registration(alice, householdId, fake, pair), await registration(bob, householdId, fake, pair)], { challenge: fake })).toBe(401);
		const other = "0".repeat(32);
		expect(await create([await registration(alice, other, c, pair), await registration(bob, other, c, pair)], { householdId: other })).toBe(401);
		// One device, or the same device twice, isn't a pairing.
		expect(await create([await registration(alice, householdId, c, [alice])])).toBe(400);
		expect(await create([await registration(alice, householdId, c, pair), await registration(alice, householdId, c, pair)])).toBe(400);

		// The challenge survived the failures above and works. Resending it (a lost response) is safe; another roster isn't.
		const valid = [await registration(alice, householdId, c, pair), await registration(bob, householdId, c, pair)];
		expect(await create(valid)).toBe(201);
		expect(await create(valid)).toBe(201);
		expect(await create([await registration(alice, householdId, c, swapped), await registration(mallory, householdId, c, swapped)])).toBe(401);
		expect((await call(`/hh/${householdId}/batch`, { headers: { Authorization: `Bearer ${alice.token}` } })).status).toBe(200);

		// A token that isn't registered there gets nothing.
		expect((await call(`/hh/${householdId}/batch`, { headers: { Authorization: `Bearer ${mallory.token}` } })).status).toBe(401);
		expect((await call(`/hh/${"f".repeat(32)}/batch`, { headers: { Authorization: `Bearer ${alice.token}` } })).status).toBe(401);
	});

	it("enforces padding, epochs and the per-household quotas", async () => {
		const { householdId: id, a, b } = await newHousehold();
		expect((await upload(id, a, 1000)).status).toBe(400);
		expect((await upload(id, a, 2048)).status).toBe(400);

		// Epochs are recorded, not enforced: an unverifiable higher epoch can't lock the partner out.
		expect((await upload(id, a, 1024, 3)).status).toBe(201);
		expect((await upload(id, b, 1024, 2)).status).toBe(201);
		expect((await fetchBatches(id, b)).epoch).toBe(3);

		const stub = env.HOUSEHOLD.getByName(id);
		await runInDurableObject(stub, (_, state) => {
			// Rows stay under the Durable Object's 2 MB value limit, like real batches.
			for (let i = 0; i < MAX_STORED_BYTES / (256 * 1024); i++) {
				state.storage.sql.exec("INSERT INTO batch (author, epoch, data, created_at) VALUES ('filler', 3, zeroblob(?), ?)", 256 * 1024, Date.now());
			}
		});
		expect((await upload(id, a, 1024, 3)).status).toBe(429);

		await runInDurableObject(stub, (_, state) => {
			state.storage.sql.exec("UPDATE meta SET requests = ?", MAX_DAILY_REQUESTS);
		});
		const capped = await call(`/hh/${id}/batch`, { headers: b.auth });
		expect(capped.status).toBe(429);
		expect(await capped.json()).toEqual({ error: "request_quota" });
		// Leaving still works with the quota spent.
		expect((await call(`/hh/${id}/device`, { method: "DELETE", headers: b.auth })).status).toBe(204);
	});

	it("caps new households per IP and globally", async () => {
		const ip = "198.51.100.7";
		const statuses = [];
		for (let i = 0; i < 11; i++) statuses.push((await call("/hh/challenge", { method: "POST", headers: { "CF-Connecting-IP": ip } })).status);
		expect(statuses.slice(0, 10).every((s) => s === 201)).toBe(true);
		expect(statuses[10]).toBe(429);

		// Issued before the cap was reached, used after: still refused.
		const phones = [await newPhone(), await newPhone()];
		const { householdId, challenge: c } = await challenge();
		const registry = env.REGISTRY.getByName("global");
		const today = new Date().toISOString().slice(0, 10);
		const setCreated = (n: number) =>
			runInDurableObject(registry, (_, state) => {
				state.storage.sql.exec("INSERT OR REPLACE INTO created (day, n) VALUES (?, ?)", today, n);
			});
		await setCreated(Number(env.MAX_NEW_HOUSEHOLDS_PER_DAY));
		try {
			expect((await call("/hh/challenge", { method: "POST", headers: { "CF-Connecting-IP": randomIp() } })).status).toBe(503);
			const devices = await Promise.all(phones.map((p) => registration(p, householdId, c, phones)));
			expect((await post("/hh", { householdId, challenge: c, devices })).status).toBe(503);
		} finally {
			await setCreated(0);
		}
	});

	it("expires unread batches after 45 days", async () => {
		const { householdId: id, a, b } = await newHousehold();
		await upload(id, a);
		await upload(id, a);
		const stub = env.HOUSEHOLD.getByName(id);
		await runInDurableObject(stub, (_, state) => {
			state.storage.sql.exec("UPDATE batch SET created_at = ? WHERE seq = (SELECT MIN(seq) FROM batch)", Date.now() - BATCH_TTL_MS - 1);
		});
		// Not served once expired, even before the alarm runs.
		expect((await fetchBatches(id, b)).batches).toHaveLength(1);
		expect(await runDurableObjectAlarm(stub)).toBe(true);
		expect(await storedBatches(id)).toBe(1);
		// The survivor keeps an alarm for its own expiry.
		expect(await runInDurableObject(stub, (_, state) => state.storage.getAlarm())).not.toBeNull();
	});

	it("revokes a device that leaves; the last one out deletes the household", async () => {
		const { householdId: id, a, b } = await newHousehold();
		await upload(id, a);
		expect((await call(`/hh/${id}/device`, { method: "DELETE", headers: b.auth })).status).toBe(204);
		// Nobody is left to read A's batch, and B's token no longer works.
		expect(await storedBatches(id)).toBe(0);
		expect((await call(`/hh/${id}/batch`, { headers: b.auth })).status).toBe(401);
		const refused = await upload(id, a);
		expect(refused.status).toBe(409);
		expect(await refused.json()).toEqual({ error: "no_recipients" });
		expect(await storedBatches(id)).toBe(0);

		expect((await call(`/hh/${id}/device`, { method: "DELETE", headers: a.auth })).status).toBe(204);
		expect((await call(`/hh/${id}/batch`, { headers: a.auth })).status).toBe(401);
		const tables = await runInDurableObject(env.HOUSEHOLD.getByName(id), (_, state) =>
			state.storage.sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'device'").toArray(),
		);
		expect(tables).toEqual([]);
	});

	it("blocks registration retries after the household is wiped", async () => {
		const { householdId: id, register, a, b } = await newHousehold();
		await upload(id, b);
		expect((await post("/hh", register)).status).toBe(201);
		expect(await storedBatches(id)).toBe(1);
		expect((await call(`/hh/${id}`, { method: "DELETE", headers: b.auth })).status).toBe(204);
		expect((await call(`/hh/${id}/batch`, { headers: a.auth })).status).toBe(401);
		expect((await call(`/hh/${id}/batch`, { headers: b.auth })).status).toBe(401);
		await runDurableObjectAlarm(env.HOUSEHOLD.getByName(id));
		const retry = await post("/hh", register);
		expect(retry.status).toBe(410);
		expect(await retry.json()).toEqual({ error: "household_ended" });
		expect((await upload(id, a)).status).toBe(401);
	});

	it("clears expired quota usage and repairs a missing alarm", async () => {
		const { householdId: id, a } = await newHousehold();
		const stub = env.HOUSEHOLD.getByName(id);
		await upload(id, a);
		await runInDurableObject(stub, async (_, state) => {
			state.storage.sql.exec("UPDATE batch SET created_at = ?", Date.now() - BATCH_TTL_MS - 1);
			state.storage.sql.exec("UPDATE meta SET bytes = ?", MAX_STORED_BYTES);
			await state.storage.deleteAlarm();
		});
		expect((await upload(id, a)).status).toBe(201);
		expect(await storedBatches(id)).toBe(1);
		expect(await runInDurableObject(stub, (_, state) => state.storage.getAlarm())).not.toBeNull();
	});

	it("drops an upload whose device left while the body was arriving", async () => {
		const { householdId: id, a, b } = await newHousehold();
		const { readable, writable } = new FixedLengthStream(1024);
		const pending = call(`/hh/${id}/batch`, { method: "PUT", headers: { ...a.auth, "X-Epoch": "0", "Content-Length": "1024" }, body: readable });
		expect((await call(`/hh/${id}/device`, { method: "DELETE", headers: a.auth })).status).toBe(204);
		const writer = writable.getWriter();
		await writer.write(new Uint8Array(1024));
		await writer.close();
		expect((await pending).status).toBe(401);
		expect((await fetchBatches(id, b)).batches).toEqual([]);
	});
});
