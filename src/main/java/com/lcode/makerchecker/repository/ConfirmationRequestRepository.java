
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Map;

@Repository
public class ConfirmationRequestRepository {

    private final JdbcTemplate jdbcTemplate;

    public ConfirmationRequestRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> findByIdempotencyKey(
            String idempotencyKey) {

        return jdbcTemplate.queryForList("""
                SELECT
                    CONFIRM_ID,
                    SESSION_ID,
                    USER_ID,
                    SERVICE_ID,
                    REQUEST_KEY,
                    ACTION_CODE,
                    CURRENT_STAGE,
                    IDEMPOTENCY_KEY,
                    REQUEST_STATUS,
                    REQUEST_AMOUNT,
                    CREATED_AT,
                    EXPIRES_AT,
                    COMPLETED_AT,
                    RESULT_AUTH_ID,
                    RELATED_AUTH_ID,
                    RELATED_ITERATION_ID,
                    RETURN_REMARKS
                FROM CONFIRM_REQUEST
                WHERE IDEMPOTENCY_KEY = ?
                """, idempotencyKey);
    }

    public List<Map<String, Object>> findForRetry(String idempotencyKey) {
        return jdbcTemplate.queryForList("""
                SELECT CONFIRM_ID,SESSION_ID,USER_ID,SERVICE_ID,REQUEST_KEY,REQUEST_AMOUNT,
                    ACTION_CODE,CURRENT_STAGE,REQUEST_STATUS,EXPIRES_AT,COMPLETED_AT,
                    RESULT_AUTH_ID,RELATED_AUTH_ID,RELATED_ITERATION_ID,RETURN_REMARKS
                FROM CONFIRM_REQUEST WHERE IDEMPOTENCY_KEY=? FOR UPDATE NOWAIT
                """, idempotencyKey);
    }

    /**
     * Locks an existing confirmation row until the current transaction ends.
     * The caller must have an active transaction.
     */
    public List<Map<String, Object>> findByIdempotencyKeyForUpdate(
            String idempotencyKey) {

        return jdbcTemplate.queryForList("""
                SELECT
                    CONFIRM_ID,
                    SESSION_ID,
                    USER_ID,
                    SERVICE_ID,
                    REQUEST_KEY,
                    REQUEST_AMOUNT,
                    ACTION_CODE,
                    CURRENT_STAGE,
                    IDEMPOTENCY_KEY,
                    REQUEST_STATUS,
                    EXPIRES_AT,
                    RELATED_AUTH_ID,
                    RELATED_ITERATION_ID,
                    RETURN_REMARKS
                FROM CONFIRM_REQUEST
                WHERE IDEMPOTENCY_KEY = ?
                FOR UPDATE
                """, idempotencyKey);
    }

public long insertStageZero(
        long sessionId,
        String userId,
        long serviceId,
        String requestKey,
        BigDecimal requestAmount,
        String actionCode,
        String idempotencyKey,
        Timestamp expiresAt) {

    return insertStageZero(
            sessionId, userId, serviceId, requestKey,
            requestAmount, actionCode, idempotencyKey,
            expiresAt, null, null);
}

public long insertStageZero(
        long sessionId,
        String userId,
        long serviceId,
        String requestKey,
        BigDecimal requestAmount,
        String actionCode,
        String idempotencyKey,
        Timestamp expiresAt,
        Long relatedAuthId,
        Long relatedIterationId) {

    return insertStageZero(sessionId, userId, serviceId, requestKey, requestAmount,
            actionCode, idempotencyKey, expiresAt, relatedAuthId, relatedIterationId, null);
}

public long insertStageZero(
        long sessionId, String userId, long serviceId, String requestKey,
        BigDecimal requestAmount, String actionCode, String idempotencyKey,
        Timestamp expiresAt, Long relatedAuthId, Long relatedIterationId, String remarks) {

    if ("APPROVE".equals(actionCode)
            && (relatedAuthId == null || relatedAuthId <= 0
                || relatedIterationId == null || relatedIterationId <= 0)) {
        throw new IllegalArgumentException(
                "Approval confirmations require authorization and iteration IDs");
    }

    Long confirmationId = jdbcTemplate.execute(
            (ConnectionCallback<Long>) connection -> {
                try (var statement = connection.prepareCall("""
                        BEGIN
                            INSERT INTO CONFIRM_REQUEST (
                                SESSION_ID, USER_ID, SERVICE_ID,
                                REQUEST_KEY, REQUEST_AMOUNT, ACTION_CODE,
                                CURRENT_STAGE, IDEMPOTENCY_KEY,
                                REQUEST_STATUS, EXPIRES_AT,
                                RELATED_AUTH_ID, RELATED_ITERATION_ID, RETURN_REMARKS
                            )
                            VALUES (?, ?, ?, ?, ?, ?, 0, ?,
                                    'IN_PROGRESS', ?, ?, ?, ?)
                            RETURNING CONFIRM_ID INTO ?;
                        END;
                        """)) {

                    statement.setLong(1, sessionId);
                    statement.setString(2, userId);
                    statement.setLong(3, serviceId);
                    statement.setString(4, requestKey);
                    statement.setBigDecimal(5, requestAmount);
                    statement.setString(6, actionCode);
                    statement.setString(7, idempotencyKey);
                    statement.setTimestamp(8, expiresAt);

                    if (relatedAuthId == null) {
                        statement.setNull(9, Types.NUMERIC);
                    } else {
                        statement.setLong(9, relatedAuthId);
                    }

                    if (relatedIterationId == null) {
                        statement.setNull(10, Types.NUMERIC);
                    } else {
                        statement.setLong(10, relatedIterationId);
                    }

                    statement.setString(11, remarks);
                    statement.registerOutParameter(12, Types.NUMERIC);
                    statement.execute();
                    return statement.getLong(12);
                }
            });

    if (confirmationId == null) {
        throw new IllegalStateException(
                "Failed to create confirmation request");
    }

    return confirmationId;
}


