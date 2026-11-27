
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class CheckerQueueRepository {

    private final JdbcTemplate jdbcTemplate;

    public CheckerQueueRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean hasCheckerRole() {
        String sql = """
                SELECT COUNT(*)
                FROM USER_ACCOUNT_ROLE uar
                JOIN WORKFLOW_ROLE wr
                  ON wr.ROLE_ID = uar.ROLE_ID
                JOIN CORPORATE_ACCOUNT ca
                  ON ca.ACCOUNT_ID = uar.ACCOUNT_ID
                WHERE uar.USER_ID =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND uar.ACTIVE_FLAG = 'Y'
                  AND wr.ROLE_CODE IN ('C', 'MC')
                  AND ca.ACTIVE_FLAG = 'Y'
                  AND ca.ENTITY_ID =
                      TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID'))
                """;

        Integer count = jdbcTemplate.queryForObject(sql, Integer.class);

        return count != null && count > 0;
    }

    public List<Map<String, Object>> findPendingQueue() {
        return jdbcTemplate.queryForList("""
                SELECT
                    q.QUEUE_ID,
                    q.ITERATION_ID,
                    i.AUTH_ID,
                    i.ITERATION_NO,
                    i.ITERATION_STATUS,
                    q.STAGE_ORDER,
                    q.QUEUE_STATUS,
                    q.ASSIGNED_AT
                FROM CORPAUTHQ q
                JOIN CORPAUTH_ITERATION i
                  ON i.ITERATION_ID = q.ITERATION_ID
                JOIN CORPAUTH a ON a.AUTH_ID = i.AUTH_ID
                JOIN CORPORATE_ACCOUNT acct ON acct.ACCOUNT_ID = a.ACCOUNT_ID
                JOIN CORPORATE_ENTITY ent ON ent.ENTITY_ID = acct.ENTITY_ID
                WHERE q.CHECKER_ID =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND q.QUEUE_STATUS = 'P'
                  AND a.AUTH_STATUS='P' AND i.ITERATION_NO=a.ITER_SL
                  AND (q.STAGE_ORDER=a.NXT_STEP OR EXISTS (SELECT 1 FROM MC_ITERATION_STAGE s
                      WHERE s.ITERATION_ID=i.ITERATION_ID AND s.STAGE_ORDER=q.STAGE_ORDER AND s.ORDERED_FLAG='N'))
                  AND acct.ACTIVE_FLAG = 'Y'
                  AND ent.ACTIVE_FLAG = 'Y'
                  AND ent.ENTITY_ID = TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID'))
                  AND ent.CUSTOMER_CODE = SYS_CONTEXT('MC_TRUSTED_CTX', 'CUSTOMER_CODE')
                  AND EXISTS (
                      SELECT 1
                      FROM USER_ACCOUNT_ROLE uar
                      JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                      WHERE uar.USER_ID = q.CHECKER_ID
                        AND uar.ACCOUNT_ID = acct.ACCOUNT_ID
                        AND uar.ACTIVE_FLAG = 'Y'
                        AND wr.ROLE_CODE IN ('C', 'MC')
                  )
                ORDER BY q.ASSIGNED_AT ASC, q.QUEUE_ID ASC
                """);
    }
}
