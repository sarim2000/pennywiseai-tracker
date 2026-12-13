import { createHash, randomBytes } from "node:crypto";
import { createLocalJWKSet, jwtVerify, type JSONWebKeySet } from "jose";
import { isIP } from "node:net";
import type { Context } from "hono";
import { getCookie, setCookie } from "hono/cookie";
import { safeEqualHex, type GrantRecord, type OAuthClientRecord, type RelayDb } from "./db.js";
import type { ConsentDescription } from "./pages.js";
import { SsrfFetchError, ssrfSafeFetch, type SafeFetcher } from "./ssrf.js";

const ACCESS_TOKEN_TTL_MS = 60 * 60 * 1000;
const REFRESH_TOKEN_TTL_MS = 365 * 24 * 60 * 60 * 1000;
const REFRESH_TOKEN_IDLE_TTL_MS = 90 * 24 * 60 * 60 * 1000;
const CLIENT_REGISTRATION_TTL_MS = 90 * 24 * 60 * 60 * 1000;
const AUTH_CODE_TTL_MS = 5 * 60 * 1000;
const CONSENT_TTL_MS = 10 * 60 * 1000;
const CIMD_MAX_BYTES = 5 * 1024;
const JWKS_MAX_BYTES = 64 * 1024;
const CIMD_MAX_CACHE_MS = 7 * 24 * 60 * 60 * 1000;
const CIMD_DEFAULT_CACHE_MS = 5 * 60 * 1000;
const FETCH_TIMEOUT_MS = 10_000;

const SCOPES_SUPPORTED = ["read", "offline_access"] as const;
const REQUIRED_SCOPES = ["read"] as const;
const DANGEROUS_SCHEMES = new Set(["javascript:", "data:", "vbscript:"]);

export class AuthorizationError extends Error {
	constructor(
		public readonly code: string,
		public readonly description: string,
		public readonly redirectTo?: string,
	) {
		super(description);
	}
}

export class CimdFetchError extends Error {
	constructor(
		public readonly reason: string,
		message: string,
	) {
		super(message);
	}
}

export type ResolvedClient = {
	clientId: string;
	clientName: string;
	clientDomain?: string;
	redirectUris: string[];
	authMethods: string[];
	clientSecretHash: string | null;
	grantTypes: string[];
	responseTypes: string[];
	isCimd: boolean;
	jwks?: JSONWebKeySet;
	jwksUri?: string;
	signingAlgs?: string[];
};

export type ParsedAuthRequest = {
	client: ResolvedClient;
	redirectUri: string;
	state: string | null;
	scope: string[];
	codeChallenge: string;
	resource: string;
};

type CimdDocument = {
	client_id: string;
	client_name: string;
	redirect_uris: string[];
	token_endpoint_auth_method?: string;
	token_endpoint_auth_methods_supported?: string[];
	token_endpoint_auth_signing_alg?: string;
	token_endpoint_auth_signing_alg_values_supported?: string[];
	jwks?: JSONWebKeySet;
	jwks_uri?: string;
};

export class OAuthService {
	readonly baseUrl: string;
	readonly resourceUrl: string;
	readonly isHttps: boolean;
	private readonly cookieName: string;
	private readonly fetcher: SafeFetcher;

	constructor(
		baseUrl: string,
		private readonly db: RelayDb,
		fetcher: SafeFetcher = ssrfSafeFetch,
	) {
		this.baseUrl = baseUrl.replace(/\/+$/, "");
		this.resourceUrl = `${this.baseUrl}/mcp`;
		this.isHttps = this.baseUrl.startsWith("https://");
		this.cookieName = this.isHttps ? "__Host-oauth-consent" : "oauth-consent";
		this.fetcher = fetcher;
	}

	protectedResourceMetadata() {
		return {
			resource: this.resourceUrl,
			authorization_servers: [this.baseUrl],
			bearer_methods_supported: ["header"],
			scopes_supported: [...REQUIRED_SCOPES],
		};
	}

