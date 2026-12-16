import { lookup } from "node:dns/promises";
import https from "node:https";
import { isIP } from "node:net";
import { BRAND } from "./brand.js";

export class SsrfFetchError extends Error {
	constructor(
		public readonly reason: string,
		message: string,
	) {
		super(message);
	}
}

export type SafeFetchResponse = {
	status: number;
	headers: Record<string, string>;
	body: string;
};

export type SafeFetcher = (
	url: string,
	opts: { maxBytes: number; timeoutMs: number },
) => Promise<SafeFetchResponse>;

/**
 * Validates that a URL is HTTPS without credentials or fragments, resolves DNS,
 * blocks private/loopback/link-local/metadata IP ranges, and connects directly to
 * the validated IP to prevent SSRF and DNS rebinding.
 */
export async function ssrfSafeFetch(
	rawUrl: string,
	opts: { maxBytes: number; timeoutMs: number },
): Promise<SafeFetchResponse> {
	let parsed: URL;
	try {
		parsed = new URL(rawUrl);
	} catch {
		throw new SsrfFetchError("invalid_url", "Invalid metadata URL.");
	}
	if (parsed.protocol !== "https:" || parsed.username || parsed.password || parsed.hash) {
		throw new SsrfFetchError("invalid_url", "Metadata URL must be a plain https:// URL.");
	}

	const hostname = parsed.hostname.replace(/^\[(.*)\]$/, "$1");
	const addresses = isIP(hostname)
		? [{ address: hostname, family: isIP(hostname) }]
		: await lookup(hostname, { all: true }).catch(() => {
				throw new SsrfFetchError("dns_failed", "Could not resolve client domain.");
			});

	if (addresses.length === 0) {
		throw new SsrfFetchError("dns_failed", "Client domain resolved to no addresses.");
	}
	for (const entry of addresses) {
		if (isDisallowedIp(entry.address)) {
			throw new SsrfFetchError("private_ip", "Client metadata URL points to a disallowed network address.");
		}
	}

	const pinned = addresses[0];
	return new Promise<SafeFetchResponse>((resolve, reject) => {
		const req = https.request(
			parsed,
			{
				method: "GET",
				headers: { Accept: "application/json", "User-Agent": BRAND.userAgent },
				servername: isIP(hostname) ? undefined : hostname,
				lookup: (_host, _options, cb) => cb(null, pinned.address, pinned.family),
			},
			(res) => {
				const status = res.statusCode ?? 0;
				if (status >= 300 && status < 400) {
					res.resume();
					reject(new SsrfFetchError("redirect_disallowed", "Metadata fetches must not redirect."));
					return;
				}
				const chunks: Buffer[] = [];
				let total = 0;
				res.on("data", (chunk: Buffer) => {
					total += chunk.length;
					if (total > opts.maxBytes) {
						req.destroy();
						reject(new SsrfFetchError("too_large", "Metadata document exceeded maximum size."));
						return;
					}
					chunks.push(chunk);
				});
				res.on("end", () => {
					const headers: Record<string, string> = {};
					for (const [k, v] of Object.entries(res.headers)) {
						if (typeof v === "string") headers[k.toLowerCase()] = v;
						else if (Array.isArray(v)) headers[k.toLowerCase()] = v.join(", ");
					}
					resolve({ status, headers, body: Buffer.concat(chunks).toString("utf8") });
				});
				res.on("error", (err) => reject(new SsrfFetchError("network_error", err.message)));
			},
		);

		req.setTimeout(opts.timeoutMs, () => {
			req.destroy();
			reject(new SsrfFetchError("timeout", "Metadata fetch timed out."));
		});
		req.on("error", (err) => reject(new SsrfFetchError("network_error", err.message)));
		req.end();
	});
}

export function isDisallowedIp(ip: string): boolean {
	const clean = ip.split("%")[0].toLowerCase();
	if (clean.startsWith("::ffff:")) {
		return isDisallowedIp(clean.slice(7));
	}
	const family = isIP(clean);
	if (family === 4) {
		const parts = clean.split(".").map(Number);
		const [a, b, c] = parts;
		if (a === 0) return true; // 0.0.0.0/8
		if (a === 10) return true; // 10.0.0.0/8
		if (a === 127) return true; // 127.0.0.0/8
		if (a === 169 && b === 254) return true; // 169.254.0.0/16 (link-local + cloud metadata)
		if (a === 172 && b >= 16 && b <= 31) return true; // 172.16.0.0/12
		if (a === 192 && b === 168) return true; // 192.168.0.0/16
		if (a === 100 && b >= 64 && b <= 127) return true; // 100.64.0.0/10 (CGNAT)
		if (a === 192 && b === 0 && (c === 0 || c === 2)) return true; // IETF / TEST-NET-1
		if (a === 198 && (b === 18 || b === 19)) return true; // benchmarking
		if (a === 198 && b === 51 && c === 100) return true; // TEST-NET-2
		if (a === 203 && b === 0 && c === 113) return true; // TEST-NET-3
		if (a >= 224) return true; // multicast + reserved
		return false;
	}
	if (family === 6) {
		if (clean === "::" || clean === "::1") return true;
		if (clean.startsWith("fc") || clean.startsWith("fd")) return true; // fc00::/7 ULA
		if (/^fe[89ab]/.test(clean)) return true; // fe80::/10 link-local
		if (clean.startsWith("ff")) return true; // multicast
		if (clean.startsWith("2001:db8:")) return true; // documentation
		return false;
	}
	return true;
}
