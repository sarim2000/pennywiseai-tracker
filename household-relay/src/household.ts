import { DurableObject } from "cloudflare:workers";
import { b64url, json, sha256Hex, utcDay } from "./util";

/** Batches are padded by the phone to exactly one of these sizes, so their length says little. */
export const BUCKETS = [1, 4, 16, 64, 256].map((k) => k * 1024);
export const MAX_STORED_BYTES = 32 * 1024 * 1024;
export const MAX_DAILY_REQUESTS = 2000;
export const BATCH_TTL_MS = 45 * 24 * 60 * 60 * 1000;
const MAX_RESPONSE_BYTES = 1024 * 1024;

export type Registration = { deviceId: string; tokenHash: string };

/**
 * One per household. Holds the member devices (token hashes), the highest epoch seen, the encrypted
 * batches and how far each device has read. It can't read a batch.
 */
export class Household extends DurableObject<Env> {
	private sql<T extends Record<string, SqlStorageValue>>(query: string, ...args: SqlStorageValue[]) {
		return this.ctx.storage.sql.exec<T>(query, ...args);
	}

	/** Called after the Worker checked every device's signature and spent the challenge. */
	create(devices: Registration[]): boolean {
		if (this.hasTable("ended")) return false;
		// A retry of the same registration (the Registry lets only the same roster through) finds it done.
		if (this.hasTable("device")) return true;
		// Tables appear only here, so a request for an id nobody registered writes nothing.
		// `sent` is the last seq handed to the device; `cursor` (its ack) can't pass it.
		this.sql("CREATE TABLE device (device_id TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE, cursor INTEGER NOT NULL DEFAULT 0, sent INTEGER NOT NULL DEFAULT 0)");
		this.sql("CREATE TABLE batch (seq INTEGER PRIMARY KEY AUTOINCREMENT, author TEXT NOT NULL, epoch INTEGER NOT NULL, data BLOB NOT NULL, created_at INTEGER NOT NULL)");
		// `bytes` is kept by triggers, so the storage quota never has to scan the queue.
		this.sql("CREATE TABLE meta (epoch INTEGER NOT NULL, day TEXT NOT NULL, requests INTEGER NOT NULL, bytes INTEGER NOT NULL DEFAULT 0)");
		this.sql("CREATE TRIGGER batch_in AFTER INSERT ON batch BEGIN UPDATE meta SET bytes = bytes + length(NEW.data); END");
		this.sql("CREATE TRIGGER batch_out AFTER DELETE ON batch BEGIN UPDATE meta SET bytes = bytes - length(OLD.data); END");
		this.sql("INSERT INTO meta (epoch, day, requests) VALUES (0, '', 0)");
		for (const d of devices) this.sql("INSERT INTO device (device_id, token_hash) VALUES (?, ?)", d.deviceId, d.tokenHash);
		return true;
	}

	async fetch(request: Request): Promise<Response> {
		const { pathname, searchParams } = new URL(request.url);
		const route = `${request.method} /${pathname.split("/")[3] ?? ""}`;
		if (!["PUT /batch", "GET /batch", "POST /ack", "DELETE /device", "DELETE /"].includes(route)) return json({ error: "not_found" }, 404);

		const deviceId = await this.authenticate(request);
		if (!deviceId || !this.isMember(deviceId)) return json({ error: "unauthorized" }, 401);
		// Leaving never hits the quota: a partner can't use it up to keep the other's token alive.
		if (request.method !== "DELETE" && !this.countRequest()) return json({ error: "request_quota" }, 429);

		switch (route) {
			case "PUT /batch":
				return this.put(request, deviceId);
			case "GET /batch":
				return this.list(searchParams.get("after") ?? "0", deviceId);
			case "POST /ack":
				return this.ack(request, deviceId);
			case "DELETE /device":
				return this.leave(deviceId);
			default:
				return this.end();
		}
	}

	private async put(request: Request, deviceId: string): Promise<Response> {
		const epochHeader = request.headers.get("X-Epoch") ?? "";
		if (!/^\d{1,15}$/.test(epochHeader)) return json({ error: "bad_epoch" }, 400);
		const data = await request.arrayBuffer();
		if (!BUCKETS.includes(data.byteLength)) return json({ error: "bad_size" }, 400);
		// The device may have left while the body was arriving; nothing from it lands after that.
		if (!this.isMember(deviceId)) return json({ error: "unauthorized" }, 401);
		if (!this.sql("SELECT 1 FROM device WHERE device_id <> ? LIMIT 1", deviceId).toArray().length) {
			return json({ error: "no_recipients" }, 409);
		}

		// The server can't verify epochs, so it only records the highest; phones reject stale ones.
		const epoch = Number(epochHeader);
		const exceedsQuota = () => this.sql<{ bytes: number }>("SELECT bytes FROM meta").one().bytes + data.byteLength > MAX_STORED_BYTES;
		if (exceedsQuota()) {
			this.expireBatches();
			if (exceedsQuota()) {
				await this.repairAlarm();
				return json({ error: "storage_quota" }, 429);
			}
		}

		this.sql("UPDATE meta SET epoch = MAX(epoch, ?)", epoch);
		const { seq } = this.sql<{ seq: number }>(
			"INSERT INTO batch (author, epoch, data, created_at) VALUES (?, ?, ?, ?) RETURNING seq",
			deviceId,
			epoch,
			data,
			Date.now(),
		).one();
		// No alarm (first upload, or Cloudflare dropped one): expire what's due and schedule the next.
		await this.repairAlarm();
		return json({ seq }, 201);
	}

