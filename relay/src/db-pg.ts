import { randomInt } from "node:crypto";
import pg from "pg";
import {
	PAIR_TTL_SECONDS,
	STALE_AFTER_MS,
	safeEqualHex,
	type AuthCodeRecord,
	type ConsentRecord,
	type GrantRecord,
	type OAuthClientRecord,
	type RelayStore,
	type TokenLookup,
} from "./db.js";

const { Pool } = pg;

const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS devices (
	device_id TEXT PRIMARY KEY,
	secret_hash TEXT NOT NULL,
	last_seen BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS pair_codes (
	code TEXT PRIMARY KEY,
	device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
	expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_pair_codes_device ON pair_codes(device_id);

CREATE TABLE IF NOT EXISTS oauth_clients (
	client_id TEXT PRIMARY KEY,
	client_name TEXT NOT NULL,
	redirect_uris TEXT NOT NULL,
	token_endpoint_auth_method TEXT NOT NULL,
	client_secret_hash TEXT,
	grant_types TEXT NOT NULL,
	response_types TEXT NOT NULL,
	created_at BIGINT NOT NULL,
	expires_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS cimd_cache (
	client_id TEXT PRIMARY KEY,
	document_json TEXT NOT NULL,
	expires_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS oauth_consents (
	handle TEXT PRIMARY KEY,
	client_id TEXT NOT NULL,
	redirect_uri TEXT NOT NULL,
	state TEXT,
	scope TEXT NOT NULL,
	code_challenge TEXT NOT NULL,
	resource TEXT NOT NULL,
	cookie_token_hash TEXT NOT NULL,
	expires_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS oauth_codes (
	code_hash TEXT PRIMARY KEY,
	client_id TEXT NOT NULL,
	device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
	redirect_uri TEXT NOT NULL,
	scope TEXT NOT NULL,
	code_challenge TEXT NOT NULL,
	resource TEXT NOT NULL,
	client_name TEXT NOT NULL,
	revoke_existing INTEGER NOT NULL,
	expires_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS oauth_grants (
	grant_id TEXT PRIMARY KEY,
	device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
	client_id TEXT NOT NULL,
	client_name TEXT NOT NULL,
	redirect_uri TEXT NOT NULL,
	scope TEXT NOT NULL,
	resource TEXT NOT NULL,
	created_at BIGINT NOT NULL,
	expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_oauth_grants_device ON oauth_grants(device_id);

CREATE TABLE IF NOT EXISTS oauth_tokens (
	token_hash TEXT PRIMARY KEY,
	kind TEXT NOT NULL CHECK(kind IN ('access', 'refresh')),
	grant_id TEXT NOT NULL REFERENCES oauth_grants(grant_id) ON DELETE CASCADE,
	prev_refresh_hash TEXT,
	expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_oauth_tokens_grant ON oauth_tokens(grant_id);
CREATE INDEX IF NOT EXISTS idx_oauth_tokens_prev ON oauth_tokens(prev_refresh_hash);

CREATE TABLE IF NOT EXISTS client_assertion_jtis (
	jti_hash TEXT PRIMARY KEY,
	expires_at BIGINT NOT NULL
);
`;

/**
 * PostgreSQL persistence layer implementing the same contract as SQLite RelayDb.
 * Selected automatically when DATABASE_URL is set to a postgres:// or postgresql:// URI.
 */
export class PostgresRelayStore implements RelayStore {
	private constructor(private readonly pool: pg.Pool) {}

	static async connect(connectionString: string): Promise<PostgresRelayStore> {
		const pool = new Pool({ connectionString });
		try {
			await pool.query(SCHEMA_SQL);
		} catch (err) {
			await pool.end().catch(() => {});
			throw err;
		}
		return new PostgresRelayStore(pool);
	}

	async close(): Promise<void> {
		await this.pool.end();
	}

	async registerDevice(deviceId: string, secretHash: string, now = Date.now()): Promise<void> {
		await this.pool.query(
			"INSERT INTO devices (device_id, secret_hash, last_seen) VALUES ($1, $2, $3)",
			[deviceId, secretHash, now],
		);
	}

	async verifyDevice(deviceId: string, secretHash: string, now = Date.now()): Promise<boolean> {
		const res = await this.pool.query<{ secret_hash: string }>(
			"SELECT secret_hash FROM devices WHERE device_id = $1",
			[deviceId],
		);
		const row = res.rows[0];
		if (!row || !safeEqualHex(row.secret_hash, secretHash)) return false;
		await this.pool.query("UPDATE devices SET last_seen = $1 WHERE device_id = $2", [now, deviceId]);
		return true;
	}

	async isDeviceStale(deviceId: string, now = Date.now()): Promise<boolean> {
		const res = await this.pool.query<{ last_seen: string }>(
			"SELECT last_seen FROM devices WHERE device_id = $1",
			[deviceId],
		);
		const row = res.rows[0];
		return row === undefined || now - Number(row.last_seen) > STALE_AFTER_MS;
	}

	async setDeviceLastSeen(deviceId: string, lastSeen: number): Promise<void> {
		await this.pool.query("UPDATE devices SET last_seen = $1 WHERE device_id = $2", [lastSeen, deviceId]);
	}

	async wipeDevice(deviceId: string): Promise<void> {
		await this.pool.query("DELETE FROM devices WHERE device_id = $1", [deviceId]);
	}

	async issuePairCode(deviceId: string, now = Date.now()): Promise<string> {
		const expiresAt = now + PAIR_TTL_SECONDS * 1000;
		const client = await this.pool.connect();
		try {
			await client.query("BEGIN");
			await client.query("DELETE FROM pair_codes WHERE expires_at <= $1 OR device_id = $2", [now, deviceId]);
			for (let attempt = 0; attempt < 20; attempt++) {
				const code = randomInt(0, 1_000_000).toString().padStart(6, "0");
				const existing = await client.query("SELECT 1 FROM pair_codes WHERE code = $1", [code]);
				if (existing.rowCount && existing.rowCount > 0) continue;
				await client.query(
					"INSERT INTO pair_codes (code, device_id, expires_at) VALUES ($1, $2, $3)",
					[code, deviceId, expiresAt],
				);
				await client.query("COMMIT");
				return code;
			}
			throw new Error("Could not allocate unique pairing code");
		} catch (err) {
			await client.query("ROLLBACK").catch(() => {});
			throw err;
		} finally {
			client.release();
		}
	}

	async consumePairCode(code: string, now = Date.now()): Promise<string | null> {
		const res = await this.pool.query<{ device_id: string }>(
			"DELETE FROM pair_codes WHERE code = $1 AND expires_at > $2 RETURNING device_id",
			[code, now],
		);
		return res.rows[0]?.device_id ?? null;
	}

	async createClient(client: OAuthClientRecord): Promise<void> {
		await this.pool.query(
			`INSERT INTO oauth_clients (
				client_id, client_name, redirect_uris, token_endpoint_auth_method,
				client_secret_hash, grant_types, response_types, created_at, expires_at
			) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
			[
				client.clientId,
				client.clientName,
				JSON.stringify(client.redirectUris),
				client.tokenEndpointAuthMethod,
				client.clientSecretHash,
				JSON.stringify(client.grantTypes),
				JSON.stringify(client.responseTypes),
				client.createdAt,
				client.expiresAt,
			],
		);
	}

	async getClient(clientId: string, now = Date.now()): Promise<OAuthClientRecord | null> {
		const res = await this.pool.query<Record<string, unknown>>(
			"SELECT * FROM oauth_clients WHERE client_id = $1 AND expires_at > $2",
			[clientId, now],
		);
		const row = res.rows[0];
		if (!row) return null;
		return {
			clientId: String(row.client_id),
			clientName: String(row.client_name),
			redirectUris: JSON.parse(String(row.redirect_uris)) as string[],
			tokenEndpointAuthMethod: String(row.token_endpoint_auth_method),
			clientSecretHash: row.client_secret_hash ? String(row.client_secret_hash) : null,
			grantTypes: JSON.parse(String(row.grant_types)) as string[],
			responseTypes: JSON.parse(String(row.response_types)) as string[],
			createdAt: Number(row.created_at),
			expiresAt: Number(row.expires_at),
		};
	}

	async extendClientExpiry(clientId: string, newExpiresAt: number): Promise<void> {
		await this.pool.query(
			"UPDATE oauth_clients SET expires_at = $1 WHERE client_id = $2 AND expires_at < $1",
			[newExpiresAt, clientId],
		);
	}

	async getCimdCache(clientId: string, now = Date.now()): Promise<string | null> {
		const res = await this.pool.query<{ document_json: string }>(
			"SELECT document_json FROM cimd_cache WHERE client_id = $1 AND expires_at > $2",
			[clientId, now],
		);
		return res.rows[0]?.document_json ?? null;
	}

	async setCimdCache(clientId: string, documentJson: string, expiresAt: number): Promise<void> {
		await this.pool.query(
			`INSERT INTO cimd_cache (client_id, document_json, expires_at)
			 VALUES ($1, $2, $3)
			 ON CONFLICT(client_id) DO UPDATE SET document_json = EXCLUDED.document_json, expires_at = EXCLUDED.expires_at`,
			[clientId, documentJson, expiresAt],
		);
	}

	async deleteCimdCache(clientId: string): Promise<void> {
		await this.pool.query("DELETE FROM cimd_cache WHERE client_id = $1", [clientId]);
	}

	async createConsent(c: ConsentRecord): Promise<void> {
		await this.pool.query(
			`INSERT INTO oauth_consents (
				handle, client_id, redirect_uri, state, scope, code_challenge, resource, cookie_token_hash, expires_at
			) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
			[
				c.handle,
				c.clientId,
				c.redirectUri,
				c.state,
				JSON.stringify(c.scope),
				c.codeChallenge,
				c.resource,
				c.cookieTokenHash,
				c.expiresAt,
			],
		);
	}

	async getConsentClientId(handle: string): Promise<string | null> {
		const res = await this.pool.query<{ client_id: string }>(
			"SELECT client_id FROM oauth_consents WHERE handle = $1",
			[handle],
		);
		return res.rows[0]?.client_id ?? null;
	}

	async verifyConsentCookie(handle: string, cookieTokenHash: string, now = Date.now()): Promise<boolean> {
		const res = await this.pool.query<{ cookie_token_hash: string; expires_at: string }>(
			"SELECT cookie_token_hash, expires_at FROM oauth_consents WHERE handle = $1",
			[handle],
		);
		const row = res.rows[0];
		return row !== undefined && Number(row.expires_at) > now && safeEqualHex(row.cookie_token_hash, cookieTokenHash);
	}

	async consumeConsent(handle: string, cookieTokenHash: string, now = Date.now()): Promise<ConsentRecord | null> {
		const res = await this.pool.query<Record<string, unknown>>(
			"SELECT * FROM oauth_consents WHERE handle = $1 AND expires_at > $2",
			[handle, now],
		);
		const row = res.rows[0];
		if (!row || !safeEqualHex(String(row.cookie_token_hash), cookieTokenHash)) return null;
		const deleted = await this.pool.query(
			"DELETE FROM oauth_consents WHERE handle = $1 RETURNING handle",
			[handle],
		);
		if (!deleted.rowCount) return null;
		return {
			handle: String(row.handle),
			clientId: String(row.client_id),
			redirectUri: String(row.redirect_uri),
			state: row.state === null ? null : String(row.state),
			scope: JSON.parse(String(row.scope)) as string[],
			codeChallenge: String(row.code_challenge),
			resource: String(row.resource),
			cookieTokenHash: String(row.cookie_token_hash),
			expiresAt: Number(row.expires_at),
		};
	}

	async createAuthCode(c: AuthCodeRecord): Promise<void> {
		await this.pool.query(
			`INSERT INTO oauth_codes (
				code_hash, client_id, device_id, redirect_uri, scope, code_challenge, resource, client_name, revoke_existing, expires_at
			) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)`,
			[
				c.codeHash,
				c.clientId,
				c.deviceId,
				c.redirectUri,
				JSON.stringify(c.scope),
				c.codeChallenge,
				c.resource,
				c.clientName,
				c.revokeExisting ? 1 : 0,
				c.expiresAt,
			],
		);
	}

	async consumeAuthCode(codeHash: string, now = Date.now()): Promise<AuthCodeRecord | null> {
		const res = await this.pool.query<Record<string, unknown>>(
			"DELETE FROM oauth_codes WHERE code_hash = $1 AND expires_at > $2 RETURNING *",
			[codeHash, now],
		);
		const row = res.rows[0];
		if (!row) return null;
		return {
			codeHash: String(row.code_hash),
			clientId: String(row.client_id),
			deviceId: String(row.device_id),
			redirectUri: String(row.redirect_uri),
			scope: JSON.parse(String(row.scope)) as string[],
			codeChallenge: String(row.code_challenge),
			resource: String(row.resource),
			clientName: String(row.client_name),
			revokeExisting: Number(row.revoke_existing) === 1,
			expiresAt: Number(row.expires_at),
		};
	}

	async createGrantWithTokens(
		grant: GrantRecord,
		accessToken: { tokenHash: string; expiresAt: number },
		refreshToken: { tokenHash: string; expiresAt: number },
		revokeScope: "none" | "same_client_all" | "same_client_and_redirect",
	): Promise<void> {
		const client = await this.pool.connect();
		try {
			await client.query("BEGIN");
			await client.query(
				`INSERT INTO oauth_grants (
					grant_id, device_id, client_id, client_name, redirect_uri, scope, resource, created_at, expires_at
				) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
				[
					grant.grantId,
					grant.deviceId,
					grant.clientId,
					grant.clientName,
					grant.redirectUri,
					JSON.stringify(grant.scope),
					grant.resource,
					grant.createdAt,
					grant.expiresAt,
				],
			);

			await client.query(
				"INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES ($1, 'access', $2, NULL, $3)",
				[accessToken.tokenHash, grant.grantId, accessToken.expiresAt],
			);
			await client.query(
				"INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES ($1, 'refresh', $2, NULL, $3)",
				[refreshToken.tokenHash, grant.grantId, refreshToken.expiresAt],
			);

			if (revokeScope === "same_client_all") {
				await client.query(
					"DELETE FROM oauth_grants WHERE device_id = $1 AND client_id = $2 AND resource = $3 AND grant_id != $4",
					[grant.deviceId, grant.clientId, grant.resource, grant.grantId],
				);
			} else if (revokeScope === "same_client_and_redirect") {
				await client.query(
					"DELETE FROM oauth_grants WHERE device_id = $1 AND client_id = $2 AND redirect_uri = $3 AND resource = $4 AND grant_id != $5",
					[grant.deviceId, grant.clientId, grant.redirectUri, grant.resource, grant.grantId],
				);
			}
			await client.query("COMMIT");
		} catch (err) {
			await client.query("ROLLBACK").catch(() => {});
			throw err;
		} finally {
			client.release();
		}
	}

	async listGrants(deviceId: string, now = Date.now()): Promise<GrantRecord[]> {
		const res = await this.pool.query<Record<string, unknown>>(
			"SELECT * FROM oauth_grants WHERE device_id = $1 AND expires_at > $2 ORDER BY created_at DESC",
			[deviceId, now],
		);
		return res.rows.map(mapGrantRow);
	}

	async revokeGrant(grantId: string, deviceId: string): Promise<boolean> {
		const res = await this.pool.query(
			"DELETE FROM oauth_grants WHERE grant_id = $1 AND device_id = $2",
			[grantId, deviceId],
		);
		return (res.rowCount ?? 0) > 0;
	}

	async revokeAllGrantsForDevice(deviceId: string): Promise<void> {
		await this.pool.query("DELETE FROM oauth_grants WHERE device_id = $1", [deviceId]);
	}

	async findToken(tokenHash: string, kind: "access" | "refresh", now = Date.now()): Promise<TokenLookup | null> {
		const res = await this.pool.query<Record<string, unknown>>(
			`SELECT
				t.token_hash, t.kind, t.grant_id, t.prev_refresh_hash, t.expires_at AS token_expires_at,
				g.device_id, g.client_id, g.client_name, g.redirect_uri, g.scope, g.resource, g.created_at, g.expires_at AS grant_expires_at
			 FROM oauth_tokens t
			 JOIN oauth_grants g ON g.grant_id = t.grant_id
			 WHERE (t.token_hash = $1 OR ($2::text = 'refresh' AND t.prev_refresh_hash = $1))
			   AND t.kind = $2::text
			   AND t.expires_at > $3
			   AND g.expires_at > $3`,
			[tokenHash, kind, now],
		);
		const row = res.rows[0];
		if (!row) return null;
		return {
			tokenHash: String(row.token_hash),
			kind,
			grantId: String(row.grant_id),
			prevRefreshHash: row.prev_refresh_hash ? String(row.prev_refresh_hash) : null,
			expiresAt: Number(row.token_expires_at),
			grant: {
				grantId: String(row.grant_id),
				deviceId: String(row.device_id),
				clientId: String(row.client_id),
				clientName: String(row.client_name),
				redirectUri: String(row.redirect_uri),
				scope: JSON.parse(String(row.scope)) as string[],
				resource: String(row.resource),
				createdAt: Number(row.created_at),
				expiresAt: Number(row.grant_expires_at),
			},
		};
	}

	async rotateRefreshToken(
		matched: TokenLookup,
		presentedHash: string,
		newAccess: { tokenHash: string; expiresAt: number },
		newRefresh: { tokenHash: string; expiresAt: number },
		newGrantExpiresAt: number,
	): Promise<void> {
		const client = await this.pool.connect();
		try {
			await client.query("BEGIN");
			await client.query("UPDATE oauth_grants SET expires_at = $1 WHERE grant_id = $2", [
				newGrantExpiresAt,
				matched.grantId,
			]);
			await client.query(
				"INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES ($1, 'access', $2, NULL, $3)",
				[newAccess.tokenHash, matched.grantId, newAccess.expiresAt],
			);
			await client.query(
				"DELETE FROM oauth_tokens WHERE token_hash = $1 AND kind = 'refresh'",
				[matched.tokenHash],
			);
			await client.query(
				"INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES ($1, 'refresh', $2, $3, $4)",
				[newRefresh.tokenHash, matched.grantId, presentedHash, newRefresh.expiresAt],
			);
			await client.query("COMMIT");
		} catch (err) {
			await client.query("ROLLBACK").catch(() => {});
			throw err;
		} finally {
			client.release();
		}
	}

	async recordAssertionJti(jtiHash: string, expiresAt: number, now = Date.now()): Promise<boolean> {
		await this.pool.query("DELETE FROM client_assertion_jtis WHERE expires_at <= $1", [now]);
		const existing = await this.pool.query(
			"SELECT 1 FROM client_assertion_jtis WHERE jti_hash = $1",
			[jtiHash],
		);
		if (existing.rowCount && existing.rowCount > 0) return false;
		await this.pool.query(
			"INSERT INTO client_assertion_jtis (jti_hash, expires_at) VALUES ($1, $2)",
			[jtiHash, expiresAt],
		);
		return true;
	}

	async purgeExpired(now = Date.now()): Promise<void> {
		await this.pool.query("DELETE FROM pair_codes WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM oauth_consents WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM oauth_codes WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM oauth_tokens WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM oauth_grants WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM oauth_clients WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM cimd_cache WHERE expires_at <= $1", [now]);
		await this.pool.query("DELETE FROM client_assertion_jtis WHERE expires_at <= $1", [now]);
	}
}

function mapGrantRow(row: Record<string, unknown>): GrantRecord {
	return {
		grantId: String(row.grant_id),
		deviceId: String(row.device_id),
		clientId: String(row.client_id),
		clientName: String(row.client_name),
		redirectUri: String(row.redirect_uri),
		scope: JSON.parse(String(row.scope)) as string[],
		resource: String(row.resource),
		createdAt: Number(row.created_at),
		expiresAt: Number(row.expires_at),
	};
}
