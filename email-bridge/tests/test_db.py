"""Tests for SQLite storage, deduplication, ack, and retention pruning."""

import time
from app.db import BridgeDatabase


def test_insert_dedup_cursor_and_ack(tmp_path):
    db = BridgeDatabase(str(tmp_path / "bridge.db"))
    try:
        assert db.insert_message("1:10", "alerts@hdfcbank.net", "Alert 1", 1000, "Body 1") is True
        assert db.insert_message("1:10", "alerts@hdfcbank.net", "Alert 1", 1000, "Body 1") is False
        assert db.insert_message("1:11", "alerts@hdfcbank.net", "Alert 2", 2000, "Body 2") is True

        cursor, items = db.fetch_since_cursor(None)
        assert [m.external_id for m in items] == ["1:10", "1:11"]
        assert cursor == str(items[-1].row_id)

        next_cursor, empty_items = db.fetch_since_cursor(cursor)
        assert next_cursor == cursor
        assert empty_items == []

        assert db.ack_up_to(str(items[0].row_id), delete_immediately=True) == 1
        assert db.count_messages() == 1

        millis_cursor, recent = db.fetch_since_millis(1500)
        assert millis_cursor == str(items[-1].row_id)
        assert [m.external_id for m in recent] == ["1:11"]
    finally:
        db.close()


def test_retention_pruning(tmp_path):
    db = BridgeDatabase(str(tmp_path / "prune.db"))
    try:
        db.insert_message("1:1", "a@b.com", "Old", 1000, "Old body")
        old_ts = int((time.time() - 10 * 86400) * 1000)
        db._conn.execute("UPDATE messages SET created_at_millis = ? WHERE external_id = '1:1'", (old_ts,))
        db._conn.commit()
        db.insert_message("1:2", "a@b.com", "New", 2000, "New body")

        pruned = db.prune_expired(retention_days=7)
        assert pruned == 1
        assert db.count_messages() == 1
    finally:
        db.close()