	authorizationServerMetadata() {
		return {
			issuer: this.baseUrl,
			authorization_endpoint: `${this.baseUrl}/authorize`,
			token_endpoint: `${this.baseUrl}/oauth/token`,
			registration_endpoint: `${this.baseUrl}/oauth/register`,
			scopes_supported: [...SCOPES_SUPPORTED],
			response_types_supported: ["code"],
			grant_types_supported: ["authorization_code", "refresh_token"],
			code_challenge_methods_supported: ["S256"],
			token_endpoint_auth_methods_supported: ["none", "client_secret_basic", "client_secret_post", "private_key_jwt"],
			token_endpoint_auth_signing_alg_values_supported: ["RS256", "ES256"],
			client_id_metadata_document_supported: true,
			authorization_response_iss_parameter_supported: true,
			protected_resources: [this.resourceUrl],
		};
	}

	/** RFC 7591 Dynamic Client Registration */
	async registerClient(body: unknown): Promise<{ status: number; payload: Record<string, unknown> }> {
		if (!body || typeof body !== "object" || Array.isArray(body)) {
			return { status: 400, payload: { error: "invalid_client_metadata", error_description: "Expected JSON object." } };
		}
		const req = body as Record<string, unknown>;
		const rawRedirects = req.redirect_uris;
		if (!Array.isArray(rawRedirects) || rawRedirects.length === 0 || !rawRedirects.every((u) => typeof u === "string")) {
			return { status: 400, payload: { error: "invalid_redirect_uri", error_description: "redirect_uris must be a non-empty array of strings." } };
		}
		if (rawRedirects.some(hasDangerousScheme) || !rawRedirects.some(isCompliantRedirectUri)) {
			return { status: 400, payload: { error: "invalid_redirect_uri", error_description: "At least one compliant redirect_uri is required." } };
		}

		const clientName = typeof req.client_name === "string" && req.client_name.trim() ? req.client_name.trim() : "AI app";
		const authMethod = negotiateAuthMethod(req.token_endpoint_auth_method, req.token_endpoint_auth_methods_supported);
		if (!authMethod) {
			return { status: 400, payload: { error: "invalid_client_metadata", error_description: "Unsupported token_endpoint_auth_method." } };
		}

		const grantTypes = Array.isArray(req.grant_types) && req.grant_types.every((g) => typeof g === "string")
			? (req.grant_types as string[])
			: ["authorization_code"];
		const responseTypes = Array.isArray(req.response_types) && req.response_types.every((r) => typeof r === "string")
			? (req.response_types as string[])
			: ["code"];

		if (!grantTypes.every((g) => g === "authorization_code" || g === "refresh_token")) {
			return { status: 400, payload: { error: "invalid_client_metadata", error_description: "Unsupported grant_type." } };
		}
		if (responseTypes.some((r) => r !== "code")) {
			return { status: 400, payload: { error: "invalid_client_metadata", error_description: "Unsupported response_type." } };
		}

		const now = Date.now();
		const expiresAt = now + CLIENT_REGISTRATION_TTL_MS;
		const clientId = randomBase64Url(16);
		const clientSecret = authMethod === "none" ? null : randomBase64Url(32);

		const record: OAuthClientRecord = {
			clientId,
			clientName,
			redirectUris: rawRedirects,
			tokenEndpointAuthMethod: authMethod,
			clientSecretHash: clientSecret ? sha256Hex(clientSecret) : null,
			grantTypes,
			responseTypes,
			createdAt: now,
			expiresAt,
		};
		this.db.createClient(record);

		const response: Record<string, unknown> = {
			client_id: clientId,
			client_name: clientName,
			redirect_uris: rawRedirects,
			token_endpoint_auth_method: authMethod,
			grant_types: grantTypes,
			response_types: responseTypes,
			client_id_issued_at: Math.floor(now / 1000),
		};
		if (clientSecret) {
			response.client_secret = clientSecret;
			response.client_secret_expires_at = Math.floor(expiresAt / 1000);
		}
		return { status: 201, payload: response };
	}

	async lookupClient(clientId: string): Promise<ResolvedClient | null> {
		if (isCimdClientId(clientId)) {
			return this.resolveCimdClient(clientId);
		}
		const stored = this.db.getClient(clientId);
		if (!stored) return null;
		return {
			clientId: stored.clientId,
			clientName: stored.clientName,
			redirectUris: stored.redirectUris,
			authMethods: [stored.tokenEndpointAuthMethod],
			clientSecretHash: stored.clientSecretHash,
			grantTypes: stored.grantTypes,
			responseTypes: stored.responseTypes,
			isCimd: false,
		};
	}

