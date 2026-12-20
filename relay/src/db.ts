import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { randomInt, timingSafeEqual } from "node:crypto";

export const STALE_AFTER_MS = 30 * 24 * 60 * 60 * 1000;
export const PAIR_TTL_SECONDS = 300;

export type OAuthClientRecord = {
	clientId: string;
	clientName: string;
	redirectUris: string[];
	tokenEndpointAuthMethod: string;
	clientSecretHash: string | null;
	grantTypes: string[];
	responseTypes: string[];
	createdAt: number;
	expiresAt: number;
};

export type ConsentRecord = {
	handle: string;
	clientId: string;
	redirectUri: string;
	state: string | null;
	scope: string[];
	codeChallenge: string;
	resource: string;
	cookieTokenHash: string;
	expiresAt: number;
};

export type AuthCodeRecord = {
	codeHash: string;
	clientId: string;
	deviceId: string;
	redirectUri: string;
	scope: string[];
	codeChallenge: string;
	resource: string;
	clientName: string;
	revokeExisting: boolean;
	expiresAt: number;
};

export type GrantRecord = {
	grantId: string;
	deviceId: string;
	clientId: string;
	clientName: string;
	redirectUri: string;
	scope: string[];
	resource: string;
	createdAt: number;
	expiresAt: number;
};

export type TokenLookup = {
	tokenHash: string;
	kind: "access" | "refresh";
	grantId: string;
	prevRefreshHash: string | null;
	expiresAt: number;
	grant: GrantRecord;
};

/**
 * SQLite persistence layer for device registrations, pairing codes, and OAuth 2.1 state.
 * Stores no financial data — only device secret hashes, short-lived pairing codes, and hashed OAuth tokens.
 */
export interface RelayStore {
	close(): Promise<void> | void;
	registerDevice(deviceId: string, secretHash: string, now?: number): Promise<void>;
	verifyDevice(deviceId: string, secretHash: string, now?: number): Promise<boolean>;
	isDeviceStale(deviceId: string, now?: number): Promise<boolean>;
	setDeviceLastSeen(deviceId: string, lastSeen: number): Promise<void>;
	wipeDevice(deviceId: string): Promise<void>;
	issuePairCode(deviceId: string, now?: number): Promise<string>;
	consumePairCode(code: string, now?: number): Promise<string | null>;
	createClient(client: OAuthClientRecord): Promise<void>;
	getClient(clientId: string, now?: number): Promise<OAuthClientRecord | null>;
	extendClientExpiry(clientId: string, newExpiresAt: number): Promise<void>;
	getCimdCache(clientId: string, now?: number): Promise<string | null>;
	setCimdCache(clientId: string, documentJson: string, expiresAt: number): Promise<void>;
	deleteCimdCache(clientId: string): Promise<void>;
	createConsent(c: ConsentRecord): Promise<void>;
	getConsentClientId(handle: string): Promise<string | null>;
	verifyConsentCookie(handle: string, cookieTokenHash: string, now?: number): Promise<boolean>;
	consumeConsent(handle: string, cookieTokenHash: string, now?: number): Promise<ConsentRecord | null>;
	createAuthCode(c: AuthCodeRecord): Promise<void>;
	consumeAuthCode(codeHash: string, now?: number): Promise<AuthCodeRecord | null>;
	createGrantWithTokens(
		grant: GrantRecord,
		accessToken: { tokenHash: string; expiresAt: number },
		refreshToken: { tokenHash: string; expiresAt: number },
		revokeScope: "none" | "same_client_all" | "same_client_and_redirect",
	): Promise<void>;
	listGrants(deviceId: string, now?: number): Promise<GrantRecord[]>;
	revokeGrant(grantId: string, deviceId: string): Promise<boolean>;
	revokeAllGrantsForDevice(deviceId: string): Promise<void>;
	findToken(tokenHash: string, kind: "access" | "refresh", now?: number): Promise<TokenLookup | null>;
	rotateRefreshToken(
		matched: TokenLookup,
		presentedHash: string,
		newAccess: { tokenHash: string; expiresAt: number },
		newRefresh: { tokenHash: string; expiresAt: number },
		newGrantExpiresAt: number,
	): Promise<void>;
	recordAssertionJti(jtiHash: string, expiresAt: number, now?: number): Promise<boolean>;
	purgeExpired(now?: number): Promise<void>;
}

