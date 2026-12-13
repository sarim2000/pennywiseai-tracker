"""Constant-time Bearer token authentication dependency."""

import hmac
from fastapi import Header, HTTPException, status


def make_auth_dependency(expected_token: str):
    cleaned = expected_token.strip()

    async def verify_bearer_token(authorization: str | None = Header(default=None)) -> None:
        if not cleaned:
            return
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Missing or invalid Bearer token",
            )
        supplied = authorization[len("Bearer ") :].strip()
        if not hmac.compare_digest(supplied, cleaned):
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Invalid Bearer token",
            )

    return verify_bearer_token