	async parseAuthRequest(url: URL): Promise<ParsedAuthRequest> {
		const q = url.searchParams;
		const clientId = q.get("client_id") ?? "";
		const redirectUri = q.get("redirect_uri") ?? "";
		const state = q.get("state");

		if (!clientId) throw new AuthorizationError("invalid_request", "Missing client_id.");
		const client = await this.lookupClient(clientId);
		if (!client) throw new AuthorizationError("invalid_client", "Unknown or expired client.");

		if (!redirectUri) throw new AuthorizationError("invalid_request", "Missing redirect_uri.");
		if (!matchesRegisteredRedirect(redirectUri, client.redirectUris) || !isCompliantRedirectUri(redirectUri)) {
			throw new AuthorizationError("invalid_redirect_uri", "The redirect_uri is not registered for this client.");
		}

		const errRedirect = (code: string, desc: string) =>
			buildRedirect(redirectUri, { error: code, error_description: desc, ...(state && { state }), iss: this.baseUrl });

		if (q.get("response_type") !== "code") {
			throw new AuthorizationError("unsupported_response_type", "Only response_type=code is supported.", errRedirect("unsupported_response_type", "Only response_type=code is supported."));
		}

		const resourceValues = q.getAll("resource");
		if (resourceValues.length > 1) {
			throw new AuthorizationError("invalid_target", "Only one resource may be requested.", errRedirect("invalid_target", "Only one resource may be requested."));
		}
		const resource = this.resolveResource(resourceValues[0]);
		if (!resource) {
			throw new AuthorizationError("invalid_target", "Unknown resource.", errRedirect("invalid_target", "Unknown resource."));
		}

		const codeChallenge = q.get("code_challenge") ?? "";
		const challengeMethod = q.get("code_challenge_method") ?? "";
		if (!codeChallenge || challengeMethod !== "S256" || !/^[A-Za-z0-9_-]{43,128}$/.test(codeChallenge)) {
			throw new AuthorizationError("invalid_request", "PKCE with S256 is required.", errRedirect("invalid_request", "PKCE with S256 is required."));
		}

		const rawScope = (q.get("scope") ?? "read").trim();
		const scopes = rawScope ? rawScope.split(/\s+/).filter(Boolean) : ["read"];
		for (const s of scopes) {
			if (!SCOPES_SUPPORTED.includes(s as (typeof SCOPES_SUPPORTED)[number])) {
				throw new AuthorizationError("invalid_scope", `Unsupported scope: ${s}`, errRedirect("invalid_scope", `Unsupported scope: ${s}`));
			}
		}

		return { client, redirectUri, state, scope: scopes, codeChallenge, resource };
	}

	describeConsent(req: ParsedAuthRequest): ConsentDescription {
		const redirect = new URL(req.redirectUri);
		return {
			clientName: req.client.clientName,
			clientDomain: req.client.clientDomain,
			redirectHost: redirect.host,
			redirectIsLoopback: isLoopbackHost(redirect.hostname),
			scope: req.scope,
		};
	}

	beginConsent(c: Context, req: ParsedAuthRequest): string {
		const handle = randomBase64Url(24);
		const cookieToken = randomBase64Url(32);
		this.db.createConsent({
			handle,
			clientId: req.client.clientId,
			redirectUri: req.redirectUri,
			state: req.state,
			scope: req.scope,
			codeChallenge: req.codeChallenge,
			resource: req.resource,
			cookieTokenHash: sha256Hex(cookieToken),
			expiresAt: Date.now() + CONSENT_TTL_MS,
		});
		setCookie(c, this.cookieName, cookieToken, {
			path: "/authorize",
			httpOnly: true,
			sameSite: "Lax",
			secure: this.isHttps,
			maxAge: CONSENT_TTL_MS / 1000,
		});
		c.header("X-Frame-Options", "DENY");
		c.header("Content-Security-Policy", "frame-ancestors 'none'");
		c.header("Cache-Control", "no-store");
		return handle;
	}

	consumeConsentOrThrow(c: Context, handle: string) {
		const cookieToken = getCookie(c, this.cookieName);
		if (!handle || !cookieToken) {
			throw new AuthorizationError("invalid_request", "This sign-in page has expired. Start connecting again.");
		}
		const consent = this.db.consumeConsent(handle, sha256Hex(cookieToken));
		if (!consent) {
			throw new AuthorizationError("invalid_request", "This sign-in page has expired or was already used. Start connecting again.");
		}
		return consent;
	}

