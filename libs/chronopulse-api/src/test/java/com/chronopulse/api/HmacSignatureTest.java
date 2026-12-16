package com.chronopulse.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class HmacSignatureTest {

    private static final String SECRET = "s3cret";
    private static final Duration SKEW = Duration.ofMinutes(5);
    private static final Instant NOW = Instant.parse("2026-11-23T12:00:00Z");
    private static final byte[] BODY = "{\"taskId\":\"t-1\"}".getBytes(StandardCharsets.UTF_8);

    private final long ts = NOW.getEpochSecond();
    private final String signature = HmacSignature.sign(SECRET, ts, BODY);

    @Test
    void roundTrips() {
        assertThat(signature).hasSize(64).matches("[0-9a-f]+");
        assertThat(HmacSignature.verify(SECRET, Long.toString(ts), BODY, signature, SKEW, NOW)).isTrue();
    }

    /**
     * A fixed vector, computed outside Java with
     * {@code printf '%s' '1797854400.{"taskId":"t-1"}' | openssl dgst -sha256 -hmac 's3cret'}.
     * The Python client's tests (chronopulse-python) check the very same vector, so both sides
     * provably sign the same bytes the same way.
     */
    @Test
    void matchesTheSharedTestVector() {
        assertThat(HmacSignature.sign("s3cret", 1797854400L, BODY))
                .isEqualTo("6216d8d152039975f945a87dd8b9f68ca9fffae2f60e3e4962416b2dd2159f32");
    }

    @Test
    void rejectsATamperedBody() {
        byte[] tampered = "{\"taskId\":\"t-2\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(HmacSignature.verify(SECRET, Long.toString(ts), tampered, signature, SKEW, NOW)).isFalse();
    }

    @Test
    void rejectsTheWrongSecretAndATamperedTimestamp() {
        assertThat(HmacSignature.verify("other", Long.toString(ts), BODY, signature, SKEW, NOW)).isFalse();
        assertThat(HmacSignature.verify(SECRET, Long.toString(ts + 1), BODY, signature, SKEW, NOW)).isFalse();
    }

    @Test
    void rejectsStaleOrFutureTimestampsEvenWithAValidSignature() {
        long old = NOW.minus(Duration.ofMinutes(6)).getEpochSecond();
        assertThat(HmacSignature.verify(SECRET, Long.toString(old), BODY, HmacSignature.sign(SECRET, old, BODY), SKEW, NOW))
                .isFalse();
        long future = NOW.plus(Duration.ofMinutes(6)).getEpochSecond();
        assertThat(HmacSignature.verify(SECRET, Long.toString(future), BODY, HmacSignature.sign(SECRET, future, BODY), SKEW, NOW))
                .isFalse();
    }

    @Test
    void rejectsMissingOrMalformedHeaders() {
        assertThat(HmacSignature.verify(SECRET, null, BODY, signature, SKEW, NOW)).isFalse();
        assertThat(HmacSignature.verify(SECRET, "yesterday", BODY, signature, SKEW, NOW)).isFalse();
        assertThat(HmacSignature.verify(SECRET, Long.toString(ts), BODY, null, SKEW, NOW)).isFalse();
    }
}
