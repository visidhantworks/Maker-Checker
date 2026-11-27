package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SubmitRequestRepository {

    private final JdbcTemplate jdbcTemplate;

    public SubmitRequestRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isAutoAuthorisationAllowed(String makerId, long ruleId) {
        Integer allowed = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM APP_USER U CROSS JOIN APPROVAL_RULE R
                WHERE U.USER_ID=? AND U.USER_STATUS='A' AND U.AUTO_AUTH_FLAG='Y'
                AND R.RULE_ID=? AND R.ACTIVE_FLAG='Y' AND R.AUTO_AUTH_ALLOWED='Y'
                """, Integer.class, makerId, ruleId);
        return allowed != null && allowed == 1;
    }

    public void autoAuthorise(long authId, long confirmationId) {
        int bound = jdbcTemplate.update("""
                UPDATE CONFIRM_REQUEST SET RESULT_AUTH_ID=?
                WHERE CONFIRM_ID=? AND CURRENT_STAGE=2 AND REQUEST_STATUS='IN_PROGRESS'
                AND RESULT_AUTH_ID IS NULL AND ACTION_CODE='SUBMIT'
                AND USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                AND SESSION_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','SESSION_ID'))
                """, authId, confirmationId);
        if (bound != 1) throw new SecurityException("Auto-authorisation requires the current verified confirmation");
        jdbcTemplate.update("BEGIN MC_AUTO_AUTH_PKG.AUTHORISE(?,?); END;", authId, confirmationId);
    }

    public boolean isServiceActiveAndRequiresAuthorization(
            long serviceId
    ) {
        String sql = """
                SELECT COUNT(*)
                FROM SERVICES
                WHERE SERVICE_ID = ?
                  AND ACTIVE_FLAG = 'Y'
                  AND AUTH_REQUIRED = 'Y'
                """;

        Integer count = jdbcTemplate.queryForObject(
                sql, Integer.class, serviceId
        );

        return count != null && count == 1;
    }

    public boolean isAccountActiveAndBelongsToEntity(
            long accountId,
            long entityId
    ) {
        String sql = """
                SELECT COUNT(*)
                FROM CORPORATE_ACCOUNT
                WHERE ACCOUNT_ID = ?
                  AND ENTITY_ID = ?
                  AND ACTIVE_FLAG = 'Y'
                """;

        Integer count = jdbcTemplate.queryForObject(
                sql, Integer.class, accountId, entityId
        );

        return count != null && count == 1;
    }

    public boolean makerHasAccountPermission(
            String userId,
            long accountId
    ) {
        String sql = """
                SELECT COUNT(*)
                FROM USER_ACCOUNT_ROLE uar
                JOIN WORKFLOW_ROLE wr
                  ON wr.ROLE_ID = uar.ROLE_ID
                WHERE uar.USER_ID = ?
                  AND uar.ACCOUNT_ID = ?
                  AND uar.ACTIVE_FLAG = 'Y'
                  AND wr.ROLE_CODE IN ('M', 'MC')
                """;

        Integer count = jdbcTemplate.queryForObject(
                sql, Integer.class, userId, accountId
        );

        return count != null && count > 0;
    }
    public java.util.List<java.util.Map<String, Object>> findActiveApprovalRules(long serviceId) {
    String sql = """
            SELECT RULE_ID, RULE_TYPE, MIN_APPROVERS
            FROM APPROVAL_RULE
            WHERE SERVICE_ID = ?
              AND ACTIVE_FLAG = 'Y'
            ORDER BY RULE_ID
            """;

    return jdbcTemplate.queryForList(sql, serviceId);
    }

    public java.util.List<java.util.Map<String, Object>> findMatchingSlabs(
            long ruleId,
            long accountId,
            java.math.BigDecimal amount
    ) {
        String sql = """
                SELECT SLAB_ID, RULE_ID, ACCOUNT_ID, MIN_AMOUNT, MAX_AMOUNT
                FROM APPROVAL_RULE_SLAB
                WHERE RULE_ID = ?
                AND ACCOUNT_ID = ?
                AND ACTIVE_FLAG = 'Y'
                AND MIN_AMOUNT <= ?
                AND (MAX_AMOUNT IS NULL OR ? <= MAX_AMOUNT)
                ORDER BY MIN_AMOUNT
                """;

        return jdbcTemplate.queryForList(
                sql, ruleId, accountId, amount, amount
        );
    }
    public java.util.List<java.util.Map<String, Object>> findApprovalStages(long ruleId) {
    String sql = """
            SELECT STAGE_ID, RULE_ID, STAGE_ORDER,
                   REQUIRED_ROLE, REQUIRED_COUNT
            FROM APPROVAL_RULE_STAGE
            WHERE RULE_ID = ?
            ORDER BY STAGE_ORDER
            """;

    return jdbcTemplate.queryForList(sql, ruleId);
        }

        public java.util.List<String> findEligibleCheckers(long accountId,long entityId,String requiredRole,String makerId) {

        String sql = """
                SELECT au.USER_ID
                FROM APP_USER au
                WHERE au.USER_STATUS = 'A'
                AND au.USER_ID <> ?
                AND EXISTS (
                        SELECT 1
                        FROM USER_ENTITY ue
                        WHERE ue.USER_ID = au.USER_ID
                        AND ue.ENTITY_ID = ?
                        AND ue.ACTIVE_FLAG = 'Y'
                )
                AND EXISTS (
                        SELECT 1
                        FROM USER_ACCOUNT_ROLE uar
                        JOIN WORKFLOW_ROLE wr
                        ON wr.ROLE_ID = uar.ROLE_ID
                        WHERE uar.USER_ID = au.USER_ID
                        AND uar.ACCOUNT_ID = ?
                        AND uar.ACTIVE_FLAG = 'Y'
                        AND (
                                wr.ROLE_CODE = ?
                                OR (
                                ? IN ('C', 'M')
                                AND wr.ROLE_CODE = 'MC'
                                )
                        )
                )
                ORDER BY au.USER_ID
                """;

        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> rs.getString("USER_ID"),
                makerId,
                entityId,
                accountId,
                requiredRole,
                requiredRole
        );

}

    public long insertPendingAuthorization(
            String makerId,
            long serviceId,
            String businessRef,
            long ruleId,
            long slabId,
            long accountId,
            java.math.BigDecimal amount
    ) {
        String sql = """
                BEGIN
                    INSERT INTO CORPAUTH (
                        CR_BY, SERVICE_ID, BUSINESS_REF, AUTH_STATUS,
                        RULE_SL, DTL_SL, ITER_SL, COMP_STEPS,
                        NXT_STEP, ACCOUNT_ID, AMOUNT
                    )
                    VALUES (
                        ?, ?, ?, 'P', ?, ?, 1, 0, 1, ?, ?
                    )
                    RETURNING AUTH_ID INTO ?;
                END;
                """;

        return jdbcTemplate.execute(
                (java.sql.Connection connection) -> {
                    try (java.sql.CallableStatement statement =
                                 connection.prepareCall(sql)) {
                        statement.setString(1, makerId);
                        statement.setLong(2, serviceId);
                        statement.setString(3, businessRef.trim());
                        statement.setLong(4, ruleId);
                        statement.setLong(5, slabId);
                        statement.setLong(6, accountId);
                        statement.setBigDecimal(7, amount);
                        statement.registerOutParameter(
                                8, java.sql.Types.NUMERIC
                        );

                        statement.execute();
                        return statement.getLong(8);
                    }
                }
        );
    }

    public long insertFirstIteration(long authId) {
        String sql = """
                BEGIN
                    INSERT INTO CORPAUTH_ITERATION (
                        AUTH_ID, ITERATION_NO, ITERATION_STATUS
                    )
                    VALUES (?, 1, 'P')
                    RETURNING ITERATION_ID INTO ?;
                END;
                """;

        return jdbcTemplate.execute(
                (java.sql.Connection connection) -> {
                    try (java.sql.CallableStatement statement =
                                 connection.prepareCall(sql)) {
                        statement.setLong(1, authId);
                        statement.registerOutParameter(
                                2, java.sql.Types.NUMERIC
                        );

                        statement.execute();
                        return statement.getLong(2);
                    }
                }
        );
    }

    public void insertCheckerQueueEntry(
            long iterationId,
            String checkerId,
            int stageOrder
    ) {
        String sql = """
                INSERT INTO CORPAUTHQ (
                    ITERATION_ID,
                    CHECKER_ID,
                    STAGE_ORDER,
                    QUEUE_STATUS
                )
                VALUES (?, ?, ?, 'P')
                """;

        jdbcTemplate.update(
                sql,
                iterationId,
                checkerId,
                stageOrder
        );
    }
    public void insertSubmissionNotification(long authId,String checkerId) {
    String sql = """
            INSERT INTO NOTIFICATION (
                AUTH_ID,
                RECIPIENT_ID,
                EVENT_TYPE,
                DELIVERY_STATUS,
                CHANNEL
            )
            VALUES (?, ?, 'SUBMISSION_PENDING', 'PENDING', 'IN_APP')
            """;

    jdbcTemplate.update(
            sql,
            authId,
            checkerId
    );
}

}
