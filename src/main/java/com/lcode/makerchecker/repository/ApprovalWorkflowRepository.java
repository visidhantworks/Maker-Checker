
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ApprovalWorkflowRepository {

    private final JdbcTemplate jdbcTemplate;

    public ApprovalWorkflowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void approveRequest(
            long sessionId,
            long authId,
            String idempotencyKey) {

        if (sessionId <= 0
                || authId <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid approval procedure arguments");
        }

        jdbcTemplate.execute(
                (ConnectionCallback<Void>) connection -> {
                    try (var statement = connection.prepareCall(
                            "{ call MC_WORKFLOW_PKG.APPROVE_REQUEST(?, ?, ?) }")) {

                        statement.setLong(1, sessionId);
                        statement.setLong(2, authId);
                        statement.setString(3, idempotencyKey);

                        statement.execute();
                        return null;
                    }
                });
    }
}
