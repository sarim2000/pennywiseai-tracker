import { randomUUID } from "node:crypto";
import WebSocket from "ws";
import { NOT_CONNECTED, textResult, type ToolResult } from "./tools.js";

const CALL_TIMEOUT_MS = 15_000;

type Pending = {
	deviceId: string;
	resolve: (r: ToolResult) => void;
	timer: NodeJS.Timeout;
};

/**
 * In-memory WebSocket registry for connected phones (replaces the Cloudflare Phone Durable Object).
 * Holds at most one live outbound WebSocket per `deviceId` and routes MCP tool calls over it.
 */
export class PhoneHub {
	private sockets = new Map<string, WebSocket>();
	private pending = new Map<string, Pending>();

	attachSocket(deviceId: string, ws: WebSocket): void {
		const existing = this.sockets.get(deviceId);
		if (existing && existing !== ws) {
			try {
				existing.close(4000, "replaced by a newer connection");
			} catch {
				// ignore already-closing socket
			}
		}
		this.sockets.set(deviceId, ws);

		ws.on("message", (data, isBinary) => {
			if (isBinary) return;
			const text = typeof data === "string" ? data : data.toString("utf8");
			if (text === "ping") {
				if (ws.readyState === WebSocket.OPEN) ws.send("pong");
				return;
			}
			let msg: { type?: string; id?: string; result?: unknown };
			try {
				msg = JSON.parse(text);
			} catch {
				return;
			}
			if (msg.type !== "result" || typeof msg.id !== "string") return;
			const p = this.pending.get(msg.id);
			if (!p || p.deviceId !== deviceId) return;
			clearTimeout(p.timer);
			this.pending.delete(msg.id);
			p.resolve(
				isToolResult(msg.result)
					? msg.result
					: textResult("PennyWise sent an answer the relay couldn't read.", true),
			);
		});

		ws.on("close", () => {
			if (this.sockets.get(deviceId) === ws) {
				this.sockets.delete(deviceId);
			}
		});

		ws.on("error", () => {
			// Ensure socket errors never trigger unhandled EventEmitter exceptions.
		});
	}

	isOnline(deviceId: string): boolean {
		const ws = this.sockets.get(deviceId);
		return ws !== undefined && ws.readyState === WebSocket.OPEN;
	}

	async callTool(deviceId: string, name: string, args: unknown): Promise<ToolResult> {
		const ws = this.sockets.get(deviceId);
		if (!ws || ws.readyState !== WebSocket.OPEN) {
			return textResult(NOT_CONNECTED, true);
		}
		const id = randomUUID();
		return new Promise<ToolResult>((resolve) => {
			const timer = setTimeout(() => {
				this.pending.delete(id);
				resolve(
					textResult(
						"PennyWise didn't answer in time. Check the phone is online and the AI session is still on, then ask again.",
						true,
					),
				);
			}, CALL_TIMEOUT_MS);
			this.pending.set(id, { deviceId, resolve, timer });
			try {
				ws.send(JSON.stringify({ type: "call", id, name, arguments: args ?? {} }));
			} catch {
				clearTimeout(timer);
				this.pending.delete(id);
				resolve(textResult(NOT_CONNECTED, true));
			}
		});
	}

	disconnectDevice(deviceId: string, code = 4001, reason = "reset"): void {
		const ws = this.sockets.get(deviceId);
		if (ws) {
			this.sockets.delete(deviceId);
			try {
				ws.close(code, reason);
			} catch {
				// ignore
			}
		}
		for (const [callId, p] of this.pending) {
			if (p.deviceId !== deviceId) continue;
			clearTimeout(p.timer);
			this.pending.delete(callId);
			p.resolve(textResult(NOT_CONNECTED, true));
		}
	}

	closeAll(): void {
		for (const [callId, p] of this.pending) {
			clearTimeout(p.timer);
			this.pending.delete(callId);
			p.resolve(textResult(NOT_CONNECTED, true));
		}
		for (const ws of this.sockets.values()) {
			try {
				ws.close(1001, "server shutting down");
			} catch {
				// ignore
			}
		}
		this.sockets.clear();
	}
}

function isToolResult(r: unknown): r is ToolResult {
	return typeof r === "object" && r !== null && Array.isArray((r as ToolResult).content);
}
