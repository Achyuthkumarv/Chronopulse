from chronopulse_client import signing

# The same vector as HmacSignatureTest.matchesTheSharedTestVector in chronopulse-api (Java),
# computed independently with: printf '%s' '1797854400.{"taskId":"t-1"}' | openssl dgst -sha256 -hmac 's3cret'
SECRET = "s3cret"
TIMESTAMP = 1797854400  # 2026-12-21T12:00:00Z
BODY = b'{"taskId":"t-1"}'
EXPECTED = "6216d8d152039975f945a87dd8b9f68ca9fffae2f60e3e4962416b2dd2159f32"


def test_signs_exactly_like_the_java_side():
    assert signing.sign(SECRET, TIMESTAMP, BODY) == EXPECTED


def test_verifies_a_fresh_signature_in_either_case():
    assert signing.verify(SECRET, str(TIMESTAMP), BODY, EXPECTED, 300, TIMESTAMP + 10)
    assert signing.verify(SECRET, f" {TIMESTAMP} ", BODY, EXPECTED.upper(), 300, TIMESTAMP)


def test_rejects_a_changed_body_secret_or_timestamp():
    assert not signing.verify(SECRET, str(TIMESTAMP), b'{"taskId":"t-2"}', EXPECTED, 300, TIMESTAMP)
    assert not signing.verify("other", str(TIMESTAMP), BODY, EXPECTED, 300, TIMESTAMP)
    assert not signing.verify(SECRET, str(TIMESTAMP + 1), BODY, EXPECTED, 300, TIMESTAMP)


def test_rejects_old_or_future_timestamps_even_when_signed_correctly():
    old = TIMESTAMP - 360
    assert not signing.verify(SECRET, str(old), BODY, signing.sign(SECRET, old, BODY), 300, TIMESTAMP)
    future = TIMESTAMP + 360
    assert not signing.verify(SECRET, str(future), BODY, signing.sign(SECRET, future, BODY), 300, TIMESTAMP)


def test_rejects_missing_or_malformed_headers():
    assert not signing.verify(SECRET, None, BODY, EXPECTED, 300, TIMESTAMP)
    assert not signing.verify(SECRET, "yesterday", BODY, EXPECTED, 300, TIMESTAMP)
    assert not signing.verify(SECRET, str(TIMESTAMP), BODY, None, 300, TIMESTAMP)