    public int advanceStage(
            long confirmId,
            int expectedStage,
            int nextStage) {

        if (expectedStage < 0
                || nextStage != expectedStage + 1
                || nextStage > 2) {
            throw new IllegalArgumentException(
                    "Invalid confirmation stage transition");
        }

        return jdbcTemplate.update("""
                UPDATE CONFIRM_REQUEST
                SET CURRENT_STAGE = ?
                WHERE CONFIRM_ID = ?
                  AND CURRENT_STAGE = ?
                  AND REQUEST_STATUS = 'IN_PROGRESS'
                  AND EXPIRES_AT > SYSTIMESTAMP
                """, nextStage, confirmId, expectedStage);
    }

    public int complete(
            long confirmId,
            long authId,
            int expectedStage) {

        if (expectedStage != 2) {
            throw new IllegalArgumentException(
                    "Only Stage 2 can complete a confirmation");
        }

        return jdbcTemplate.update("""
                UPDATE CONFIRM_REQUEST
                SET REQUEST_STATUS = 'COMPLETED',
                    RESULT_AUTH_ID = ?,
                    COMPLETED_AT = SYSTIMESTAMP
                WHERE CONFIRM_ID = ?
                  AND CURRENT_STAGE = 2
                  AND REQUEST_STATUS = 'IN_PROGRESS'
                  AND EXPIRES_AT > SYSTIMESTAMP
                """, authId, confirmId);
    }

    public Map<String, Object> readTrustedIdentity() {
        return jdbcTemplate.queryForMap("""
                SELECT
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID') AS ACTOR_ID,
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID') AS SESSION_ID,
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID') AS ENTITY_ID
                FROM DUAL
                """);
    }

    public Map<String, Object> findByConfirmationIdForUpdate(
            long confirmId) {

        return jdbcTemplate.queryForMap("""
                SELECT
                    CONFIRM_ID,
                    SESSION_ID,
                    USER_ID,
                    SERVICE_ID,
                    REQUEST_KEY,
                    REQUEST_AMOUNT,
                    RETURN_REMARKS,
                    ACTION_CODE,
                    CURRENT_STAGE,
                    IDEMPOTENCY_KEY,
                    REQUEST_STATUS,
                    CREATED_AT,
                    EXPIRES_AT,
                    COMPLETED_AT,
                    RESULT_AUTH_ID,
                    RELATED_AUTH_ID,
                    RELATED_ITERATION_ID
                FROM CONFIRM_REQUEST
                WHERE CONFIRM_ID = ?
                FOR UPDATE
                """, confirmId);
    }

