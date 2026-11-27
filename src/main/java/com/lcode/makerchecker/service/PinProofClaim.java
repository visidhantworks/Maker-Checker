package com.lcode.makerchecker.service;

import java.time.Instant;

/** Internal consumed challenge. Never deserialize from a client request. */
public final class PinProofClaim {
    final String userId;
    final long sessionId;
    final long confirmId;
    final String action;
    final String credentialVersion;
    final String sessionSaltHash;
    final Instant expiresAt;
    final String authMessage;
    final String expectedClientHash;
    final String proof;

    PinProofClaim(String userId, long sessionId, long confirmId, String action, String credentialVersion,
                  String sessionSaltHash, Instant expiresAt, String authMessage, String expectedClientHash, String proof) {
        this.userId = userId;
        this.sessionId = sessionId;
        this.confirmId = confirmId;
        this.action = action;
        this.credentialVersion = credentialVersion;
        this.sessionSaltHash = sessionSaltHash;
        this.expiresAt = expiresAt;
        this.authMessage = authMessage;
        this.expectedClientHash = expectedClientHash;
        this.proof = proof;
    }

    @Override public String toString() { return "PinProofClaim[redacted]"; }
}