	/** Validates the consent handle + cookie without consuming it (used before pairing code validation so retries work). */
	verifyConsentBrowser(c: Context, handle: string): boolean {
		const cookieToken = getCookie(c, this.cookieName);
		if (!handle || !cookieToken) return false;
		const row = this.db.sqlite
			.prepare("SELECT cookie_token_hash, expires_at FROM oauth_consents WHERE handle = ?")
			.get(handle) as { cookie_token_hash: string; expires_at: number } | undefined;
		return row !== undefined && row.expires_at > Date.now() && safeEqualHex(row.cookie_token_hash, sha256Hex(cookieToken));
	}

	denyConsent(c: Context, handle: string): string {
		const consent = this.consumeConsentOrThrow(c, handle);
		return buildRedirect(consent.redirectUri, {
			error: "access_denied",
			...(consent.state && { state: consent.state }),
			iss: this.baseUrl,
		});
	}

	completeAuthorization(
		c: Context,
		handle: string,
		deviceId: string,
		clientName: string,
		revokeExisting: boolean,
	): string {
		const consent = this.consumeConsentOrThrow(c, handle);
		const code = randomBase64Url(32);
		this.db.createAuthCode({
			codeHash: sha256Hex(code),
			clientId: consent.clientId,
			deviceId,
			redirectUri: consent.redirectUri,
			scope: consent.scope,
			codeChallenge: consent.codeChallenge,
			resource: consent.resource,
			clientName,
			revokeExisting,
			expiresAt: Date.now() + AUTH_CODE_TTL_MS,
		});
		return buildRedirect(consent.redirectUri, {
			code,
			...(consent.state && { state: consent.state }),
			iss: this.baseUrl,
		});
	}

	async handleToken(c: Context): Promise<Response> {
		let form: URLSearchParams;
		try {
			const text = await c.req.text();
			form = new URLSearchParams(text);
		} catch {
			return oauthError("invalid_request", "Invalid form body.");
		}

		const grantType = form.get("grant_type") ?? "";
		if (grantType !== "authorization_code" && grantType !== "refresh_token") {
			return oauthError("unsupported_grant_type", "Unsupported grant_type.");
		}

		const authResult = await this.authenticateTokenClient(c, form);
		if ("error" in authResult) {
			return oauthError(authResult.error, authResult.description, authResult.status);
		}
		const client = authResult.client;

		if (grantType === "authorization_code") {
			return this.exchangeAuthCode(form, client);
		}
		return this.exchangeRefreshToken(form, client);
	}

	private exchangeAuthCode(form: URLSearchParams, client: ResolvedClient): Response {
		const rawCode = form.get("code") ?? "";
		const redirectUri = form.get("redirect_uri") ?? "";
		const codeVerifier = form.get("code_verifier") ?? "";
		const explicitResource = form.getAll("resource");

		if (!rawCode || !redirectUri) {
			return oauthError("invalid_request", "Missing code or redirect_uri.");
		}
		if (explicitResource.length > 1) {
			return oauthError("invalid_target", "Only one resource may be specified.");
		}
		if (explicitResource.length === 1 && !this.resolveResource(explicitResource[0])) {
			return oauthError("invalid_target", "Unknown resource.");
		}

		const authCode = this.db.consumeAuthCode(sha256Hex(rawCode));
		if (!authCode) {
			return oauthError("invalid_grant", "Authorization code is invalid or expired.");
		}
		if (authCode.clientId !== client.clientId || authCode.redirectUri !== redirectUri) {
			return oauthError("invalid_grant", "Authorization code does not match client or redirect_uri.");
		}
		if (explicitResource.length === 1 && this.resolveResource(explicitResource[0]) !== authCode.resource) {
			return oauthError("invalid_target", "Resource does not match authorization grant.");
		}
		if (!codeVerifier || !verifyPkceS256(codeVerifier, authCode.codeChallenge)) {
			return oauthError("invalid_grant", "Invalid PKCE code_verifier.");
		}

		const now = Date.now();
		const grantId = randomBase64Url(16);
		const accessToken = randomBase64Url(32);
		const refreshToken = randomBase64Url(32);
		const grant: GrantRecord = {
			grantId,
			deviceId: authCode.deviceId,
			clientId: authCode.clientId,
			clientName: authCode.clientName,
			redirectUri: authCode.redirectUri,
			scope: authCode.scope,
			resource: authCode.resource,
			createdAt: now,
			expiresAt: now + REFRESH_TOKEN_IDLE_TTL_MS,
		};

		this.db.createGrantWithTokens(
			grant,
			{ tokenHash: sha256Hex(accessToken), expiresAt: now + ACCESS_TOKEN_TTL_MS },
			{ tokenHash: sha256Hex(refreshToken), expiresAt: now + REFRESH_TOKEN_IDLE_TTL_MS },
			authCode.revokeExisting ? "same_client_all" : "none",
		);

		return cJson({
			access_token: accessToken,
			token_type: "Bearer",
			expires_in: ACCESS_TOKEN_TTL_MS / 1000,
			refresh_token: refreshToken,
			scope: authCode.scope.join(" "),
			resource: authCode.resource,
		});
	}