export class RelayDb {
	readonly sqlite: DatabaseSync;

	constructor(dbPath: string) {
		if (dbPath !== ":memory:") {
			mkdirSync(dirname(dbPath), { recursive: true });
		}
		this.sqlite = new DatabaseSync(dbPath);
		this.sqlite.exec(`
			PRAGMA journal_mode = WAL;
			PRAGMA foreign_keys = ON;
			PRAGMA busy_timeout = 5000;

			CREATE TABLE IF NOT EXISTS devices (
				device_id TEXT PRIMARY KEY,
				secret_hash TEXT NOT NULL,
				last_seen INTEGER NOT NULL
			);

			CREATE TABLE IF NOT EXISTS pair_codes (
				code TEXT PRIMARY KEY,
				device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
				expires_at INTEGER NOT NULL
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
				created_at INTEGER NOT NULL,
				expires_at INTEGER NOT NULL
			);

			CREATE TABLE IF NOT EXISTS cimd_cache (
				client_id TEXT PRIMARY KEY,
				document_json TEXT NOT NULL,
				expires_at INTEGER NOT NULL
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
				expires_at INTEGER NOT NULL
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
				expires_at INTEGER NOT NULL
			);

			CREATE TABLE IF NOT EXISTS oauth_grants (
				grant_id TEXT PRIMARY KEY,
				device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
				client_id TEXT NOT NULL,
				client_name TEXT NOT NULL,
				redirect_uri TEXT NOT NULL,
				scope TEXT NOT NULL,
				resource TEXT NOT NULL,
				created_at INTEGER NOT NULL,
				expires_at INTEGER NOT NULL
			);
			CREATE INDEX IF NOT EXISTS idx_oauth_grants_device ON oauth_grants(device_id);

			CREATE TABLE IF NOT EXISTS oauth_tokens (
				token_hash TEXT PRIMARY KEY,
				kind TEXT NOT NULL CHECK(kind IN ('access', 'refresh')),
				grant_id TEXT NOT NULL REFERENCES oauth_grants(grant_id) ON DELETE CASCADE,
				prev_refresh_hash TEXT,
				expires_at INTEGER NOT NULL
			);
			CREATE INDEX IF NOT EXISTS idx_oauth_tokens_grant ON oauth_tokens(grant_id);
			CREATE INDEX IF NOT EXISTS idx_oauth_tokens_prev ON oauth_tokens(prev_refresh_hash);

			CREATE TABLE IF NOT EXISTS client_assertion_jtis (
				jti_hash TEXT PRIMARY KEY,
				expires_at INTEGER NOT NULL
			);
		`);
	}

	close(): void {
		this.sqlite.close();
	}

	// ── Devices & Pairing ──────────────────────────────────────────────────────────────────────

	registerDevice(deviceId: string, secretHash: string, now = Date.now()): void {
		this.sqlite
			.prepare("INSERT INTO devices (device_id, secret_hash, last_seen) VALUES (?, ?, ?)")
			.run(deviceId, secretHash, now);
	}

	verifyDevice(deviceId: string, secretHash: string, now = Date.now()): boolean {
		const row = this.sqlite
			.prepare("SELECT secret_hash FROM devices WHERE device_id = ?")
			.get(deviceId) as { secret_hash: string } | undefined;
		if (!row || !safeEqualHex(row.secret_hash, secretHash)) return false;
		this.sqlite.prepare("UPDATE devices SET last_seen = ? WHERE device_id = ?").run(now, deviceId);
		return true;
	}

	isDeviceStale(deviceId: string, now = Date.now()): boolean {
		const row = this.sqlite
			.prepare("SELECT last_seen FROM devices WHERE device_id = ?")
			.get(deviceId) as { last_seen: number } | undefined;
		return row === undefined || now - row.last_seen > STALE_AFTER_MS;
	}

	setDeviceLastSeen(deviceId: string, lastSeen: number): void {
		this.sqlite.prepare("UPDATE devices SET last_seen = ? WHERE device_id = ?").run(lastSeen, deviceId);
	}

	wipeDevice(deviceId: string): void {
		this.sqlite.prepare("DELETE FROM devices WHERE device_id = ?").run(deviceId);
	}

