
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;

@Repository
public class ResubmitWorkflowRepository {

    private final JdbcTemplate jdbcTemplate;

    public ResubmitWorkflowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Executes the authoritative Oracle resubmit workflow.
     * Caller must have an active transaction and trusted context.
     */
    public void resubmitRequest(
            long sessionId,
            long authId,
            String businessRef,
            BigDecimal amount,
            String idempotencyKey) {

        if (sessionId <= 0
                || authId <= 0
                || amount == null
                || amount.signum() < 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid Resubmit workflow arguments");
        }

        jdbcTemplate.execute(
                (ConnectionCallback<Void>) connection -> {
                    try (var statement = connection.prepareCall(
                            "{ call MC_WORKFLOW_PKG.RESUBMIT_REQUEST(?, ?, ?, ?, ?) }")) {

                        statement.setLong(1, sessionId);
                        statement.setLong(2, authId);

                        if (businessRef == null || businessRef.isBlank()) {
                            statement.setNull(
                                    3,
                                    java.sql.Types.VARCHAR);
                        } else {
                            statement.setString(3, businessRef.trim());
                        }

                        statement.setBigDecimal(4, amount);
                        statement.setString(5, idempotencyKey);

                        statement.execute();
                        return null;
                    }
                });
    }
}
