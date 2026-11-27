
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class TpinVerificationRepository {

    private final int maxFailedAttempts;

    private final JdbcTemplate jdbcTemplate;

    public TpinVerificationRepository(JdbcTemplate jdbcTemplate,
            @org.springframework.beans.factory.annotation.Value("${makerchecker.security.pin-max-failed-attempts:5}") int maxFailedAttempts) {
        if (maxFailedAttempts < 1 || maxFailedAttempts > 5) {
            throw new IllegalArgumentException("PIN lock threshold must be between 1 and 5");
        }
        this.maxFailedAttempts = maxFailedAttempts;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Locks the user row for the duration of the verification transaction.
     */
    public Map<String, Object> findUserForVerification(String userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT USER_ID, USER_STATUS, TPIN_HASH, FAILED_TPIN_ATTEMPTS
                FROM APP_USER
                WHERE USER_ID = ?
                FOR UPDATE
                """, userId);

        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    /**
     * Confirms that the supplied session belongs to this user and is active.
     * The Oracle END_SESSION procedure will separately validate its token.
     */
    public boolean isActiveSessionForUser(long sessionId, String userId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM USER_SESSION
                WHERE SESSION_ID = ?
                  AND USER_ID = ?
                  AND SESSION_STATUS = 'ACTIVE'
                """, Integer.class, sessionId, userId);

        return count != null && count == 1;
    }

    public int incrementFailedAttempts(String userId) {
        return jdbcTemplate.update("""
                UPDATE APP_USER
                SET FAILED_TPIN_ATTEMPTS = FAILED_TPIN_ATTEMPTS + 1
                WHERE USER_ID = ?
                  AND USER_STATUS = 'A'
                  AND FAILED_TPIN_ATTEMPTS < ?
                """, userId, maxFailedAttempts);
    }

    /**
     * Locks the user when the threshold is reached.
     */
    public int lockUser(String userId) {
        return jdbcTemplate.update("""
                UPDATE APP_USER
                SET USER_STATUS = 'L',
                    FAILED_TPIN_ATTEMPTS = ?
                WHERE USER_ID = ?
                  AND USER_STATUS = 'A'
                  AND FAILED_TPIN_ATTEMPTS >= ?
                """, maxFailedAttempts, userId, maxFailedAttempts);
    }

    public int resetFailedAttempts(String userId) {
        return jdbcTemplate.update("""
                UPDATE APP_USER
                SET FAILED_TPIN_ATTEMPTS = 0
                WHERE USER_ID = ?
                  AND USER_STATUS = 'A'
                """, userId);
    }

    public int maxFailedAttempts() {
        return maxFailedAttempts;
    }
}
