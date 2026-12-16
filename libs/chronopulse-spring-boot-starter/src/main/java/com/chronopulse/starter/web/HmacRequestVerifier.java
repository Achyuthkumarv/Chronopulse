package com.chronopulse.starter.web;

import com.chronopulse.api.HmacSignature;
import java.time.Clock;
import java.time.Duration;

/** Checks that a dispatch was signed by a server that knows the shared secret, recently. */
public class HmacRequestVerifier {

    private final String secret;
    private final Duration maxClockSkew;
    private final Clock clock;

    public HmacRequestVerifier(String secret, Duration maxClockSkew, Clock clock) {
        this.secret = secret;
        this.maxClockSkew = maxClockSkew;
        this.clock = clock;
    }

    public boolean verify(String timestampHeader, byte[] body, String signatureHeader) {
        return HmacSignature.verify(secret, timestampHeader, body, signatureHeader, maxClockSkew, clock.instant());
    }
}