    public long insertReturnStageZero(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            BigDecimal requestAmount,
            String idempotencyKey,
            Timestamp expiresAt,
            long relatedAuthId,
            long relatedIterationId,
            String returnRemarks) {

        String remarks = returnRemarks == null
                ? ""
                : returnRemarks.trim();

        if (sessionId <= 0
                || userId == null || userId.isBlank()
                || serviceId <= 0
                || requestKey == null || requestKey.isBlank()
                || idempotencyKey == null || idempotencyKey.isBlank()
                || expiresAt == null
                || relatedAuthId <= 0
                || relatedIterationId <= 0) {
            throw new IllegalArgumentException(
                    "Invalid Return confirmation fields");
        }

        if (remarks.length() < 10 || remarks.length() > 500) {
            throw new IllegalArgumentException(
                    "Return remarks must be between 10 and 500 characters");
        }

        Long confirmationId = jdbcTemplate.execute(
                (ConnectionCallback<Long>) connection -> {
                    try (var statement = connection.prepareCall("""
                            BEGIN
                                INSERT INTO CONFIRM_REQUEST (
                                    SESSION_ID,
                                    USER_ID,
                                    SERVICE_ID,
                                    REQUEST_KEY,
                                    REQUEST_AMOUNT,
                                    ACTION_CODE,
                                    CURRENT_STAGE,
                                    IDEMPOTENCY_KEY,
                                    REQUEST_STATUS,
                                    EXPIRES_AT,
                                    RELATED_AUTH_ID,
                                    RELATED_ITERATION_ID,
                                    RETURN_REMARKS
                                )
                                VALUES (
                                    ?, ?, ?, ?, ?, 'RETURN', 0, ?,
                                    'IN_PROGRESS', ?, ?, ?, ?
                                )
                                RETURNING CONFIRM_ID INTO ?;
                            END;
                            """)) {

                        statement.setLong(1, sessionId);
                        statement.setString(2, userId);
                        statement.setLong(3, serviceId);
                        statement.setString(4, requestKey);

                        if (requestAmount == null) {
                            statement.setNull(5, Types.NUMERIC);
                        } else {
                            statement.setBigDecimal(5, requestAmount);
                        }

                        statement.setString(6, idempotencyKey);
                        statement.setTimestamp(7, expiresAt);
                        statement.setLong(8, relatedAuthId);
                        statement.setLong(9, relatedIterationId);
                        statement.setString(10, remarks);

                        statement.registerOutParameter(
                                11, Types.NUMERIC);

                        statement.execute();
                        return statement.getLong(11);
                    }
                });

        if (confirmationId == null) {
            throw new IllegalStateException(
                    "Failed to create Return confirmation");
        }

        return confirmationId;
    }

    public long insertRejectStageZero(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            BigDecimal requestAmount,
            String idempotencyKey,
            Timestamp expiresAt,
            long relatedAuthId,
            long relatedIterationId,
            String rejectRemarks) {

        String remarks = rejectRemarks == null
                ? ""
                : rejectRemarks.trim();

        if (sessionId <= 0
                || userId == null || userId.isBlank()
                || serviceId <= 0
                || requestKey == null || requestKey.isBlank()
                || idempotencyKey == null || idempotencyKey.isBlank()
                || expiresAt == null
                || relatedAuthId <= 0
                || relatedIterationId <= 0) {
            throw new IllegalArgumentException(
                    "Invalid Reject confirmation fields");
        }

        if (remarks.length() < 10 || remarks.length() > 500) {
            throw new IllegalArgumentException(
                    "Reject remarks must be between 10 and 500 characters");
        }

        Long confirmationId = jdbcTemplate.execute(
                (ConnectionCallback<Long>) connection -> {
                    try (var statement = connection.prepareCall("""
                            BEGIN
                                INSERT INTO CONFIRM_REQUEST (
                                    SESSION_ID,
                                    USER_ID,
                                    SERVICE_ID,
                                    REQUEST_KEY,
                                    REQUEST_AMOUNT,
                                    ACTION_CODE,
                                    CURRENT_STAGE,
                                    IDEMPOTENCY_KEY,
                                    REQUEST_STATUS,
                                    EXPIRES_AT,
                                    RELATED_AUTH_ID,
                                    RELATED_ITERATION_ID,
                                    RETURN_REMARKS
                                )
                                VALUES (
                                    ?, ?, ?, ?, ?, 'REJECT', 0, ?,
                                    'IN_PROGRESS', ?, ?, ?, ?
                                )
                                RETURNING CONFIRM_ID INTO ?;
                            END;
                            """)) {

                        statement.setLong(1, sessionId);
                        statement.setString(2, userId);
                        statement.setLong(3, serviceId);
                        statement.setString(4, requestKey);

                        if (requestAmount == null) {
                            statement.setNull(5, Types.NUMERIC);
                        } else {
                            statement.setBigDecimal(5, requestAmount);
                        }

                        statement.setString(6, idempotencyKey);
                        statement.setTimestamp(7, expiresAt);
                        statement.setLong(8, relatedAuthId);
                        statement.setLong(9, relatedIterationId);
                        statement.setString(10, remarks);

                        statement.registerOutParameter(11, Types.NUMERIC);
                        statement.execute();

                        return statement.getLong(11);
                    }
                });

        if (confirmationId == null) {
            throw new IllegalStateException(
                    "Failed to create Reject confirmation");
        }

        return confirmationId;
    }

}
