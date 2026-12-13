"""RFC 2822 / MIME email parser with RFC 2047 decoding and HTML-to-text cleanup."""

from __future__ import annotations

import email
import email.header
import email.policy
import email.utils
import html
import re
from dataclasses import dataclass
from html.parser import HTMLParser


@dataclass(frozen=True)
class ParsedEmail:
    sender: str
    subject: str
    received_at_millis: int
    text_body: str


class _HtmlTextExtractor(HTMLParser):
    _BLOCK_TAGS = {"p", "div", "br", "tr", "li", "h1", "h2", "h3", "h4", "h5", "h6", "table"}
    _SKIP_TAGS = {"script", "style", "head"}

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self._chunks: list[str] = []
        self._skip_depth = 0

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        lowered = tag.lower()
        if lowered in self._SKIP_TAGS:
            self._skip_depth += 1
        elif lowered in self._BLOCK_TAGS and self._skip_depth == 0:
            self._chunks.append("\n")

    def handle_endtag(self, tag: str) -> None:
        lowered = tag.lower()
        if lowered in self._SKIP_TAGS and self._skip_depth > 0:
            self._skip_depth -= 1
        elif lowered in self._BLOCK_TAGS and self._skip_depth == 0:
            self._chunks.append("\n")

    def handle_data(self, data: str) -> None:
        if self._skip_depth == 0 and data:
            self._chunks.append(data)

    def get_text(self) -> str:
        raw = "".join(self._chunks)
        raw = html.unescape(raw)
        lines = [re.sub(r"[ \t]+", " ", line).strip() for line in raw.splitlines()]
        collapsed = "\n".join(line for line in lines if line)
        return re.sub(r"\n{3,}", "\n\n", collapsed).strip()


def html_to_plain_text(raw_html: str) -> str:
    parser = _HtmlTextExtractor()
    parser.feed(raw_html)
    parser.close()
    return parser.get_text()


def _decode_header_value(raw: str | None) -> str:
    if not raw:
        return ""
    parts: list[str] = []
    for chunk, charset in email.header.decode_header(raw):
        if isinstance(chunk, bytes):
            encoding = charset or "utf-8"
            try:
                parts.append(chunk.decode(encoding, errors="replace"))
            except LookupError:
                parts.append(chunk.decode("utf-8", errors="replace"))
        else:
            parts.append(chunk)
    return "".join(parts).strip()


def _extract_sender(raw_from: str) -> str:
    decoded = _decode_header_value(raw_from)
    _, addr = email.utils.parseaddr(decoded)
    return (addr or decoded).strip()


def _extract_timestamp_millis(raw_date: str | None, fallback_millis: int) -> int:
    if not raw_date:
        return fallback_millis
    try:
        dt = email.utils.parsedate_to_datetime(raw_date)
        if dt is not None:
            return int(dt.timestamp() * 1000)
    except (TypeError, ValueError, OverflowError):
        pass
    return fallback_millis


def _decode_part_payload(part: email.message.Message) -> str:
    payload = part.get_payload(decode=True)
    if payload is None:
        raw = part.get_payload()
        return raw if isinstance(raw, str) else ""
    charset = part.get_content_charset() or "utf-8"
    try:
        return payload.decode(charset, errors="replace")
    except LookupError:
        return payload.decode("utf-8", errors="replace")


def parse_raw_email(raw_bytes: bytes, fallback_millis: int) -> ParsedEmail:
    msg = email.message_from_bytes(raw_bytes)
    sender = _extract_sender(msg.get("From", ""))
    subject = _decode_header_value(msg.get("Subject", ""))
    received_at = _extract_timestamp_millis(msg.get("Date"), fallback_millis)

    plain_parts: list[str] = []
    html_parts: list[str] = []

    if msg.is_multipart():
        for part in msg.walk():
            disposition = (part.get("Content-Disposition") or "").lower()
            if "attachment" in disposition:
                continue
            ctype = part.get_content_type()
            if ctype == "text/plain":
                text = _decode_part_payload(part).strip()
                if text:
                    plain_parts.append(text)
            elif ctype == "text/html":
                raw_html = _decode_part_payload(part).strip()
                if raw_html:
                    html_parts.append(raw_html)
    else:
        ctype = msg.get_content_type()
        decoded = _decode_part_payload(msg).strip()
        if ctype == "text/html":
            html_parts.append(decoded)
        elif decoded:
            plain_parts.append(decoded)

    if plain_parts:
        body = "\n\n".join(plain_parts).strip()
    elif html_parts:
        body = "\n\n".join(html_to_plain_text(h) for h in html_parts if h).strip()
    else:
        body = ""

    return ParsedEmail(
        sender=sender,
        subject=subject,
        received_at_millis=received_at,
        text_body=body,
    )


def sender_matches_filters(sender: str, filters: list[str]) -> bool:
    if not filters:
        return True
    lowered = sender.lower()
    return any(f in lowered for f in filters)
