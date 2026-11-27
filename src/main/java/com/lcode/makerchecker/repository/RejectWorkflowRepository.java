
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.validation.DecisionRemarks;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RejectWorkflowRepository {

    private final JdbcTemplate jdbcTemplate;

    public RejectWorkflowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Executes the authoritative Oracle Reject workflow.
     *
     * The caller must have an active Spring transaction and an
     * established MC_TRUSTED_CTX.
     */
    public void rejectRequest(
            long sessionId,
            long authId,
            String remarks,
            String idempotencyKey) {

        if (sessionId <= 0
                || authId <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()) {

            throw new IllegalArgumentException(
                    "Invalid Reject workflow arguments");
        }

        String normalizedRemarks = DecisionRemarks.normalize(remarks);
        jdbcTemplate.execute(
                (ConnectionCallback<Void>) connection -> {
                    try (var statement = connection.prepareCall(
                            "{ call MC_WORKFLOW_PKG.REJECT_REQUEST(?, ?, ?, ?) }")) {

                        statement.setLong(1, sessionId);
                        statement.setLong(2, authId);
                        statement.setString(3, normalizedRemarks);
                        statement.setString(4, idempotencyKey);

                        statement.execute();
                        return null;
                    }
                });
    }
}
