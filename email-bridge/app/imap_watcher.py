"""24x7 IMAPS IDLE watcher that caches matching emails and triggers ntfy wake-ups."""

from __future__ import annotations

import asyncio
import datetime as dt
import logging
import re
import time
from dataclasses import dataclass

import aioimaplib

from app.config import Settings
from app.db import BridgeDatabase
from app.email_parser import parse_raw_email, sender_matches_filters
from app.ntfy_notifier import NtfyNotifier

logger = logging.getLogger(__name__)

_UIDVALIDITY_RE = re.compile(rb"UIDVALIDITY\s+(\d+)", re.IGNORECASE)
_UIDNEXT_RE = re.compile(rb"UIDNEXT\s+(\d+)", re.IGNORECASE)
_UID_RE = re.compile(rb"\bUID\s+(\d+)\b", re.IGNORECASE)

_FETCH_CHUNK_SIZE = 25


@dataclass
class WatcherStatus:
    imap_configured: bool = False
    imap_connected: bool = False
    last_sync_at_millis: int | None = None
    last_error: str | None = None
    uidvalidity: int | None = None
    last_uid: int | None = None


def _parse_folder_status(lines: list[bytes | bytearray | str]) -> tuple[int | None, int | None]:
    uidvalidity: int | None = None
    uidnext: int | None = None
    for line in lines:
        raw = line if isinstance(line, (bytes, bytearray)) else str(line).encode("utf-8", errors="ignore")
        if uidvalidity is None:
            m = _UIDVALIDITY_RE.search(raw)
            if m:
                uidvalidity = int(m.group(1))
        if uidnext is None:
            m = _UIDNEXT_RE.search(raw)
            if m:
                uidnext = int(m.group(1))
    return uidvalidity, uidnext


def _parse_uid_search_lines(lines: list[bytes | bytearray | str]) -> list[int]:
    uids: list[int] = []
    for line in lines:
        text = line.decode("utf-8", errors="ignore") if isinstance(line, (bytes, bytearray)) else str(line)
        if text.strip().startswith("SEARCH"):
            text = text.strip()[len("SEARCH") :]
        for token in text.split():
            if token.isdigit():
                uids.append(int(token))
    return sorted(set(uids))


def _extract_fetched_messages(lines: list[object]) -> list[tuple[int, bytes]]:
    results: list[tuple[int, bytes]] = []
    current_uid: int | None = None
    for item in lines:
        if isinstance(item, bytearray):
            if current_uid is not None:
                results.append((current_uid, bytes(item)))
                current_uid = None
        elif isinstance(item, bytes):
            m = _UID_RE.search(item)
            if m:
                current_uid = int(m.group(1))
        elif isinstance(item, str):
            m = _UID_RE.search(item.encode("utf-8", errors="ignore"))
            if m:
                current_uid = int(m.group(1))
    return results


