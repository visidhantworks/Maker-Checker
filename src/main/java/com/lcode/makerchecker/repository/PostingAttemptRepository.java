
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class PostingAttemptRepository {

    private final JdbcTemplate jdbcTemplate;

    public PostingAttemptRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String,Object> findAttempt(long attemptId) {
        return jdbcTemplate.queryForMap("SELECT * FROM POSTING_ATTEMPT WHERE POSTING_ATTEMPT_ID=?",attemptId);
    }

    public Optional<Map<String,Object>> latest(long authId) {
        return jdbcTemplate.queryForList("SELECT * FROM POSTING_ATTEMPT WHERE AUTH_ID=? ORDER BY ATTEMPT_NO DESC FETCH FIRST 1 ROW ONLY",authId).stream().findFirst();
    }

    public boolean claimOperation(long attemptId,String token,int seconds) {
        return jdbcTemplate.update("""
                UPDATE POSTING_ATTEMPT SET OPERATION_TOKEN=?,OPERATION_EXPIRES_AT=SYS_EXTRACT_UTC(SYSTIMESTAMP)+NUMTODSINTERVAL(?,'SECOND')
                WHERE POSTING_ATTEMPT_ID=? AND POSTING_STATUS='PENDING'
                AND (OPERATION_TOKEN IS NULL OR OPERATION_EXPIRES_AT<=SYS_EXTRACT_UTC(SYSTIMESTAMP))
                """,token,seconds,attemptId)==1;
    }

    public void releaseOperation(long attemptId,String token) {
        jdbcTemplate.update("""
                UPDATE POSTING_ATTEMPT SET OPERATION_TOKEN=NULL,OPERATION_EXPIRES_AT=NULL
                WHERE POSTING_ATTEMPT_ID=? AND OPERATION_TOKEN=?
                """,attemptId,token);
    }

    public Optional<Map<String, Object>> findSuccessfulByAuthorizationId(long authId) {
        return jdbcTemplate.queryForList("""
                SELECT POSTING_ATTEMPT_ID, POSTING_STATUS FROM POSTING_ATTEMPT
                WHERE AUTH_ID=? AND POSTING_STATUS='SUCCESS' ORDER BY ATTEMPT_NO
                FETCH FIRST 1 ROW ONLY
                """, authId).stream().findFirst();
    }

    /**
     * Finds an attempt using its unique idempotency key.
     */
    public Optional<Map<String, Object>> findByIdempotencyKey(
            String idempotencyKey) {

        validateIdempotencyKey(idempotencyKey);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT
                    POSTING_ATTEMPT_ID,
                    AUTH_ID,
                    ATTEMPT_NO,
                    IDEMPOTENCY_KEY,
                    RETRY_OF_ATTEMPT_ID,
                    POSTING_STATUS,
                    CBS_REFERENCE,
                    ERROR_CODE,
                    ERROR_MESSAGE,
                    STARTED_AT,
                    COMPLETED_AT
                FROM POSTING_ATTEMPT
                WHERE IDEMPOTENCY_KEY = ?
                """, idempotencyKey);

        return rows.stream().findFirst();
    }

    /**
     * Locks an authorization row for the duration of the current transaction.
     *
     * Only approved authorizations may enter the posting workflow.
     * Call this inside a Spring-managed transaction.
     */
    public void lockApprovedAuthorization(long authId) {

        if (authId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT AUTH_ID, AUTH_STATUS
                FROM CORPAUTH
                WHERE AUTH_ID = ?
                FOR UPDATE NOWAIT
                """, authId);

        if (rows.isEmpty()) {
            throw new IllegalArgumentException(
                    "Authorization was not found");
        }

        String status = String.valueOf(
                rows.get(0).get("AUTH_STATUS")).trim();

        if (!"A".equals(status)) {
            throw new IllegalStateException(
                    "Only approved authorizations can be posted");
        }
    }

    public void lockApprovedAuthorizationForCompletion(long authId) {
        if (authId <= 0) throw new IllegalArgumentException("Authorization ID must be positive");
        // A confirmed CBS result must survive another worker's brief intent transaction.
        var rows = jdbcTemplate.queryForList("""
                SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=? FOR UPDATE WAIT 5
                """, String.class, authId);
        if (rows.isEmpty()) throw new IllegalArgumentException("Authorization was not found");
        if (!"A".equals(rows.getFirst())) throw new IllegalStateException("Only approved authorizations can be posted");
    }

    /**
     * Returns the next attempt number for an authorization.
     *
     * IMPORTANT:
     * The caller must first call lockApprovedAuthorization(authId)
     * in the same active transaction. The authorization row lock
     * serializes attempt-number allocation for that authorization.
     * 
     */

    public int getNextAttemptNumber(long authId) {

        if (authId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        Integer nextAttempt = jdbcTemplate.queryForObject("""
                SELECT NVL(MAX(ATTEMPT_NO), 0) + 1
                FROM POSTING_ATTEMPT
                WHERE AUTH_ID = ?
                """, Integer.class, authId);

        if (nextAttempt == null || nextAttempt < 1) {
            throw new IllegalStateException(
                    "Could not determine the next posting attempt number");
        }

        return nextAttempt;
    }

    /**
     * Inserts a PENDING attempt and returns its generated database ID.
     *
     * The caller must manage the transaction.
     */
    public long createPendingAttempt(
            long authId,
            int attemptNo,
            String idempotencyKey) {
        return createPendingAttempt(authId,attemptNo,idempotencyKey,null);
    }

    public long createPendingAttempt(long authId,int attemptNo,String idempotencyKey,Long retryOf) {

        if (authId <= 0 || attemptNo < 1) {
            throw new IllegalArgumentException(
                    "Invalid authorization ID or attempt number");
        }

        validateIdempotencyKey(idempotencyKey);

        Long attemptId = jdbcTemplate.execute(
                (ConnectionCallback<Long>) connection -> {

                    try (var statement = connection.prepareCall("""
                            BEGIN
                                INSERT INTO POSTING_ATTEMPT (
                                    AUTH_ID,
                                    ATTEMPT_NO,
                                    IDEMPOTENCY_KEY,
                                    POSTING_STATUS,
                                    STARTED_AT,
                                    RETRY_OF_ATTEMPT_ID
                                )
                                VALUES (?, ?, ?, 'PENDING', SYSTIMESTAMP, ?)
                                RETURNING POSTING_ATTEMPT_ID INTO ?;
                            END;
                            """)) {

                        statement.setLong(1, authId);
                        statement.setInt(2, attemptNo);
                        statement.setString(3, idempotencyKey);
                        if (retryOf==null) statement.setNull(4,Types.NUMERIC); else statement.setLong(4,retryOf);
                        statement.registerOutParameter(5, Types.NUMERIC);

                        statement.execute();

                        long generatedId = statement.getLong(5);

                        if (statement.wasNull() || generatedId <= 0) {
                            throw new IllegalStateException(
                                    "Database did not return a posting attempt ID");
                        }

                        return generatedId;
                    }
                });

        if (attemptId == null || attemptId <= 0) {
            throw new IllegalStateException(
                    "Failed to create posting attempt");
        }

        return attemptId;
    }

    /**
     * Returns all posting attempts for an authorization.
     */
    public List<Map<String, Object>> findByAuthorizationId(
            long authId) {

        if (authId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        return jdbcTemplate.queryForList("""
                SELECT
                    POSTING_ATTEMPT_ID,
                    AUTH_ID,
                    ATTEMPT_NO,
                    IDEMPOTENCY_KEY,
                    POSTING_STATUS,
                    CBS_REFERENCE,
                    ERROR_CODE,
                    ERROR_MESSAGE,
                    STARTED_AT,
                    COMPLETED_AT
                FROM POSTING_ATTEMPT
                WHERE AUTH_ID = ?
                ORDER BY ATTEMPT_NO DESC
                """, authId);
    }

    /**
     * Marks a pending attempt as successfully posted.
     */
    public void markSucceeded(
            long postingAttemptId,
            String cbsReference) {

        if (postingAttemptId <= 0) {
            throw new IllegalArgumentException(
                    "Posting attempt ID must be positive");
        }

        if (cbsReference == null
                || cbsReference.isBlank()
                || cbsReference.length() > 100) {
            throw new IllegalArgumentException(
                    "Invalid CBS reference");
        }

        int updated = jdbcTemplate.update("""
                UPDATE POSTING_ATTEMPT
                SET POSTING_STATUS = 'SUCCESS',
                    CBS_REFERENCE = ?,
                    ERROR_CODE = NULL,
                    ERROR_MESSAGE = NULL,
                    COMPLETED_AT = SYSTIMESTAMP
                WHERE POSTING_ATTEMPT_ID = ?
                  AND POSTING_STATUS = 'PENDING'
                """, cbsReference.trim(), postingAttemptId);

        if (updated != 1) {
            throw new IllegalStateException(
                    "Posting attempt was not pending or does not exist");
        }
    }

    /**
     * Records a failed posting attempt.
     *
     * This changes only the attempt record. It does not change CORPAUTH.
     */
    public void markFailed(
            long postingAttemptId,
            String errorCode,
            String errorMessage) {

        if (postingAttemptId <= 0) {
            throw new IllegalArgumentException(
                    "Posting attempt ID must be positive");
        }

        if (errorCode != null && errorCode.length() > 50) {
            throw new IllegalArgumentException(
                    "Error code exceeds 50 characters");
        }

        if (errorMessage != null && errorMessage.length() > 500) {
            throw new IllegalArgumentException(
                    "Error message exceeds 500 characters");
        }

        int updated = jdbcTemplate.update("""
                UPDATE POSTING_ATTEMPT
                SET POSTING_STATUS = 'FAILED',
                    ERROR_CODE = ?,
                    ERROR_MESSAGE = ?,
                    COMPLETED_AT = SYSTIMESTAMP
                WHERE POSTING_ATTEMPT_ID = ?
                  AND POSTING_STATUS = 'PENDING'
                """, errorCode, errorMessage, postingAttemptId);

        if (updated != 1) {
            throw new IllegalStateException(
                    "Posting attempt was not pending or does not exist");
        }
    }

    private void validateIdempotencyKey(String idempotencyKey) {

        if (idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException(
                    "Invalid posting idempotency key");
        }
    }

    /**
     * Finds an unresolved posting attempt for an authorization.
     */
    public Optional<Map<String, Object>> findPendingByAuthorizationId(
            long authId) {

        if (authId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT
                    POSTING_ATTEMPT_ID,
                    AUTH_ID,
                    ATTEMPT_NO,
                    IDEMPOTENCY_KEY,
                    POSTING_STATUS,
                    CBS_REFERENCE,
                    ERROR_CODE,
                    ERROR_MESSAGE,
                    STARTED_AT,
                    COMPLETED_AT
                FROM POSTING_ATTEMPT
                WHERE AUTH_ID = ?
                AND POSTING_STATUS = 'PENDING'
                ORDER BY ATTEMPT_NO DESC
                FETCH FIRST 1 ROW ONLY
                """, authId);

        return rows.stream().findFirst();
    }

}
