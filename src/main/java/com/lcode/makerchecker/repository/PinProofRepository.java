package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Repository
public class PinProofRepository {
    private final JdbcTemplate jdbc;

    public PinProofRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Map<String, Object> credential(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM PIN_CREDENTIAL WHERE USER_ID = ?", userId);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    public String sessionSalt(long sessionId, String userId) {
        return jdbc.queryForObject("""
                SELECT SESSION_SALT FROM USER_SESSION
                WHERE SESSION_ID = ? AND USER_ID = ? AND SESSION_STATUS = 'ACTIVE'
                  AND EXPIRES_AT > SYSTIMESTAMP AND ABSOLUTE_EXPIRES_AT > SYSTIMESTAMP
                """, String.class, sessionId, userId);
    }

    public void enroll(String userId, String version, String fingerprint, String salt,
                       int iterations, String verifierCiphertext) {
        jdbc.update("DELETE FROM PIN_CREDENTIAL WHERE USER_ID = ?", userId);
        jdbc.update("""
                INSERT INTO PIN_CREDENTIAL
                    (USER_ID, VERSION_ID, BCRYPT_FINGERPRINT, KDF_SALT, KDF_ITERATIONS, VERIFIER_CIPHERTEXT)
                VALUES (?, ?, ?, ?, ?, ?)
                """, userId, version, fingerprint, salt, iterations, verifierCiphertext);
    }

    public String lockSessionSalt(long sessionId, String userId) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT SESSION_SALT, SESSION_STATUS, EXPIRES_AT, ABSOLUTE_EXPIRES_AT
                FROM USER_SESSION WHERE SESSION_ID = ? AND USER_ID = ? FOR UPDATE
                """, sessionId, userId);
        java.time.Instant now = java.time.Instant.now();
        if (!"ACTIVE".equals(row.get("SESSION_STATUS"))
                || !((Timestamp) row.get("EXPIRES_AT")).toInstant().isAfter(now)
                || !((Timestamp) row.get("ABSOLUTE_EXPIRES_AT")).toInstant().isAfter(now)) return null;
        return (String) row.get("SESSION_SALT");
    }

    public void issue(long confirmId, String id, String version, String sessionSaltHash,
                      String authMessage, String expectedClientHash, Timestamp expiresAt) {
        // The caller holds the confirmation lock, including for replacement.
        jdbc.update("DELETE FROM PIN_CHALLENGE WHERE CONFIRM_ID = ?", confirmId);
        jdbc.update("""
                INSERT INTO PIN_CHALLENGE
                    (CONFIRM_ID, CHALLENGE_ID, CREDENTIAL_VERSION, SESSION_SALT_HASH, AUTH_MESSAGE, EXPECTED_CLIENT_HASH, EXPIRES_AT)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, confirmId, id, version, sessionSaltHash, authMessage, expectedClientHash, expiresAt);
    }

    public Map<String, Object> challenge(long confirmId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM PIN_CHALLENGE WHERE CONFIRM_ID = ? FOR UPDATE", confirmId);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    public boolean consume(long confirmId, String id, String nextSaltHash) {
        return jdbc.update("""
                UPDATE PIN_CHALLENGE SET USED_FLAG = 'Y', SESSION_SALT_HASH = ?, EXPECTED_CLIENT_HASH = NULL
                WHERE CONFIRM_ID = ? AND CHALLENGE_ID = ? AND USED_FLAG = 'N'
                """, nextSaltHash, confirmId, id) == 1;
    }

    public boolean rotateSessionSalt(long sessionId, String userId, String nextSalt) {
        return jdbc.update("""
                UPDATE USER_SESSION SET SESSION_SALT = ?
                WHERE SESSION_ID = ? AND USER_ID = ? AND SESSION_STATUS = 'ACTIVE'
                  AND EXPIRES_AT > SYSTIMESTAMP AND ABSOLUTE_EXPIRES_AT > SYSTIMESTAMP
                """, nextSalt, sessionId, userId) == 1;
    }

    public boolean markVerified(long confirmId, String version, String authMessage) {
        return jdbc.update("""
                UPDATE PIN_CHALLENGE SET VERIFIED_AT=SYSTIMESTAMP
                WHERE CONFIRM_ID=? AND CREDENTIAL_VERSION=? AND AUTH_MESSAGE=?
                AND USED_FLAG='Y' AND VERIFIED_AT IS NULL AND EXPIRES_AT>SYSTIMESTAMP
                """, confirmId, version, authMessage) == 1;
    }

    public int recentFailures(String userId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM PIN_CONFIRM_FAILURE
                WHERE USER_ID = ? AND OCCURRED_AT > CAST(SYSTIMESTAMP AS TIMESTAMP) - INTERVAL '10' MINUTE
                """, Integer.class, userId);
        return count == null ? 0 : count;
    }

    public void recordFailure(String userId) {
        jdbc.update("""
                DELETE FROM PIN_CONFIRM_FAILURE
                WHERE USER_ID = ? AND OCCURRED_AT <= CAST(SYSTIMESTAMP AS TIMESTAMP) - INTERVAL '10' MINUTE
                """, userId);
        jdbc.update("INSERT INTO PIN_CONFIRM_FAILURE (USER_ID) VALUES (?)", userId);
    }
}