class ImapWatcher:
    def __init__(self, settings: Settings, db: BridgeDatabase, notifier: NtfyNotifier) -> None:
        self._settings = settings
        self._db = db
        self._notifier = notifier
        self.status = WatcherStatus(imap_configured=settings.imap_configured)
        self._stop_event = asyncio.Event()

    def stop(self) -> None:
        self._stop_event.set()

    async def run_forever(self) -> None:
        if not self._settings.imap_configured:
            logger.info("IMAP credentials not configured; Email Bridge running in API-only mode")
            await self._stop_event.wait()
            return

        backoff = 5
        while not self._stop_event.is_set():
            try:
                await self._run_session()
                backoff = 5
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self.status.imap_connected = False
                self.status.last_error = str(exc)
                logger.warning("IMAP session error (%s); reconnecting in %ss", exc, backoff)
                try:
                    await asyncio.wait_for(self._stop_event.wait(), timeout=backoff)
                except asyncio.TimeoutError:
                    pass
                backoff = min(backoff * 2, 120)

    async def _run_session(self) -> None:
        client = aioimaplib.IMAP4_SSL(
            host=self._settings.imap_host,
            port=self._settings.imap_port,
            timeout=30,
        )
        try:
            await client.wait_hello_from_server()
            login_resp = await client.login(self._settings.imap_email, self._settings.imap_app_password)
            if login_resp.result != "OK":
                raise RuntimeError("IMAP login failed (check IMAP_EMAIL and IMAP_APP_PASSWORD)")

            select_resp = await client.select(self._settings.imap_folder)
            if select_resp.result != "OK":
                raise RuntimeError(f"Failed to select IMAP folder '{self._settings.imap_folder}'")

            uidvalidity, uidnext = _parse_folder_status(select_resp.lines)
            if uidvalidity is None:
                raise RuntimeError("IMAP server did not return UIDVALIDITY")

            self.status.imap_connected = True
            self.status.last_error = None
            self.status.uidvalidity = uidvalidity

            # Catch up before entering IDLE
            await self._sync_new_messages(client, uidvalidity, uidnext)

            while not self._stop_event.is_set():
                idle_task = await client.idle_start(timeout=self._settings.idle_renew_seconds)
                server_pushed = False
                try:
                    push_lines = await asyncio.wait_for(
                        client.wait_server_push(),
                        timeout=self._settings.idle_renew_seconds,
                    )
                    if push_lines:
                        joined = " ".join(
                            line.decode("utf-8", errors="ignore") if isinstance(line, (bytes, bytearray)) else str(line)
                            for line in push_lines
                        )
                        if "EXISTS" in joined or "RECENT" in joined:
                            server_pushed = True
                except asyncio.TimeoutError:
                    pass
                finally:
                    client.idle_done()
                    await asyncio.wait_for(idle_task, timeout=15)

                if self._stop_event.is_set():
                    break

                if server_pushed:
                    noop_resp = await client.noop()
                    _, latest_uidnext = _parse_folder_status(noop_resp.lines)
                    await self._sync_new_messages(client, uidvalidity, latest_uidnext)
                else:
                    # Periodic IDLE renewal + safety poll
                    noop_resp = await client.noop()
                    _, latest_uidnext = _parse_folder_status(noop_resp.lines)
                    await self._sync_new_messages(client, uidvalidity, latest_uidnext)
        finally:
            self.status.imap_connected = False
            try:
                await asyncio.wait_for(client.logout(), timeout=5)
            except Exception:
                pass

    async def _sync_new_messages(
        self,
        client: aioimaplib.IMAP4_SSL,
        uidvalidity: int,
        uidnext: int | None,
    ) -> int:
        stored_uv, stored_uid = self._db.get_imap_cursor()
        sender_filters = self._settings.parsed_sender_filters()

        if stored_uv == uidvalidity and stored_uid is not None and stored_uid > 0:
            if uidnext is not None and uidnext <= stored_uid + 1:
                self.status.last_sync_at_millis = int(time.time() * 1000)
                self.status.last_uid = stored_uid
                return 0
            search_criteria = f"UID {stored_uid + 1}:*"
        else:
            since_date = (
                dt.datetime.now(dt.timezone.utc)
                - dt.timedelta(days=max(1, self._settings.initial_lookback_days))
            ).strftime("%d-%b-%Y")
            search_criteria = f"SINCE {since_date}"

        search_resp = await client.uid_search(search_criteria)
        if search_resp.result != "OK":
            raise RuntimeError(f"IMAP UID SEARCH failed for '{search_criteria}'")

        candidate_uids = _parse_uid_search_lines(search_resp.lines)
        if stored_uv == uidvalidity and stored_uid is not None:
            candidate_uids = [u for u in candidate_uids if u > stored_uid]

        inserted_count = 0
        highest_uid = stored_uid if stored_uv == uidvalidity and stored_uid else 0

        for idx in range(0, len(candidate_uids), _FETCH_CHUNK_SIZE):
            chunk = candidate_uids[idx : idx + _FETCH_CHUNK_SIZE]
            uid_set = ",".join(str(u) for u in chunk)
            fetch_resp = await client.uid("fetch", uid_set, "(BODY.PEEK[])")
            if fetch_resp.result != "OK":
                raise RuntimeError(f"IMAP UID FETCH failed for {uid_set}")

            now_ms = int(time.time() * 1000)
            for uid, raw_bytes in _extract_fetched_messages(fetch_resp.lines):
                highest_uid = max(highest_uid, uid)
                parsed = parse_raw_email(raw_bytes, fallback_millis=now_ms)
                if not sender_matches_filters(parsed.sender, sender_filters):
                    continue
                ext_id = f"{uidvalidity}:{uid}"
                if self._db.insert_message(
                    external_id=ext_id,
                    sender=parsed.sender,
                    subject=parsed.subject,
                    received_at_millis=parsed.received_at_millis,
                    text_body=parsed.text_body,
                ):
                    inserted_count += 1

        if uidnext is not None and uidnext > 1:
            highest_uid = max(highest_uid, uidnext - 1)
        if highest_uid > 0:
            self._db.set_imap_cursor(uidvalidity, highest_uid)
            self.status.last_uid = highest_uid

        self.status.last_sync_at_millis = int(time.time() * 1000)

        if inserted_count > 0:
            logger.info("Cached %d new matching email(s)", inserted_count)
            await self._notifier.send_wakeup()

        return inserted_count
