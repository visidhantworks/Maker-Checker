
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.service.CheckerActionUnavailableException;
import com.lcode.makerchecker.service.ScheduledReturnException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class ReturnConfirmationRepository {

    private final JdbcTemplate jdbcTemplate;

    public ReturnConfirmationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Requires an active transaction and an established MC_TRUSTED_CTX.
     *
     * Locks the authorization row and verifies that the trusted checker
     * is assigned to the current pending iteration and stage.
     */
    public Map<String, Object> findActionableAuthorizationForReturn(
            long authId) {

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT
                    ca.AUTH_ID,
                    ca.CR_BY,
                    ca.SERVICE_ID,
                    ca.ACCOUNT_ID,
                    ca.AMOUNT,
                    ca.AUTH_STATUS,
                    ca.ITER_SL,
                    ca.NXT_STEP,
                    CASE WHEN ca.SCHEDULED_AT <= LOCALTIMESTAMP THEN 1 ELSE 0 END AS SCHEDULE_PASSED,
                    i.ITERATION_ID,
                    i.ITERATION_NO,
                    q.QUEUE_ID,
                    q.STAGE_ORDER
                FROM CORPAUTH ca
                JOIN CORPORATE_ACCOUNT acct
                  ON acct.ACCOUNT_ID = ca.ACCOUNT_ID
                JOIN CORPAUTH_ITERATION i
                  ON i.AUTH_ID = ca.AUTH_ID
                 AND i.ITERATION_NO = ca.ITER_SL
                 AND i.ITERATION_STATUS = 'P'
                JOIN CORPAUTHQ q
                  ON q.ITERATION_ID = i.ITERATION_ID
                 AND q.CHECKER_ID =
                     SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                 AND q.QUEUE_STATUS = 'P'
                 AND (q.STAGE_ORDER = ca.NXT_STEP OR EXISTS (SELECT 1 FROM MC_ITERATION_STAGE s
                     WHERE s.ITERATION_ID=i.ITERATION_ID AND s.STAGE_ORDER=q.STAGE_ORDER AND s.ORDERED_FLAG='N'))
                WHERE ca.AUTH_ID = ?
                  AND ca.AUTH_STATUS = 'P'
                  AND acct.ACTIVE_FLAG = 'Y'
                  AND acct.ENTITY_ID =
                      TO_NUMBER(
                          SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID')
                      )
                  AND ca.CR_BY <>
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND NOT EXISTS (
                      SELECT 1
                      FROM CORPAUTHQ earlier_q
                      WHERE earlier_q.ITERATION_ID = i.ITERATION_ID
                        AND earlier_q.STAGE_ORDER < q.STAGE_ORDER
                        AND earlier_q.QUEUE_STATUS = 'P'
                        AND NOT EXISTS (SELECT 1 FROM MC_ITERATION_STAGE s WHERE s.ITERATION_ID=i.ITERATION_ID
                            AND s.STAGE_ORDER=q.STAGE_ORDER AND s.ORDERED_FLAG='N')
                  )
                FOR UPDATE OF ca.AUTH_ID NOWAIT
                """, authId);

        if (rows.isEmpty()) {
            throw new CheckerActionUnavailableException();
        }

        var authorization = rows.getFirst();
        if (((Number) authorization.get("SCHEDULE_PASSED")).intValue() == 1) {
            throw new ScheduledReturnException();
        }
        return authorization;
    }

    /** Called only after checking ownership and action of the Return confirmation. */
    public void requireScheduleOpen(Map<String, Object> confirmation) {
        if (!(confirmation.get("RELATED_AUTH_ID") instanceof Number authId)) {
            throw new IllegalStateException("Return confirmation is missing its request reference");
        }
        Integer passed = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM CORPAUTH A JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
                WHERE A.AUTH_ID=? AND C.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                  AND A.SCHEDULED_AT<=LOCALTIMESTAMP
                """, Integer.class, authId.longValue());
        if (Integer.valueOf(1).equals(passed)) throw new ScheduledReturnException();
    }
}
