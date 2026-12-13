"""Tests for MIME/RFC 2047 email parsing and HTML-to-text extraction."""

from app.email_parser import parse_raw_email, sender_matches_filters


def test_parse_multipart_with_rfc2047_and_html_fallback():
    raw = (
        b"From: HDFC Bank Alerts <alerts@hdfcbank.net>\r\n"
        b"Subject: =?UTF-8?B?VVBJIHR4biBhbGVydCDwn5Kw?=\r\n"
        b"Date: Thu, 05 Dec 2026 10:30:00 +0530\r\n"
        b"MIME-Version: 1.0\r\n"
        b"Content-Type: text/html; charset=utf-8\r\n"
        b"\r\n"
        b"<html><head><style>.x{}</style></head><body>"
        b"<p>Rs.250.00 debited from account **1234.</p>"
        b"<div>Ref: 987654321</div>"
        b"</body></html>"
    )
    parsed = parse_raw_email(raw, fallback_millis=1000)

    assert parsed.sender == "alerts@hdfcbank.net"
    assert parsed.subject == "UPI txn alert \U0001f4b0"
    assert parsed.received_at_millis > 1000
    assert "Rs.250.00 debited from account **1234." in parsed.text_body
    assert "Ref: 987654321" in parsed.text_body
    assert ".x{}" not in parsed.text_body


def test_parse_prefers_plain_text_over_html_in_multipart():
    raw = (
        b"From: alerts@hdfcbank.bank.in\r\n"
        b"Subject: Debit alert\r\n"
        b"MIME-Version: 1.0\r\n"
        b"Content-Type: multipart/alternative; boundary=\"b1\"\r\n"
        b"\r\n"
        b"--b1\r\n"
        b"Content-Type: text/plain; charset=utf-8\r\n\r\n"
        b"Plain body Rs.100 debited\r\n"
        b"--b1\r\n"
        b"Content-Type: text/html; charset=utf-8\r\n\r\n"
        b"<p>HTML body</p>\r\n"
        b"--b1--\r\n"
    )
    parsed = parse_raw_email(raw, fallback_millis=5555)
    assert parsed.text_body == "Plain body Rs.100 debited"
    assert parsed.received_at_millis == 5555


def test_sender_matches_filters():
    assert sender_matches_filters("alerts@hdfcbank.net", ["hdfcbank"])
    assert not sender_matches_filters("newsletter@example.com", ["hdfcbank"])
    assert sender_matches_filters("anyone@example.com", [])
