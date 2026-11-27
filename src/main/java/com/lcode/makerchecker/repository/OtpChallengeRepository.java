package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Calendar;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;

@Repository
public class OtpChallengeRepository {

    private final JdbcTemplate jdbcTemplate;

    public OtpChallengeRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * OTP_CHALLENGE timestamp columns are stored as UTC wall-clock timestamps.
     * Use a UTC Calendar when reading them so JDBC does not interpret them
     * using the JVM's local timezone.
     */
    private final RowMapper<OtpChallenge> rowMapper = (rs, rowNum) -> {
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));

        return new OtpChallenge(
                rs.getLong("OTP_CHALLENGE_ID"),
                rs.getLong("SESSION_ID"),
                rs.getString("USER_ID"),
                rs.getLong("SERVICE_ID"),
                rs.getString("REQUEST_KEY"),
                rs.getString("ACTION_CODE"),
                rs.getString("OTP_HASH"),
                rs.getTimestamp("EXPIRES_AT", utc),
                rs.getInt("ATTEMPT_COUNT"),
                rs.getInt("REGEN_COUNT"),
                rs.getTimestamp("USED_AT", utc),
                rs.getTimestamp("CREATED_AT", utc),
                rs.getTimestamp("LAST_ISSUED_AT", utc),
                rs.getInt("IS_EXPIRED") == 1
        );
    };

    /**
     * Returns the current UTC time as a TIMESTAMP without timezone information.
     * This matches the UTC wall-clock convention used by the table columns.
     */
     
    public int insert(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode,
            String otpHash,
            int ttlSeconds
    ) {
        String sql = """
                INSERT INTO OTP_CHALLENGE (
                    SESSION_ID,
                    USER_ID,
                    SERVICE_ID,
                    REQUEST_KEY,
                    ACTION_CODE,
                    OTP_HASH,
                    EXPIRES_AT,
                    ATTEMPT_COUNT,
                    REGEN_COUNT,
                    CREATED_AT,
                    LAST_ISSUED_AT
                )
                VALUES (
                    ?, ?, ?, ?, ?, ?,
                    CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                        + NUMTODSINTERVAL(?, 'SECOND'),
                    0, 0,
                    CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP),
                    CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                )
                """;

        return jdbcTemplate.update(
                sql,
                sessionId,
                userId,
                serviceId,
                requestKey,
                actionCode,
                otpHash,
                ttlSeconds
        );
    }

    public Optional<OtpChallenge> findActiveForUpdate(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        String sql = """
                SELECT OTP_CHALLENGE_ID,
                       SESSION_ID,
                       USER_ID,
                       SERVICE_ID,
                       REQUEST_KEY,
                       ACTION_CODE,
                       OTP_HASH,
                       EXPIRES_AT,
                       CASE
                           WHEN EXPIRES_AT <=
                               CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                           THEN 1
                           ELSE 0
                       END AS IS_EXPIRED,
                       ATTEMPT_COUNT,
                       REGEN_COUNT,
                       USED_AT,
                       CREATED_AT,
                       LAST_ISSUED_AT
                FROM OTP_CHALLENGE
                WHERE SESSION_ID = ?
                    AND USER_ID = ?
                    AND SERVICE_ID = ?
                    AND REQUEST_KEY = ?
                    AND ACTION_CODE = ?
                    AND USED_AT IS NULL
                    AND EXPIRES_AT >
                        CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                FOR UPDATE
                """;

        List<OtpChallenge> challenges = jdbcTemplate.query(
                sql,
                rowMapper,
                sessionId,
                userId,
                serviceId,
                requestKey,
                actionCode
        );

        if (challenges.isEmpty()) {
            return Optional.empty();
        }

        if (challenges.size() > 1) {
            throw new IllegalStateException(
                    "Multiple active OTP challenges exist for the same binding"
            );
        }

        return Optional.of(challenges.get(0));
    }

    public int incrementAttempt(long challengeId, int maxAttempts) {
        String sql = """
                UPDATE OTP_CHALLENGE
                SET ATTEMPT_COUNT = ATTEMPT_COUNT + 1,
                    USED_AT = CASE
                        WHEN ATTEMPT_COUNT + 1 >= ?
                        THEN CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                        ELSE USED_AT
                    END
                WHERE OTP_CHALLENGE_ID = ?
                  AND USED_AT IS NULL
                  AND EXPIRES_AT >
                      CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                  AND ATTEMPT_COUNT < ?
                """;

        return jdbcTemplate.update(
                sql,
                maxAttempts,
                challengeId,
                maxAttempts
        );
    }

    public int markUsed(long challengeId) {
        String sql = """
                UPDATE OTP_CHALLENGE
                SET USED_AT =
                    CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                WHERE OTP_CHALLENGE_ID = ?
                  AND USED_AT IS NULL
                  AND EXPIRES_AT >
                      CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                """;

        return jdbcTemplate.update(sql, challengeId);
    }

    public int regenerate(
            long challengeId,
            String newOtpHash,
            int ttlSeconds,
            int maxRegenerations
    ) {
        String sql = """
                UPDATE OTP_CHALLENGE
                SET OTP_HASH = ?,
                    EXPIRES_AT =
                        CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                        + NUMTODSINTERVAL(?, 'SECOND'),
                    REGEN_COUNT = REGEN_COUNT + 1,
                    ATTEMPT_COUNT = 0,
                    LAST_ISSUED_AT =
                        CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                WHERE OTP_CHALLENGE_ID = ?
                  AND USED_AT IS NULL
                  AND EXPIRES_AT >
                      CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                  AND REGEN_COUNT < ?
                """;

        return jdbcTemplate.update(
                sql,
                newOtpHash,
                ttlSeconds,
                challengeId,
                maxRegenerations
        );
    }

    public record OtpChallenge(
            long challengeId,
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode,
            String otpHash,
            Timestamp expiresAt,
            int attemptCount,
            int regenerationCount,
            Timestamp usedAt,
            Timestamp createdAt,
            Timestamp lastIssuedAt,
            boolean expired
    ) {
    }
}