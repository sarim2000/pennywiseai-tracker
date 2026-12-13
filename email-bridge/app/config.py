"""Environment-driven configuration for PennyWise Email Bridge."""

from functools import lru_cache
from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # HTTP server & storage
    port: int = Field(default=8788, alias="PORT")
    db_path: str = Field(default="/data/email-bridge.db", alias="DB_PATH")
    bridge_auth_token: str = Field(default="", alias="BRIDGE_AUTH_TOKEN")
    log_level: str = Field(default="INFO", alias="LOG_LEVEL")

    # IMAP source
    imap_email: str = Field(default="", alias="IMAP_EMAIL")
    imap_app_password: str = Field(default="", alias="IMAP_APP_PASSWORD")
    imap_host: str = Field(default="imap.gmail.com", alias="IMAP_HOST")
    imap_port: int = Field(default=993, alias="IMAP_PORT")
    imap_folder: str = Field(default="INBOX", alias="IMAP_FOLDER")
    initial_lookback_days: int = Field(default=7, alias="INITIAL_LOOKBACK_DAYS")
    idle_renew_seconds: int = Field(default=1080, alias="IDLE_RENEW_SECONDS")

    # Filtering & retention
    sender_filters: str = Field(default="hdfcbank", alias="SENDER_FILTERS")
    message_retention_days: int = Field(default=7, alias="MESSAGE_RETENTION_DAYS")
    delete_on_ack: bool = Field(default=False, alias="DELETE_ON_ACK")

    # Optional ntfy real-time wake-up
    ntfy_topic: str = Field(default="", alias="NTFY_TOPIC")
    ntfy_server_url: str = Field(default="https://ntfy.sh", alias="NTFY_SERVER_URL")
    ntfy_secret: str = Field(default="", alias="NTFY_SECRET")
    ntfy_access_token: str = Field(default="", alias="NTFY_ACCESS_TOKEN")

    def parsed_sender_filters(self) -> list[str]:
        raw = self.sender_filters.strip()
        if not raw or raw == "*":
            return []
        return [part.strip().lower() for part in raw.split(",") if part.strip()]

    @property
    def imap_configured(self) -> bool:
        return bool(self.imap_email.strip() and self.imap_app_password.strip())

    @property
    def ntfy_configured(self) -> bool:
        return bool(self.ntfy_topic.strip() and self.ntfy_server_url.strip())


@lru_cache
def get_settings() -> Settings:
    return Settings()
