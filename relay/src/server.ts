import path from "node:path";
import { serve } from "@hono/node-server";
import { BRAND } from "./brand.js";
import { RelayDb, SqliteRelayStore, type RelayStore } from "./db.js";
import { PostgresRelayStore } from "./db-pg.js";
import { PhoneHub } from "./hub.js";
import { createRelayApp } from "./index.js";

const port = Number(process.env.PORT ?? 8787);
const baseUrl = (process.env.BASE_URL ?? `http://localhost:${port}`).replace(/\/+$/, "");
const databaseUrl = process.env.DATABASE_URL?.trim() || "";
const dbPath = process.env.DB_PATH ?? path.resolve(import.meta.dirname, "../data/relay.db");
const publicDir = path.resolve(import.meta.dirname, "../public");
const trustProxy = /^(1|true|yes)$/i.test(process.env.TRUST_PROXY ?? "");
const reviewedWrites = !/^(0|false|no)$/i.test(
	process.env.AUTOCENT_REVIEWED_WRITES ?? process.env.PENNYWISE_REVIEWED_WRITES ?? "",
);

let db: RelayStore;
let dbDescription: string;
if (databaseUrl) {
	if (!/^postgres(ql)?:\/\//i.test(databaseUrl)) {
		throw new Error("DATABASE_URL must start with postgres:// or postgresql://");
	}
	db = await PostgresRelayStore.connect(databaseUrl);
	dbDescription = "postgres";
} else {
	db = new SqliteRelayStore(new RelayDb(dbPath));
	dbDescription = `sqlite:${dbPath}`;
}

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

console.log(`${BRAND.relayTitle} listening on :${port} (BASE_URL=${baseUrl}, DB=${dbDescription})`);

const shutdown = () => {
	close();
	server.close(() => {
		void Promise.resolve(db.close()).finally(() => process.exit(0));
	});
	setTimeout(() => process.exit(0), 3000).unref();
};

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
