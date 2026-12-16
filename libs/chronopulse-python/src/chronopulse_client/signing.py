"""Request signing, byte for byte the same as the Java class com.chronopulse.api.HmacSignature.

The server signs every dispatch with a secret both sides know:

    signature = lower-case hex of HMAC-SHA256(secret, f"{timestamp}." + raw body bytes)

and sends it in two headers. The client recomputes it over the bytes it received. A different
body, timestamp or secret gives a different signature; an old timestamp limits how long a captured
request can be replayed.
"""

import hashlib
import hmac

SIGNATURE_HEADER = "X-ChronoPulse-Signature"
TIMESTAMP_HEADER = "X-ChronoPulse-Timestamp"
TASK_ID_HEADER = "X-ChronoPulse-Task-Id"


def sign(secret: str, timestamp_seconds: int, body: bytes) -> str:
    """Lower-case hex HMAC-SHA256 over ``f"{timestamp_seconds}." + body``."""
    mac = hmac.new(secret.encode("utf-8"), digestmod=hashlib.sha256)
    mac.update(f"{timestamp_seconds}.".encode())
    mac.update(body)
    return mac.hexdigest()


def verify(
    secret: str,
    timestamp_header: str | None,
    body: bytes,
    signature_header: str | None,
    max_skew_seconds: float,
    now_seconds: float,
) -> bool:
    """True only if the signature matches and the timestamp is within ``max_skew_seconds`` of now."""
    if not secret or timestamp_header is None or signature_header is None:
        return False
    try:
        timestamp = int(timestamp_header.strip())
    except ValueError:
        return False
    if abs(int(now_seconds) - timestamp) > max_skew_seconds:
        return False
    expected = sign(secret, timestamp, body)
    # Constant time, so the response time does not reveal how many leading characters matched.
    return hmac.compare_digest(expected, signature_header.strip().lower())
