import path from "node:path";
import { serve } from "@hono/node-server";
import { BRAND } from "./brand.js";
import { RelayDb } from "./db.js";
import { PhoneHub } from "./hub.js";
import { createRelayApp } from "./index.js";

const port = Number(process.env.PORT ?? 8787);
const baseUrl = (process.env.BASE_URL ?? `http://localhost:${port}`).replace(/\/+$/, "");
const dbPath = process.env.DB_PATH ?? path.resolve(import.meta.dirname, "../data/relay.db");
const publicDir = path.resolve(import.meta.dirname, "../public");
const trustProxy = /^(1|true|yes)$/i.test(process.env.TRUST_PROXY ?? "");
const reviewedWrites = !/^(0|false|no)$/i.test(
	process.env.AUTOCENT_REVIEWED_WRITES ?? process.env.PENNYWISE_REVIEWED_WRITES ?? "",
);

const db = new RelayDb(dbPath);
const hub = new PhoneHub();
const { app, handleUpgrade, close } = createRelayApp({
	baseUrl,
	db,
	hub,
	publicDir,
	trustProxy,
	reviewedWrites,
});

const server = serve({
	fetch: app.fetch,
	port,
	hostname: process.env.HOST ?? "0.0.0.0",
});

server.on("upgrade", handleUpgrade);

console.log(`${BRAND.relayTitle} listening on :${port} (BASE_URL=${baseUrl}, DB_PATH=${dbPath})`);

const shutdown = () => {
	close();
	server.close(() => {
		db.close();
		process.exit(0);
	});
	setTimeout(() => process.exit(0), 3000).unref();
};

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
