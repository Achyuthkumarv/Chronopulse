package com.chronopulse.api;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Request signing shared by the server (signs) and clients (verify), JDK only.
 *
 * <p>The signature covers the timestamp and the exact body bytes, so neither can be altered, and
 * the timestamp limits how long a captured request stays valid. Verification compares in constant
 * time so the response timing does not leak how many leading characters matched.
 */
public final class HmacSignature {

    private static final String ALGORITHM = "HmacSHA256";

    private HmacSignature() {
    }

    /** Lower-case hex HMAC-SHA256 over {@code timestampSeconds + "." + body}. */
    public static String sign(String secret, long timestampSeconds, byte[] body) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(body);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /**
     * @param timestampHeader value of {@link ChronoHeaders#TIMESTAMP}
     * @param signatureHeader value of {@link ChronoHeaders#SIGNATURE}
     * @param maxSkew         how far the timestamp may be from {@code now}, in either direction
     * @return true only if the signature matches and the timestamp is fresh
     */
    public static boolean verify(String secret, String timestampHeader, byte[] body, String signatureHeader,
                                 Duration maxSkew, Instant now) {
        if (secret == null || timestampHeader == null || signatureHeader == null || body == null) {
            return false;
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(now.getEpochSecond() - timestamp) > maxSkew.toSeconds()) {
            return false;
        }
        byte[] expected = sign(secret, timestamp, body).getBytes(StandardCharsets.UTF_8);
        byte[] actual = signatureHeader.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }
}
