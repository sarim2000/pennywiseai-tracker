"""FastAPI application for PennyWise Self-Hosted Email Bridge."""

from __future__ import annotations

import asyncio
import contextlib
import logging
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, Query
from pydantic import BaseModel

from app.auth import make_auth_dependency
from app.config import Settings, get_settings
from app.db import BridgeDatabase
from app.imap_watcher import ImapWatcher
from app.ntfy_notifier import NtfyNotifier


class AckRequest(BaseModel):
    upToCursor: str


def create_app(settings: Settings | None = None, db: BridgeDatabase | None = None) -> FastAPI:
    cfg = settings or get_settings()
    logging.basicConfig(
        level=getattr(logging, cfg.log_level.upper(), logging.INFO),
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
    )

    owned_db = db is None
    bridge_db = db or BridgeDatabase(cfg.db_path)
    notifier = NtfyNotifier(cfg)
    watcher = ImapWatcher(cfg, bridge_db, notifier)
    verify_auth = make_auth_dependency(cfg.bridge_auth_token)

    async def _prune_loop() -> None:
        while True:
            try:
                pruned = bridge_db.prune_expired(cfg.message_retention_days)
                if pruned > 0:
                    logging.getLogger(__name__).info("Pruned %d expired cached email(s)", pruned)
            except Exception as exc:
                logging.getLogger(__name__).warning("Retention prune failed: %s", exc)
            await asyncio.sleep(3600)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        watcher_task = asyncio.create_task(watcher.run_forever())
        prune_task = asyncio.create_task(_prune_loop())
        try:
            yield
        finally:
            watcher.stop()
            for task in (watcher_task, prune_task):
                task.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await task
            if owned_db:
                bridge_db.close()

    app = FastAPI(
        title="PennyWise Email Bridge",
        version="1.0.0",
        lifespan=lifespan,
    )

    @app.get("/healthz")
    async def healthz() -> dict[str, str]:
        return {"status": "ok"}

    @app.get("/v1/health", dependencies=[Depends(verify_auth)])
    async def v1_health() -> dict[str, object]:
        return {
            "status": "ok",
            "imapConfigured": watcher.status.imap_configured,
            "imapConnected": watcher.status.imap_connected,
            "cachedMessages": bridge_db.count_messages(),
            "lastSyncAtMillis": watcher.status.last_sync_at_millis,
            "lastError": watcher.status.last_error,
        }

    @app.get("/v1/messages", dependencies=[Depends(verify_auth)])
    async def v1_messages(
        since: str | None = Query(default=None),
        sinceMillis: int | None = Query(default=None),
        limit: int = Query(default=200, ge=1, le=500),
    ) -> dict[str, object]:
        if sinceMillis is not None:
            cursor, rows = bridge_db.fetch_since_millis(sinceMillis, limit=limit)
        else:
            cursor, rows = bridge_db.fetch_since_cursor(since, limit=limit)

        payload_messages = [
            {
                "id": item.external_id,
                "from": item.sender,
                "subject": item.subject,
                "receivedAtMillis": item.received_at_millis,
                "textBody": item.text_body,
            }
            for item in rows
        ]
        return {
            "cursor": cursor,
            "messages": payload_messages,
        }

    @app.post("/v1/messages/ack", dependencies=[Depends(verify_auth)])
    async def v1_messages_ack(body: AckRequest) -> dict[str, object]:
        updated = bridge_db.ack_up_to(
            body.upToCursor,
            delete_immediately=cfg.delete_on_ack,
        )
        return {"ok": True, "acknowledged": updated}

    return app

