import { DurableObject } from "cloudflare:workers";
import { utcDay } from "./util";

export const CHALLENGE_TTL_MS = 5 * 60 * 1000;
const MAX_OPEN_CHALLENGES = 1000;

/**
 * A single instance. Issues registration challenges and enforces the global cap on new households
 * per UTC day. Rate-limit bindings count per location, so the cap lives in storage.
 */
export class Registry extends DurableObject<Env> {
	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		ctx.blockConcurrencyWhile(async () => {
			ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS challenge (household_id TEXT PRIMARY KEY, challenge TEXT NOT NULL, expires_at INTEGER NOT NULL, roster TEXT)");
			ctx.storage.sql.exec("CREATE INDEX IF NOT EXISTS challenge_expiry ON challenge (expires_at)");
			ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS created (day TEXT PRIMARY KEY, n INTEGER NOT NULL)");
		});
	}

	/** False when today's cap is reached: no point pairing for a household that can't be created. */
	issue(householdId: string, challenge: string, cap: number): boolean {
		const now = Date.now();
		this.ctx.storage.sql.exec("DELETE FROM challenge WHERE expires_at <= ?", now);
		if (this.createdToday() >= cap) return false;
		// When full, the oldest goes: a flood of unsigned requests can crowd out challenges, not stop all pairing.
		this.ctx.storage.sql.exec(
			"DELETE FROM challenge WHERE household_id IN (SELECT household_id FROM challenge ORDER BY expires_at DESC LIMIT -1 OFFSET ?)",
			MAX_OPEN_CHALLENGES - 1,
		);
		this.ctx.storage.sql.exec("INSERT INTO challenge (household_id, challenge, expires_at) VALUES (?, ?, ?)", householdId, challenge, now + CHALLENGE_TTL_MS);
		return true;
	}

	/**
	 * Spends the challenge on one roster (a hash) before it expires, and counts the household against today's cap.
	 * Until expiry the same roster gets "ok" again without a second count, so a lost response can be retried.
	 */
	consume(householdId: string, challenge: string, roster: string, cap: number): "ok" | "bad_challenge" | "capacity" {
		const row = this.ctx.storage.sql
			.exec<{ roster: string | null }>("SELECT roster FROM challenge WHERE household_id = ? AND challenge = ? AND expires_at > ?", householdId, challenge, Date.now())
			.toArray()[0];
		if (!row) return "bad_challenge";
		if (row.roster !== null) return row.roster === roster ? "ok" : "bad_challenge";
		const n = this.createdToday();
		if (n >= cap) return "capacity";
		this.ctx.storage.sql.exec("UPDATE challenge SET roster = ? WHERE household_id = ?", roster, householdId);
		const today = utcDay();
		this.ctx.storage.sql.exec("DELETE FROM created WHERE day <> ?", today);
		this.ctx.storage.sql.exec("INSERT OR REPLACE INTO created (day, n) VALUES (?, ?)", today, n + 1);
		return "ok";
	}

	private createdToday(): number {
		return this.ctx.storage.sql.exec<{ n: number }>("SELECT n FROM created WHERE day = ?", utcDay()).toArray()[0]?.n ?? 0;
	}
}
