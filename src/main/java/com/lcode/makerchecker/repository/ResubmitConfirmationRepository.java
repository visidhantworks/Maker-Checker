
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class ResubmitConfirmationRepository {

    private final JdbcTemplate jdbcTemplate;

    public ResubmitConfirmationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Locks the authorization and verifies that:
     * 1. The request exists and is currently returned (Q).
     * 2. The trusted user is the original maker.
     * 3. The account belongs to the trusted session's entity.
     *
     * Requires an active transaction and established trusted context.
     */
    public Map<String, Object> findReturnedAuthorizationForResubmit(
            long authId) {

        if (authId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT
                    ca.AUTH_ID,
                    ca.CR_BY,
                    ca.SERVICE_ID,
                    ca.ACCOUNT_ID,
                    ca.AMOUNT,
                    ca.BUSINESS_REF,
                    ca.AUTH_STATUS,
                    ca.ITER_SL,
                    svc.FINANCIAL_FLAG,
                    svc.ACTIVE_FLAG AS SERVICE_ACTIVE,
                    svc.AUTH_REQUIRED,
                    NVL(policy.AMOUNT_EDITABLE, svc.FINANCIAL_FLAG) AS AMOUNT_EDITABLE,
                    i.ITERATION_ID,
                    i.ITERATION_NO
                FROM CORPAUTH ca
                JOIN SERVICES svc ON svc.SERVICE_ID=ca.SERVICE_ID
                LEFT JOIN MC_SERVICE_RESUBMIT_POLICY policy ON policy.SERVICE_ID=svc.SERVICE_ID
                JOIN CORPORATE_ACCOUNT acct
                  ON acct.ACCOUNT_ID = ca.ACCOUNT_ID
                JOIN CORPAUTH_ITERATION i
                  ON i.AUTH_ID = ca.AUTH_ID
                 AND i.ITERATION_NO = ca.ITER_SL
                WHERE ca.AUTH_ID = ?
                  AND ca.AUTH_STATUS = 'Q'
                  AND acct.ACTIVE_FLAG = 'Y'
                  AND acct.ENTITY_ID =
                      TO_NUMBER(
                          SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID')
                      )
                  AND ca.CR_BY =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                FOR UPDATE OF ca.AUTH_ID
                """, authId);

        if (rows.isEmpty()) {
            throw new IllegalArgumentException(
                    "Authorization is not available for resubmission");
        }

        return rows.get(0);
    }
}