	/** Other devices' batches after the cursor, oldest first, about 1 MiB at a time. Nothing past 45 days, even if the alarm is late. */
	private list(after: string, deviceId: string): Response {
		if (!/^\d{1,15}$/.test(after)) return json({ error: "bad_cursor" }, 400);
		// Never start past what this device was handed, so `sent` (the ack ceiling) can't skip an unread batch.
		const { sent } = this.sql<{ sent: number }>("SELECT sent FROM device WHERE device_id = ?", deviceId).one();
		const batches: { seq: number; author: string; epoch: number; data: string }[] = [];
		let bytes = 0;
		let more = false;
		const rows = this.sql<{ seq: number; author: string; epoch: number; data: ArrayBuffer }>(
			"SELECT seq, author, epoch, data FROM batch WHERE seq > ? AND author <> ? AND created_at > ? ORDER BY seq",
			Math.min(Number(after), sent),
			deviceId,
			Date.now() - BATCH_TTL_MS,
		);
		for (const row of rows) {
			if (batches.length > 0 && bytes + row.data.byteLength > MAX_RESPONSE_BYTES) {
				more = true;
				rows.close();
				break;
			}
			bytes += row.data.byteLength;
			batches.push({ seq: row.seq, author: row.author, epoch: row.epoch, data: b64url(new Uint8Array(row.data)) });
		}
		if (batches.length > 0) this.sql("UPDATE device SET sent = MAX(sent, ?) WHERE device_id = ?", batches[batches.length - 1].seq, deviceId);
		return json({ epoch: this.epoch(), batches, more });
	}

	/** "I have everything up to `cursor`." Never moves back, never past the last batch handed to this device. */
	private async ack(request: Request, deviceId: string): Promise<Response> {
		const cursor = ((await request.json().catch(() => null)) as { cursor?: unknown } | null)?.cursor;
		if (typeof cursor !== "number" || !Number.isSafeInteger(cursor) || cursor < 0) return json({ error: "bad_cursor" }, 400);
		if (!this.isMember(deviceId)) return json({ error: "unauthorized" }, 401); // Left while the body was arriving.
		const old = this.sql<{ cursor: number; sent: number }>("SELECT cursor, sent FROM device WHERE device_id = ?", deviceId).one();
		const next = Math.max(old.cursor, Math.min(cursor, old.sent));
		this.sql("UPDATE device SET cursor = ? WHERE device_id = ?", next, deviceId);
		// Only batches this ack just covered can have become deletable.
		this.prune(old.cursor, next);
		return new Response(null, { status: 204 });
	}

	/** Revokes the calling device. The last one out takes the whole household with it. */
	private async leave(deviceId: string): Promise<Response> {
		// Checked before the row goes, so a failed wipe leaves a token that can retry it.
		if (this.sql<{ n: number }>("SELECT COUNT(*) AS n FROM device").one().n <= 1) return this.end();
		this.sql("DELETE FROM device WHERE device_id = ?", deviceId);
		this.prune();
		return new Response(null, { status: 204 });
	}

	/** Wipes the mailbox and prevents a registration retry from recreating it. */
	private end(): Response {
		this.ctx.storage.transactionSync(() => {
			this.sql("CREATE TABLE ended (marker INTEGER)");
			this.sql("DROP TABLE batch");
			this.sql("DROP TABLE device");
			this.sql("DROP TABLE meta");
		});
		return new Response(null, { status: 204 });
	}

	/** Expiry: batches older than 45 days go even if a device never read them. */
	async alarm(): Promise<void> {
		// A previously scheduled alarm can still fire after the household is wiped.
		if (!this.hasTable("batch")) return;
		this.expireBatches();
		const oldest = this.sql<{ t: number | null }>("SELECT MIN(created_at) AS t FROM batch").one().t;
		if (oldest !== null) await this.ctx.storage.setAlarm(oldest + BATCH_TTL_MS);
	}

	private expireBatches(): void {
		this.sql("DELETE FROM batch WHERE created_at <= ?", Date.now() - BATCH_TTL_MS);
	}

	private async repairAlarm(): Promise<void> {
		if ((await this.ctx.storage.getAlarm()) === null) await this.alarm();
	}

	private hasTable(name: string): boolean {
		return this.sql("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", name).toArray().length > 0;
	}

	/** A batch is gone once every device except its author has acknowledged it. */
	private prune(after = 0, upTo = Number.MAX_SAFE_INTEGER): void {
		this.sql(
			"DELETE FROM batch WHERE seq > ? AND seq <= ? AND NOT EXISTS (SELECT 1 FROM device WHERE device_id <> batch.author AND cursor < batch.seq)",
			after,
			upTo,
		);
	}

	private async authenticate(request: Request): Promise<string | null> {
		const token = (request.headers.get("Authorization") ?? "").match(/^Bearer ([A-Za-z0-9_-]{43})$/)?.[1];
		if (!token) return null;
		const hash = await sha256Hex(token);
		if (!this.hasTable("device")) return null;
		const row = this.sql<{ device_id: string }>("SELECT device_id FROM device WHERE token_hash = ?", hash).toArray()[0];
		return row?.device_id ?? null;
	}

	private isMember(deviceId: string): boolean {
		return this.hasTable("device") && this.sql("SELECT 1 FROM device WHERE device_id = ?", deviceId).toArray().length > 0;
	}

	/** Per-household daily request quota, counted in storage. */
	private countRequest(): boolean {
		const meta = this.sql<{ day: string; requests: number }>("SELECT day, requests FROM meta").one();
		const today = utcDay();
		const n = meta.day === today ? meta.requests + 1 : 1;
		if (n > MAX_DAILY_REQUESTS) return false;
		this.sql("UPDATE meta SET day = ?, requests = ?", today, n);
		return true;
	}

	private epoch(): number {
		return this.sql<{ epoch: number }>("SELECT epoch FROM meta").one().epoch;
	}
}
