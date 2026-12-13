"""Optional zero-PII real-time wake-up publisher for ntfy."""

from __future__ import annotations

import logging
import httpx

from app.config import Settings

logger = logging.getLogger(__name__)


class NtfyNotifier:
    def __init__(self, settings: Settings) -> None:
        self._settings = settings

    async def send_wakeup(self) -> bool:
        if not self._settings.ntfy_configured:
            return False

        base = self._settings.ntfy_server_url.strip().rstrip("/")
        topic = self._settings.ntfy_topic.strip().lstrip("/")
        url = f"{base}/{topic}"

        secret = self._settings.ntfy_secret.strip()
        payload = f"pennywise-wake {secret}" if secret else "pennywise-wake"

        headers = {
            "Title": "PennyWise Sync",
            "Priority": "default",
        }
        token = self._settings.ntfy_access_token.strip()
        if token:
            headers["Authorization"] = f"Bearer {token}"

        try:
            async with httpx.AsyncClient(timeout=10.0) as client:
                response = await client.post(url, content=payload.encode("utf-8"), headers=headers)
                response.raise_for_status()
            logger.info("Sent ntfy wake-up ping to topic '%s'", topic)
            return True
        except Exception as exc:
            logger.warning("Failed to publish ntfy wake-up ping: %s", exc)
            return False