	private exchangeRefreshToken(form: URLSearchParams, client: ResolvedClient): Response {
		const rawRefresh = form.get("refresh_token") ?? "";
		const explicitResource = form.getAll("resource");
		if (!rawRefresh) {
			return oauthError("invalid_request", "Missing refresh_token.");
		}
		if (explicitResource.length > 1) {
			return oauthError("invalid_target", "Only one resource may be specified.");
		}
		if (explicitResource.length === 1 && !this.resolveResource(explicitResource[0])) {
			return oauthError("invalid_target", "Unknown resource.");
		}

		const presentedHash = sha256Hex(rawRefresh);
		const matched = this.db.findToken(presentedHash, "refresh");
		if (!matched || matched.grant.clientId !== client.clientId) {
			return oauthError("invalid_grant", "Refresh token is invalid or expired.");
		}
		if (explicitResource.length === 1 && this.resolveResource(explicitResource[0]) !== matched.grant.resource) {
			return oauthError("invalid_target", "Resource does not match grant.");
		}

		const now = Date.now();
		const maxGrantExpiry = matched.grant.createdAt + REFRESH_TOKEN_TTL_MS;
		const newGrantExpiry = Math.min(maxGrantExpiry, now + REFRESH_TOKEN_IDLE_TTL_MS);
		if (newGrantExpiry <= now) {
			return oauthError("invalid_grant", "Refresh grant lifetime expired.");
		}

		const accessToken = randomBase64Url(32);
		const newRefreshToken = randomBase64Url(32);
		this.db.rotateRefreshToken(
			matched,
			presentedHash,
			{ tokenHash: sha256Hex(accessToken), expiresAt: now + ACCESS_TOKEN_TTL_MS },
			{ tokenHash: sha256Hex(newRefreshToken), expiresAt: newGrantExpiry },
			newGrantExpiry,
		);

		// Renew active DCR client registrations once past half their TTL.
		if (!client.isCimd) {
			const stored = this.db.getClient(client.clientId, now);
			if (stored && stored.expiresAt - now < CLIENT_REGISTRATION_TTL_MS / 2) {
				this.db.extendClientExpiry(client.clientId, now + CLIENT_REGISTRATION_TTL_MS);
			}
		}

		return cJson({
			access_token: accessToken,
			token_type: "Bearer",
			expires_in: ACCESS_TOKEN_TTL_MS / 1000,
			refresh_token: newRefreshToken,
			scope: matched.grant.scope.join(" "),
			resource: matched.grant.resource,
		});
	}

