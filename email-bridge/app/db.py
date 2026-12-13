"""SQLite WAL storage for cached emails, IMAP UID cursors, and retention pruning."""

from __future__ import annotations

import os
import sqlite3
import threading
import time
from dataclasses import dataclass


@dataclass(frozen=True)
class StoredEmail:
    row_id: int
    external_id: str
    sender: str
    subject: str
    received_at_millis: int
    text_body: str


class BridgeDatabase:
    def __init__(self, db_path: str) -> None:
        self._db_path = db_path
        if db_path != ":memory:":
            parent = os.path.dirname(os.path.abspath(db_path))
            if parent:
                os.makedirs(parent, exist_ok=True)
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL;")
            self._conn.execute("PRAGMA synchronous=NORMAL;")
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    external_id TEXT NOT NULL UNIQUE,
                    sender TEXT NOT NULL,
                    subject TEXT NOT NULL,
                    received_at_millis INTEGER NOT NULL,
                    text_body TEXT NOT NULL,
                    created_at_millis INTEGER NOT NULL,
                    acked INTEGER NOT NULL DEFAULT 0
                );
                """
            )
            self._conn.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_messages_received_at
                ON messages (received_at_millis);
                """
            )
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS sync_state (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                """
            )
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def insert_message(
        self,
        external_id: str,
        sender: str,
        subject: str,
        received_at_millis: int,
        text_body: str,
    ) -> bool:
        """Inserts a message if not already cached. Returns True if newly inserted."""
        now_ms = int(time.time() * 1000)
        with self._lock:
            cur = self._conn.execute(
                """
                INSERT OR IGNORE INTO messages (
                    external_id, sender, subject, received_at_millis, text_body, created_at_millis
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                (external_id, sender, subject, received_at_millis, text_body, now_ms),
            )
            self._conn.commit()
            return cur.rowcount > 0

    def fetch_since_cursor(self, since_cursor: str | None, limit: int = 200) -> tuple[str | None, list[StoredEmail]]:
        since_id = 0
        if since_cursor:
            try:
                since_id = max(0, int(since_cursor))
            except ValueError:
                since_id = 0

        with self._lock:
            rows = self._conn.execute(
                """
                SELECT id, external_id, sender, subject, received_at_millis, text_body
                FROM messages
                WHERE id > ?
                ORDER BY id ASC
                LIMIT ?
                """,
                (since_id, limit),
            ).fetchall()

        items = [
            StoredEmail(
                row_id=row["id"],
                external_id=row["external_id"],
                sender=row["sender"],
                subject=row["subject"],
                received_at_millis=row["received_at_millis"],
                text_body=row["text_body"],
            )
            for row in rows
        ]
        next_cursor = str(items[-1].row_id) if items else (str(since_id) if since_cursor else None)
        return next_cursor, items

    def fetch_since_millis(self, since_millis: int, limit: int = 500) -> tuple[str | None, list[StoredEmail]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT id, external_id, sender, subject, received_at_millis, text_body
                FROM messages
                WHERE received_at_millis >= ?
                ORDER BY id ASC
                LIMIT ?
                """,
                (since_millis, limit),
            ).fetchall()

        items = [
            StoredEmail(
                row_id=row["id"],
                external_id=row["external_id"],
                sender=row["sender"],
                subject=row["subject"],
                received_at_millis=row["received_at_millis"],
                text_body=row["text_body"],
            )
            for row in rows
        ]
        next_cursor = str(items[-1].row_id) if items else None
        return next_cursor, items

    def ack_up_to(self, up_to_cursor: str, delete_immediately: bool = False) -> int:
        try:
            cursor_id = int(up_to_cursor)
        except ValueError:
            return 0
        with self._lock:
            if delete_immediately:
                cur = self._conn.execute("DELETE FROM messages WHERE id <= ?", (cursor_id,))
            else:
                cur = self._conn.execute("UPDATE messages SET acked = 1 WHERE id <= ? AND acked = 0", (cursor_id,))
            self._conn.commit()
            return cur.rowcount

    def prune_expired(self, retention_days: int) -> int:
        if retention_days <= 0:
            return 0
        cutoff_ms = int((time.time() - retention_days * 86400) * 1000)
        with self._lock:
            cur = self._conn.execute("DELETE FROM messages WHERE created_at_millis < ?", (cutoff_ms,))
            self._conn.commit()
            return cur.rowcount

    def count_messages(self) -> int:
        with self._lock:
            row = self._conn.execute("SELECT COUNT(*) AS cnt FROM messages").fetchone()
            return int(row["cnt"]) if row else 0

    def get_imap_cursor(self) -> tuple[int | None, int | None]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT key, value FROM sync_state WHERE key IN ('imap_uidvalidity', 'imap_last_uid')"
            ).fetchall()
        mapping = {row["key"]: row["value"] for row in rows}
        uv = int(mapping["imap_uidvalidity"]) if "imap_uidvalidity" in mapping else None
        uid = int(mapping["imap_last_uid"]) if "imap_last_uid" in mapping else None
        return uv, uid

    def set_imap_cursor(self, uidvalidity: int, last_uid: int) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO sync_state (key, value) VALUES ('imap_uidvalidity', ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (str(uidvalidity),),
            )
            self._conn.execute(
                "INSERT INTO sync_state (key, value) VALUES ('imap_last_uid', ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (str(last_uid),),
            )
            self._conn.commit()
