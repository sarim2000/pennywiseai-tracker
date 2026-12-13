"""Tests for FastAPI endpoints and Bearer authentication."""

from fastapi.testclient import TestClient

from app.config import Settings
from app.db import BridgeDatabase
from app.main import create_app


def _make_client(tmp_path, token: str = "top-secret"):
    db = BridgeDatabase(str(tmp_path / "api.db"))
    settings = Settings(
        DB_PATH=str(tmp_path / "api.db"),
        BRIDGE_AUTH_TOKEN=token,
        IMAP_EMAIL="",
        IMAP_APP_PASSWORD="",
    )
    app = create_app(settings=settings, db=db)
    return TestClient(app), db


def test_health_and_auth_enforcement(tmp_path):
    client, db = _make_client(tmp_path, token="secret-123")
    with client:
        assert client.get("/healthz").status_code == 200
        assert client.get("/v1/health").status_code == 401
        assert client.get("/v1/health", headers={"Authorization": "Bearer wrong"}).status_code == 401

        res = client.get("/v1/health", headers={"Authorization": "Bearer secret-123"})
        assert res.status_code == 200
        assert res.json()["status"] == "ok"
    db.close()


def test_messages_pagination_rescan_and_ack(tmp_path):
    client, db = _make_client(tmp_path, token="tok")
    db.insert_message("99:1", "alerts@hdfcbank.net", "Debit", 1733400001000, "Debited Rs 250")
    db.insert_message("99:2", "alerts@hdfcbank.net", "Credit", 1733400009000, "Credited Rs 500")

    headers = {"Authorization": "Bearer tok"}
    with client:
        res = client.get("/v1/messages", headers=headers)
        assert res.status_code == 200
        body = res.json()
        assert body["cursor"] == "2"
        assert len(body["messages"]) == 2
        assert body["messages"][0] == {
            "id": "99:1",
            "from": "alerts@hdfcbank.net",
            "subject": "Debit",
            "receivedAtMillis": 1733400001000,
            "textBody": "Debited Rs 250",
        }

        res_since = client.get("/v1/messages?since=1", headers=headers)
        assert [m["id"] for m in res_since.json()["messages"]] == ["99:2"]

        res_millis = client.get("/v1/messages?sinceMillis=1733400005000", headers=headers)
        assert [m["id"] for m in res_millis.json()["messages"]] == ["99:2"]

        ack = client.post("/v1/messages/ack", json={"upToCursor": body["cursor"]}, headers=headers)
        assert ack.status_code == 200
        assert ack.json()["acknowledged"] == 2
    db.close()