	private async authenticateTokenClient(
		c: Context,
		form: URLSearchParams,
	): Promise<{ client: ResolvedClient } | { error: string; description: string; status: number }> {
		const authHeader = c.req.header("authorization") ?? "";
		let basicId: string | null = null;
		let basicSecret: string | null = null;
		if (authHeader.startsWith("Basic ")) {
			try {
				const decoded = Buffer.from(authHeader.slice(6), "base64").toString("utf8");
				const idx = decoded.indexOf(":");
				if (idx !== -1) {
					basicId = decodeURIComponent(decoded.slice(0, idx));
					basicSecret = decodeURIComponent(decoded.slice(idx + 1));
				}
			} catch {
				return { error: "invalid_client", description: "Malformed Basic authorization header.", status: 401 };
			}
		}

		const assertionType = form.get("client_assertion_type");
		const assertionJwt = form.get("client_assertion");
		let assertionIss: string | null = null;
		if (assertionType === "urn:ietf:params:oauth:client-assertion-type:jwt-bearer" && assertionJwt) {
			assertionIss = decodeJwtIssuer(assertionJwt);
		}

		const clientId = basicId ?? form.get("client_id") ?? assertionIss ?? "";
		if (!clientId) {
			return { error: "invalid_client", description: "Missing client_id.", status: 401 };
		}
		if (basicId && form.get("client_id") && form.get("client_id") !== basicId) {
			return { error: "invalid_client", description: "Mismatched client_id.", status: 401 };
		}

		let client: ResolvedClient | null;
		try {
			client = await this.lookupClient(clientId);
		} catch {
			return { error: "invalid_client", description: "Client metadata verification failed.", status: 401 };
		}
		if (!client) {
			return { error: "invalid_client", description: "Unknown client.", status: 401 };
		}

		if (assertionJwt || assertionType) {
			if (assertionType !== "urn:ietf:params:oauth:client-assertion-type:jwt-bearer" || !assertionJwt) {
				return { error: "invalid_client", description: "Invalid client assertion.", status: 401 };
			}
			if (!client.authMethods.includes("private_key_jwt")) {
				return { error: "invalid_client", description: "Client is not configured for private_key_jwt.", status: 401 };
			}
			const ok = await this.verifyClientAssertion(client, assertionJwt);
			if (!ok) {
				return { error: "invalid_client", description: "Invalid client assertion signature or claims.", status: 401 };
			}
			return { client };
		}

		if (client.authMethods.includes("none")) {
			return { client };
		}

		const providedSecret = basicSecret ?? form.get("client_secret");
		if (!providedSecret || !client.clientSecretHash || !safeEqualHex(sha256Hex(providedSecret), client.clientSecretHash)) {
			return { error: "invalid_client", description: "Invalid client credentials.", status: 401 };
		}
		if (client.authMethods.includes("client_secret_basic") && basicSecret === null) {
			return { error: "invalid_client", description: "Expected Basic client authentication.", status: 401 };
		}
		if (client.authMethods.includes("client_secret_post") && basicSecret !== null) {
			return { error: "invalid_client", description: "Expected POST body client authentication.", status: 401 };
		}
		return { client };
	}

	private async verifyClientAssertion(client: ResolvedClient, jwt: string): Promise<boolean> {
		try {
			let jwks = client.jwks;
			if (!jwks && client.jwksUri) {
				const res = await this.fetcher(client.jwksUri, { maxBytes: JWKS_MAX_BYTES, timeoutMs: FETCH_TIMEOUT_MS });
				if (res.status < 200 || res.status >= 300) return false;
				jwks = JSON.parse(res.body) as JSONWebKeySet;
			}
			if (!jwks || !Array.isArray(jwks.keys)) return false;

			const keySet = createLocalJWKSet(jwks);
			const allowedAlgs = client.signingAlgs?.length ? client.signingAlgs : ["RS256", "ES256"];
			const { payload } = await jwtVerify(jwt, keySet, {
				issuer: client.clientId,
				subject: client.clientId,
				audience: [this.baseUrl, `${this.baseUrl}/oauth/token`],
				algorithms: allowedAlgs.filter((a) => a === "RS256" || a === "ES256"),
				clockTolerance: 60,
			});

			if (typeof payload.jti !== "string" || !payload.jti) return false;
			if (typeof payload.exp !== "number" || payload.exp - Math.floor(Date.now() / 1000) > 3660) return false;
			return this.db.recordAssertionJti(sha256Hex(`${client.clientId}:${payload.jti}`), payload.exp * 1000);
		} catch {
			return false;
		}
	}

	authenticateBearer(c: Context): { deviceId: string; grant: GrantRecord } | null {
		const auth = c.req.header("authorization") ?? "";
		if (!auth.startsWith("Bearer ")) return null;
		const token = auth.slice(7).trim();
		if (!token) return null;
		const lookup = this.db.findToken(sha256Hex(token), "access");
		if (!lookup || lookup.grant.resource !== this.resourceUrl) return null;
		return { deviceId: lookup.grant.deviceId, grant: lookup.grant };
	}

