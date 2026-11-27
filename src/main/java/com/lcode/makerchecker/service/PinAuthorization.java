package com.lcode.makerchecker.service;

import java.time.Instant;

/** Internal evidence produced only after a single-use PIN proof is consumed. */
public final class PinAuthorization {
    final String userId;
    final long sessionId;
    final long confirmId;
    final String action;
    final String credentialVersion;
    final String sessionSaltHash;
    final Instant expiresAt;
    private final String serverProof;

    PinAuthorization(String userId, long sessionId, long confirmId, String action,
                     String credentialVersion, String sessionSaltHash, Instant expiresAt, String serverProof) {
        this.userId = userId;
        this.sessionId = sessionId;
        this.confirmId = confirmId;
        this.action = action;
        this.credentialVersion = credentialVersion;
        this.sessionSaltHash = sessionSaltHash;
        this.expiresAt = expiresAt;
        this.serverProof = serverProof;
    }

    public String serverProof() { return serverProof; }

    @Override
    public String toString() { return "PinAuthorization[redacted]"; }
}
