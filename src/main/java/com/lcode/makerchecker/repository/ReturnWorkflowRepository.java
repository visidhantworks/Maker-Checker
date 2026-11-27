
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.validation.DecisionRemarks;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReturnWorkflowRepository {

    private final JdbcTemplate jdbcTemplate;

    public ReturnWorkflowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Executes the authoritative Oracle Return workflow.
     *
     * The caller must have an active Spring transaction and an
     * established MC_TRUSTED_CTX.
     */
    public void returnRequest(
            long sessionId,
            long authId,
            String remarks,
            String idempotencyKey) {

        if (sessionId <= 0
                || authId <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid Return workflow arguments");
        }

        String normalizedRemarks = DecisionRemarks.normalize(remarks);
        jdbcTemplate.execute(
                (ConnectionCallback<Void>) connection -> {
                    try (var statement = connection.prepareCall(
                            "{ call MC_WORKFLOW_PKG.RETURN_REQUEST(?, ?, ?, ?) }")) {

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