	unauthorizedResponse(description = "Authentication required."): Response {
		const metadata = `${this.baseUrl}/.well-known/oauth-protected-resource/mcp`;
		return new Response(JSON.stringify({ error: "invalid_token", error_description: description }), {
			status: 401,
			headers: {
				"Content-Type": "application/json",
				"Cache-Control": "no-store",
				"WWW-Authenticate": `Bearer realm="OAuth", resource_metadata="${metadata}", error="invalid_token", scope="read"`,
			},
		});
	}

	private resolveResource(input?: string): string | null {
		if (!input) return this.resourceUrl;
		try {
			const u = new URL(input);
			const target = new URL(this.resourceUrl);
			if (u.protocol.toLowerCase() === target.protocol && u.host.toLowerCase() === target.host && u.pathname === target.pathname) {
				return this.resourceUrl;
			}
			return null;
		} catch {
			return null;
		}
	}

	private async resolveCimdClient(clientId: string): Promise<ResolvedClient> {
		const cached = this.db.getCimdCache(clientId);
		if (cached) {
			try {
				return parseCimdDocument(clientId, JSON.parse(cached));
			} catch {
				this.db.deleteCimdCache(clientId);
			}
		}

		let res;
		try {
			res = await this.fetcher(clientId, { maxBytes: CIMD_MAX_BYTES, timeoutMs: FETCH_TIMEOUT_MS });
		} catch (err) {
			if (err instanceof SsrfFetchError) throw new CimdFetchError(err.reason, err.message);
			throw new CimdFetchError("fetch_failed", "Could not fetch client metadata document.");
		}
		if (res.status < 200 || res.status >= 300) {
			throw new CimdFetchError("http_error", `Metadata endpoint returned ${res.status}.`);
		}

		let raw: unknown;
		try {
			raw = JSON.parse(res.body);
		} catch {
			throw new CimdFetchError("invalid_json", "Client metadata is not valid JSON.");
		}

		const client = parseCimdDocument(clientId, raw);
		const cacheMs = parseCacheControlMs(res.headers["cache-control"]);
		if (cacheMs > 0) {
			this.db.setCimdCache(clientId, JSON.stringify(raw), Date.now() + cacheMs);
		}
		return client;
	}
}

function parseCimdDocument(clientId: string, raw: unknown): ResolvedClient {
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
		throw new CimdFetchError("invalid_document", "Client metadata must be a JSON object.");
	}
	const doc = raw as CimdDocument;
	if (doc.client_id !== clientId) {
		throw new CimdFetchError("client_id_mismatch", "Metadata client_id does not match URL.");
	}
	if (typeof doc.client_name !== "string" || !doc.client_name.trim()) {
		throw new CimdFetchError("missing_client_name", "Metadata missing client_name.");
	}
	if (!Array.isArray(doc.redirect_uris) || !doc.redirect_uris.every((u) => typeof u === "string")) {
		throw new CimdFetchError("missing_redirect_uris", "Metadata missing redirect_uris.");
	}
	if (doc.redirect_uris.some(hasDangerousScheme) || !doc.redirect_uris.some(isCompliantRedirectUri)) {
		throw new CimdFetchError("invalid_redirect_uris", "Metadata contains disallowed or non-compliant redirect_uris.");
	}

	const methodsRaw = Array.isArray(doc.token_endpoint_auth_methods_supported)
		? doc.token_endpoint_auth_methods_supported
		: typeof doc.token_endpoint_auth_method === "string"
			? [doc.token_endpoint_auth_method]
			: ["none"];
	const authMethods = methodsRaw.filter((m) => m === "none" || m === "private_key_jwt");
	if (authMethods.length === 0) {
		throw new CimdFetchError("unsupported_auth", "Metadata auth method is not supported.");
	}

	const signingAlgs = Array.isArray(doc.token_endpoint_auth_signing_alg_values_supported)
		? doc.token_endpoint_auth_signing_alg_values_supported
		: doc.token_endpoint_auth_signing_alg
			? [doc.token_endpoint_auth_signing_alg]
			: undefined;

	return {
		clientId,
		clientName: doc.client_name.trim(),
		clientDomain: new URL(clientId).hostname,
		redirectUris: doc.redirect_uris,
		authMethods,
		clientSecretHash: null,
		grantTypes: ["authorization_code", "refresh_token"],
		responseTypes: ["code"],
		isCimd: true,
		jwks: doc.jwks,
		jwksUri: doc.jwks_uri,
		signingAlgs,
	};
}