	/** Generates a globally unique 6-digit pairing code for `deviceId`, replacing any prior code for it. */
	issuePairCode(deviceId: string, now = Date.now()): string {
		const expiresAt = now + PAIR_TTL_SECONDS * 1000;
		this.sqlite.exec("BEGIN IMMEDIATE");
		try {
			this.sqlite.prepare("DELETE FROM pair_codes WHERE expires_at <= ? OR device_id = ?").run(now, deviceId);
			for (let attempt = 0; attempt < 20; attempt++) {
				const code = randomInt(0, 1_000_000).toString().padStart(6, "0");
				const existing = this.sqlite.prepare("SELECT 1 FROM pair_codes WHERE code = ?").get(code);
				if (existing) continue;
				this.sqlite
					.prepare("INSERT INTO pair_codes (code, device_id, expires_at) VALUES (?, ?, ?)")
					.run(code, deviceId, expiresAt);
				this.sqlite.exec("COMMIT");
				return code;
			}
			throw new Error("Could not allocate unique pairing code");
		} catch (err) {
			try {
				this.sqlite.exec("ROLLBACK");
			} catch {
				// already rolled back
			}
			throw err;
		}
	}

	/** Atomically consumes a valid pairing code; returns the owning `deviceId` for at most one caller. */
	consumePairCode(code: string, now = Date.now()): string | null {
		const row = this.sqlite
			.prepare("DELETE FROM pair_codes WHERE code = ? AND expires_at > ? RETURNING device_id")
			.get(code, now) as { device_id: string } | undefined;
		return row?.device_id ?? null;
	}

	// ── OAuth Clients & CIMD Cache ─────────────────────────────────────────────────────────────

