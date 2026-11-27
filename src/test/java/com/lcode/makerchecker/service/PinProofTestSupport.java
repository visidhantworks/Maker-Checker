package com.lcode.makerchecker.service;

import com.lcode.makerchecker.security.PinProofCrypto;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Arrays;
import java.util.Map;

public class PinProofTestSupport {
    private final PinProofTransactionService proofs;
    private final JdbcTemplate jdbc;
    private final SessionTokenService random;

    public PinProofTestSupport(PinProofTransactionService proofs, JdbcTemplate jdbc, SessionTokenService random) {
        this.proofs = proofs;
        this.jdbc = jdbc;
        this.random = random;
    }

    @TestConfiguration
    public static class Configuration {
        @Bean PinProofTestSupport pinProofTestSupport(PinProofTransactionService proofs, JdbcTemplate jdbc, SessionTokenService random) {
            return new PinProofTestSupport(proofs, jdbc, random);
        }
    }

    public void enrollIfNeeded(long sessionId, String token, String validPin) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT u.TPIN_HASH, p.BCRYPT_FINGERPRINT, p.VERIFIER_CIPHERTEXT FROM USER_SESSION s
                JOIN APP_USER u ON u.USER_ID=s.USER_ID LEFT JOIN PIN_CREDENTIAL p ON p.USER_ID=u.USER_ID
                WHERE s.SESSION_ID=?
                """, sessionId);
        if (row.get("VERIFIER_CIPHERTEXT") == null
                || !PinProofCrypto.fingerprint((String) row.get("TPIN_HASH")).equals(row.get("BCRYPT_FINGERPRINT"))) {
            Map<String, Object> result = proofs.enroll(sessionId, token, validPin);
            if (!Boolean.TRUE.equals(result.get("successful"))) throw new AssertionError("Test enrollment failed: " + result.get("code"));
        }
    }

    public String proof(long confirmId, long sessionId, String token, String pin) {
        Map<String, Object> challenge = proofs.challenge(confirmId, sessionId, token, random.generateToken());
        return clientProof(pin, challenge);
    }

    public PinAuthorization authorize(long confirmId, long sessionId, String token, String pin) {
        enrollIfNeeded(sessionId, token, pin);
        String proof = proof(confirmId, sessionId, token, pin);
        String action = jdbc.queryForObject("SELECT ACTION_CODE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", String.class, confirmId);
        var claim = proofs.claim(confirmId, sessionId, token, action, proof);
        PinProofTransactionService.Outcome result = claim.claim() == null
                ? new PinProofTransactionService.Outcome(null, claim.code())
                : proofs.verifyClaim(claim.claim(), token);
        if (result.authorization() == null) throw new PinProtocolException(result.code(), 400, "Test PIN proof rejected");
        return result.authorization();
    }

    public static String clientProof(String pin, Map<String, Object> challenge) {
        byte[] salted = PinProofCrypto.derive(pin.toCharArray(), PinProofCrypto.decode((String) challenge.get("credentialSalt")),
                ((Number) challenge.get("iterations")).intValue());
        String transcript = challenge.get("confirmationId") + "." + challenge.get("action") + "."
                + challenge.get("clientNonce") + "." + challenge.get("sessionSalt") + "." + challenge.get("challengeId");
        try {
            return "v2:" + challenge.get("challengeId") + ":" + PinProofCrypto.encode(
                    PinProofCrypto.hmac(salted, "makerchecker/pin-client/v2:" + transcript));
        } finally { Arrays.fill(salted, (byte) 0); }
    }
}
