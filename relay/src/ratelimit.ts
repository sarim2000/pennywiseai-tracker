import type { Context } from "hono";
import { getConnInfo } from "@hono/node-server/conninfo";

type Bucket = { count: number; resetAt: number };

/**
 * Fixed-window in-memory rate limiter replacing Cloudflare's `ratelimits` bindings.
 */
export class RateLimiter {
	private buckets = new Map<string, Bucket>();

	limit(key: string, max: number, windowMs: number, now = Date.now()): boolean {
		const bucket = this.buckets.get(key);
		if (!bucket || now >= bucket.resetAt) {
			this.buckets.set(key, { count: 1, resetAt: now + windowMs });
			return true;
		}
		if (bucket.count >= max) return false;
		bucket.count += 1;
		return true;
	}

	prune(now = Date.now()): void {
		for (const [key, bucket] of this.buckets) {
			if (now >= bucket.resetAt) this.buckets.delete(key);
		}
	}
}

/**
 * Resolves the caller's IP address. When `trustProxy` is true (e.g. behind a single Caddy/Nginx proxy),
 * uses the rightmost entry in `X-Forwarded-For` appended by the proxy (or `X-Real-IP`), falling back
 * to the TCP socket address. When `trustProxy` is false, ignores forwarded headers completely.
 */
export function resolveClientIp(c: Context, trustProxy: boolean): string {
	if (trustProxy) {
		const xff = c.req.header("x-forwarded-for");
		if (xff) {
			const parts = xff.split(",").map((s) => s.trim()).filter(Boolean);
			if (parts.length > 0) return parts[parts.length - 1];
		}
		const realIp = c.req.header("x-real-ip")?.trim();
		if (realIp) return realIp;
	}
	try {
		return getConnInfo(c).remote.address ?? "unknown";
	} catch {
		return "unknown";
	}
}