	createClient(client: OAuthClientRecord): void {
		this.sqlite
			.prepare(
				`INSERT INTO oauth_clients (
					client_id, client_name, redirect_uris, token_endpoint_auth_method,
					client_secret_hash, grant_types, response_types, created_at, expires_at
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			)
			.run(
				client.clientId,
				client.clientName,
				JSON.stringify(client.redirectUris),
				client.tokenEndpointAuthMethod,
				client.clientSecretHash,
				JSON.stringify(client.grantTypes),
				JSON.stringify(client.responseTypes),
				client.createdAt,
				client.expiresAt,
			);
	}

	getClient(clientId: string, now = Date.now()): OAuthClientRecord | null {
		const row = this.sqlite
			.prepare("SELECT * FROM oauth_clients WHERE client_id = ? AND expires_at > ?")
			.get(clientId, now) as Record<string, unknown> | undefined;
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

	extendClientExpiry(clientId: string, newExpiresAt: number): void {
		this.sqlite
			.prepare("UPDATE oauth_clients SET expires_at = ? WHERE client_id = ? AND expires_at < ?")
			.run(newExpiresAt, clientId, newExpiresAt);
	}

	getCimdCache(clientId: string, now = Date.now()): string | null {
		const row = this.sqlite
			.prepare("SELECT document_json FROM cimd_cache WHERE client_id = ? AND expires_at > ?")
			.get(clientId, now) as { document_json: string } | undefined;
		return row?.document_json ?? null;
	}

	setCimdCache(clientId: string, documentJson: string, expiresAt: number): void {
		this.sqlite
			.prepare(
				`INSERT INTO cimd_cache (client_id, document_json, expires_at)
				 VALUES (?, ?, ?)
				 ON CONFLICT(client_id) DO UPDATE SET document_json = excluded.document_json, expires_at = excluded.expires_at`,
			)
			.run(clientId, documentJson, expiresAt);
	}

	deleteCimdCache(clientId: string): void {
		this.sqlite.prepare("DELETE FROM cimd_cache WHERE client_id = ?").run(clientId);
	}

	// ── Consents & Authorization Codes ─────────────────────────────────────────────────────────

	createConsent(c: ConsentRecord): void {
		this.sqlite
			.prepare(
				`INSERT INTO oauth_consents (
					handle, client_id, redirect_uri, state, scope, code_challenge, resource, cookie_token_hash, expires_at
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			)
			.run(
				c.handle,
				c.clientId,
				c.redirectUri,
				c.state,
				JSON.stringify(c.scope),
				c.codeChallenge,
				c.resource,
				c.cookieTokenHash,
				c.expiresAt,
			);
	}

	getConsentClientId(handle: string): string | null {
		const row = this.sqlite
			.prepare("SELECT client_id FROM oauth_consents WHERE handle = ?")
			.get(handle) as { client_id: string } | undefined;
		return row?.client_id ?? null;
	}

	verifyConsentCookie(handle: string, cookieTokenHash: string, now = Date.now()): boolean {
		const row = this.sqlite
			.prepare("SELECT cookie_token_hash, expires_at FROM oauth_consents WHERE handle = ?")
			.get(handle) as { cookie_token_hash: string; expires_at: number } | undefined;
		return row !== undefined && row.expires_at > now && safeEqualHex(row.cookie_token_hash, cookieTokenHash);
	}

	consumeConsent(handle: string, cookieTokenHash: string, now = Date.now()): ConsentRecord | null {
		const row = this.sqlite
			.prepare("SELECT * FROM oauth_consents WHERE handle = ? AND expires_at > ?")
			.get(handle, now) as Record<string, unknown> | undefined;
		if (!row || !safeEqualHex(String(row.cookie_token_hash), cookieTokenHash)) return null;
		const deleted = this.sqlite
			.prepare("DELETE FROM oauth_consents WHERE handle = ? RETURNING handle")
			.get(handle);
		if (!deleted) return null;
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

	createAuthCode(c: AuthCodeRecord): void {
		this.sqlite
			.prepare(
				`INSERT INTO oauth_codes (
					code_hash, client_id, device_id, redirect_uri, scope, code_challenge, resource, client_name, revoke_existing, expires_at
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			)
			.run(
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
			);
	}

	consumeAuthCode(codeHash: string, now = Date.now()): AuthCodeRecord | null {
		const row = this.sqlite
			.prepare("DELETE FROM oauth_codes WHERE code_hash = ? AND expires_at > ? RETURNING *")
			.get(codeHash, now) as Record<string, unknown> | undefined;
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

	// ── Grants & Tokens ────────────────────────────────────────────────────────────────────────

	createGrantWithTokens(
		grant: GrantRecord,
		accessToken: { tokenHash: string; expiresAt: number },
		refreshToken: { tokenHash: string; expiresAt: number },
		revokeScope: "none" | "same_client_all" | "same_client_and_redirect",
	): void {
		this.sqlite.exec("BEGIN IMMEDIATE");
		try {
			this.sqlite
				.prepare(
					`INSERT INTO oauth_grants (
						grant_id, device_id, client_id, client_name, redirect_uri, scope, resource, created_at, expires_at
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
				)
				.run(
					grant.grantId,
					grant.deviceId,
					grant.clientId,
					grant.clientName,
					grant.redirectUri,
					JSON.stringify(grant.scope),
					grant.resource,
					grant.createdAt,
					grant.expiresAt,
				);

			this.sqlite
				.prepare("INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES (?, 'access', ?, NULL, ?)")
				.run(accessToken.tokenHash, grant.grantId, accessToken.expiresAt);
			this.sqlite
				.prepare("INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES (?, 'refresh', ?, NULL, ?)")
				.run(refreshToken.tokenHash, grant.grantId, refreshToken.expiresAt);

			if (revokeScope === "same_client_all") {
				this.sqlite
					.prepare("DELETE FROM oauth_grants WHERE device_id = ? AND client_id = ? AND resource = ? AND grant_id != ?")
					.run(grant.deviceId, grant.clientId, grant.resource, grant.grantId);
			} else if (revokeScope === "same_client_and_redirect") {
				this.sqlite
					.prepare(
						"DELETE FROM oauth_grants WHERE device_id = ? AND client_id = ? AND redirect_uri = ? AND resource = ? AND grant_id != ?",
					)
					.run(grant.deviceId, grant.clientId, grant.redirectUri, grant.resource, grant.grantId);
			}
			this.sqlite.exec("COMMIT");
		} catch (err) {
			try {
				this.sqlite.exec("ROLLBACK");
			} catch {
				// already rolled back
			}
			throw err;
		}
	}

	listGrants(deviceId: string, now = Date.now()): GrantRecord[] {
		const rows = this.sqlite
			.prepare("SELECT * FROM oauth_grants WHERE device_id = ? AND expires_at > ? ORDER BY created_at DESC")
			.all(deviceId, now) as Record<string, unknown>[];
		return rows.map(mapGrantRow);
	}

	revokeGrant(grantId: string, deviceId: string): boolean {
		const res = this.sqlite
			.prepare("DELETE FROM oauth_grants WHERE grant_id = ? AND device_id = ?")
			.run(grantId, deviceId);
		return res.changes > 0;
	}

	revokeAllGrantsForDevice(deviceId: string): void {
		this.sqlite.prepare("DELETE FROM oauth_grants WHERE device_id = ?").run(deviceId);
	}

	findToken(tokenHash: string, kind: "access" | "refresh", now = Date.now()): TokenLookup | null {
		const row = this.sqlite
			.prepare(
				`SELECT
					t.token_hash, t.kind, t.grant_id, t.prev_refresh_hash, t.expires_at AS token_expires_at,
					g.device_id, g.client_id, g.client_name, g.redirect_uri, g.scope, g.resource, g.created_at, g.expires_at AS grant_expires_at
				 FROM oauth_tokens t
				 JOIN oauth_grants g ON g.grant_id = t.grant_id
				 WHERE (t.token_hash = ? OR (? = 'refresh' AND t.prev_refresh_hash = ?))
				   AND t.kind = ?
				   AND t.expires_at > ?
				   AND g.expires_at > ?`,
			)
			.get(tokenHash, kind, tokenHash, kind, now, now) as Record<string, unknown> | undefined;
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

	/**
	 * Rotates a refresh token and mints a fresh access token.
	 * Keeps the immediately-previous refresh hash on the row until the new refresh token is used once,
	 * allowing safe retries if a client lost the HTTP response.
	 */
	rotateRefreshToken(
		matched: TokenLookup,
		presentedHash: string,
		newAccess: { tokenHash: string; expiresAt: number },
		newRefresh: { tokenHash: string; expiresAt: number },
		newGrantExpiresAt: number,
	): void {
		this.sqlite.exec("BEGIN IMMEDIATE");
		try {
			this.sqlite
				.prepare("UPDATE oauth_grants SET expires_at = ? WHERE grant_id = ?")
				.run(newGrantExpiresAt, matched.grantId);
			this.sqlite
				.prepare("INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES (?, 'access', ?, NULL, ?)")
				.run(newAccess.tokenHash, matched.grantId, newAccess.expiresAt);
			// Delete the old current row (which may have matched either token_hash or prev_refresh_hash) and insert replacement.
			this.sqlite
				.prepare("DELETE FROM oauth_tokens WHERE token_hash = ? AND kind = 'refresh'")
				.run(matched.tokenHash);
			this.sqlite
				.prepare("INSERT INTO oauth_tokens (token_hash, kind, grant_id, prev_refresh_hash, expires_at) VALUES (?, 'refresh', ?, ?, ?)")
				.run(newRefresh.tokenHash, matched.grantId, presentedHash, newRefresh.expiresAt);
			this.sqlite.exec("COMMIT");
		} catch (err) {
			try {
				this.sqlite.exec("ROLLBACK");
			} catch {
				// already rolled back
			}
			throw err;
		}
	}

	recordAssertionJti(jtiHash: string, expiresAt: number, now = Date.now()): boolean {
		this.sqlite.prepare("DELETE FROM client_assertion_jtis WHERE expires_at <= ?").run(now);
		const existing = this.sqlite.prepare("SELECT 1 FROM client_assertion_jtis WHERE jti_hash = ?").get(jtiHash);
		if (existing) return false;
		this.sqlite
			.prepare("INSERT INTO client_assertion_jtis (jti_hash, expires_at) VALUES (?, ?)")
			.run(jtiHash, expiresAt);
		return true;
	}

	purgeExpired(now = Date.now()): void {
		this.sqlite.prepare("DELETE FROM pair_codes WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM oauth_consents WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM oauth_codes WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM oauth_tokens WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM oauth_grants WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM oauth_clients WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM cimd_cache WHERE expires_at <= ?").run(now);
		this.sqlite.prepare("DELETE FROM client_assertion_jtis WHERE expires_at <= ?").run(now);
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

export class SqliteRelayStore implements RelayStore {
	constructor(readonly db: RelayDb) {}

	close(): void { this.db.close(); }
	async registerDevice(deviceId: string, secretHash: string, now?: number): Promise<void> { this.db.registerDevice(deviceId, secretHash, now); }
	async verifyDevice(deviceId: string, secretHash: string, now?: number): Promise<boolean> { return this.db.verifyDevice(deviceId, secretHash, now); }
	async isDeviceStale(deviceId: string, now?: number): Promise<boolean> { return this.db.isDeviceStale(deviceId, now); }
	async setDeviceLastSeen(deviceId: string, lastSeen: number): Promise<void> { this.db.setDeviceLastSeen(deviceId, lastSeen); }
	async wipeDevice(deviceId: string): Promise<void> { this.db.wipeDevice(deviceId); }
	async issuePairCode(deviceId: string, now?: number): Promise<string> { return this.db.issuePairCode(deviceId, now); }
	async consumePairCode(code: string, now?: number): Promise<string | null> { return this.db.consumePairCode(code, now); }
	async createClient(client: OAuthClientRecord): Promise<void> { this.db.createClient(client); }
	async getClient(clientId: string, now?: number): Promise<OAuthClientRecord | null> { return this.db.getClient(clientId, now); }
	async extendClientExpiry(clientId: string, newExpiresAt: number): Promise<void> { this.db.extendClientExpiry(clientId, newExpiresAt); }
	async getCimdCache(clientId: string, now?: number): Promise<string | null> { return this.db.getCimdCache(clientId, now); }
	async setCimdCache(clientId: string, documentJson: string, expiresAt: number): Promise<void> { this.db.setCimdCache(clientId, documentJson, expiresAt); }
	async deleteCimdCache(clientId: string): Promise<void> { this.db.deleteCimdCache(clientId); }
	async createConsent(c: ConsentRecord): Promise<void> { this.db.createConsent(c); }
	async getConsentClientId(handle: string): Promise<string | null> { return this.db.getConsentClientId(handle); }
	async verifyConsentCookie(handle: string, cookieTokenHash: string, now?: number): Promise<boolean> { return this.db.verifyConsentCookie(handle, cookieTokenHash, now); }
	async consumeConsent(handle: string, cookieTokenHash: string, now?: number): Promise<ConsentRecord | null> { return this.db.consumeConsent(handle, cookieTokenHash, now); }
	async createAuthCode(c: AuthCodeRecord): Promise<void> { this.db.createAuthCode(c); }
	async consumeAuthCode(codeHash: string, now?: number): Promise<AuthCodeRecord | null> { return this.db.consumeAuthCode(codeHash, now); }
	async createGrantWithTokens(
		grant: GrantRecord,
		accessToken: { tokenHash: string; expiresAt: number },
		refreshToken: { tokenHash: string; expiresAt: number },
		revokeScope: "none" | "same_client_all" | "same_client_and_redirect",
	): Promise<void> { this.db.createGrantWithTokens(grant, accessToken, refreshToken, revokeScope); }
	async listGrants(deviceId: string, now?: number): Promise<GrantRecord[]> { return this.db.listGrants(deviceId, now); }
	async revokeGrant(grantId: string, deviceId: string): Promise<boolean> { return this.db.revokeGrant(grantId, deviceId); }
	async revokeAllGrantsForDevice(deviceId: string): Promise<void> { this.db.revokeAllGrantsForDevice(deviceId); }
	async findToken(tokenHash: string, kind: "access" | "refresh", now?: number): Promise<TokenLookup | null> { return this.db.findToken(tokenHash, kind, now); }
	async rotateRefreshToken(
		matched: TokenLookup,
		presentedHash: string,
		newAccess: { tokenHash: string; expiresAt: number },
		newRefresh: { tokenHash: string; expiresAt: number },
		newGrantExpiresAt: number,
	): Promise<void> { this.db.rotateRefreshToken(matched, presentedHash, newAccess, newRefresh, newGrantExpiresAt); }
	async recordAssertionJti(jtiHash: string, expiresAt: number, now?: number): Promise<boolean> { return this.db.recordAssertionJti(jtiHash, expiresAt, now); }
	async purgeExpired(now?: number): Promise<void> { this.db.purgeExpired(now); }
}

export function safeEqualHex(a: string, b: string): boolean {
	if (a.length !== b.length) return false;
	return timingSafeEqual(Buffer.from(a, "utf8"), Buffer.from(b, "utf8"));
}