function isCimdClientId(clientId: string): boolean {
	try {
		const u = new URL(clientId);
		if (u.protocol !== "https:" || u.username || u.password || u.hash) return false;
		if (u.pathname === "/" || u.pathname.split("/").some((s) => s === "." || s === "..")) return false;
		return true;
	} catch {
		return false;
	}
}

function hasDangerousScheme(uri: string): boolean {
	try {
		const u = new URL(uri);
		return DANGEROUS_SCHEMES.has(u.protocol.toLowerCase()) || Boolean(u.username || u.password || u.hash);
	} catch {
		return true;
	}
}

function isCompliantRedirectUri(uri: string): boolean {
	try {
		const u = new URL(uri);
		if (u.username || u.password || u.hash) return false;
		if (u.protocol === "https:") return true;
		if (u.protocol === "http:" && isLoopbackHost(u.hostname)) return true;
		return false;
	} catch {
		return false;
	}
}

function matchesRegisteredRedirect(requested: string, registeredList: string[]): boolean {
	for (const reg of registeredList) {
		if (reg === requested) return true;
		try {
			const r1 = new URL(reg);
			const r2 = new URL(requested);
			if (
				r1.protocol === "http:" &&
				r2.protocol === "http:" &&
				isLoopbackHost(r1.hostname) &&
				r1.hostname === r2.hostname &&
				r1.pathname === r2.pathname &&
				r1.search === r2.search
			) {
				return true;
			}
		} catch {
			// continue
		}
	}
	return false;
}

function isLoopbackHost(hostname: string): boolean {
	const h = hostname.replace(/^\[(.*)\]$/, "$1").toLowerCase();
	if (h === "localhost" || h === "::1") return true;
	if (isIP(h) === 4 && h.startsWith("127.")) return true;
	return false;
}

function negotiateAuthMethod(single: unknown, supported: unknown): string | null {
	const allowed = new Set(["none", "client_secret_basic", "client_secret_post"]);
	if (typeof single === "string") return allowed.has(single) ? single : null;
	if (Array.isArray(supported)) {
		const match = supported.find((m) => typeof m === "string" && allowed.has(m));
		return typeof match === "string" ? match : null;
	}
	return "client_secret_basic";
}

function parseCacheControlMs(header?: string): number {
	if (!header) return CIMD_DEFAULT_CACHE_MS;
	if (/no-store|no-cache/i.test(header)) return 0;
	const m = header.match(/max-age=(\d+)/i);
	if (!m) return CIMD_DEFAULT_CACHE_MS;
	return Math.min(Number(m[1]) * 1000, CIMD_MAX_CACHE_MS);
}

function verifyPkceS256(verifier: string, challenge: string): boolean {
	if (verifier.length < 43 || verifier.length > 128) return false;
	const computed = createHash("sha256").update(verifier, "utf8").digest("base64url");
	return safeEqualHex(computed, challenge);
}

function decodeJwtIssuer(jwt: string): string | null {
	try {
		const parts = jwt.split(".");
		if (parts.length !== 3) return null;
		const payload = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf8")) as { iss?: unknown };
		return typeof payload.iss === "string" ? payload.iss : null;
	} catch {
		return null;
	}
}

function buildRedirect(base: string, params: Record<string, string>): string {
	const u = new URL(base);
	for (const [k, v] of Object.entries(params)) u.searchParams.set(k, v);
	return u.toString();
}

function oauthError(error: string, description: string, status = 400): Response {
	return new Response(JSON.stringify({ error, error_description: description }), {
		status,
		headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
	});
}

function cJson(body: unknown, status = 200): Response {
	return new Response(JSON.stringify(body), {
		status,
		headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
	});
}

export function sha256Hex(s: string): string {
	return createHash("sha256").update(s, "utf8").digest("hex");
}

export function randomHex(bytes: number): string {
	return randomBytes(bytes).toString("hex");
}

export function randomBase64Url(bytes: number): string {
	return randomBytes(bytes).toString("base64url");
}
