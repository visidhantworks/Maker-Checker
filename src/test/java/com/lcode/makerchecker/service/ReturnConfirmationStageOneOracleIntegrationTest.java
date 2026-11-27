
package com.lcode.makerchecker.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class ReturnConfirmationStageOneOracleIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void oracleShouldRollbackReturnConfirmationInsertWhenTransactionFails() {
        String marker = "RETURN-ROLLBACK-IT-" + java.util.UUID.randomUUID();

        assertThrows(RuntimeException.class, () ->
            new TransactionTemplate(transactionManager).execute(status -> {
                jdbcTemplate.update(
                    """
                    INSERT INTO CONFIRM_REQUEST (
                        CONFIRM_ID,
                        SESSION_ID,
                        USER_ID,
                        SERVICE_ID,
                        REQUEST_KEY,
                        ACTION_CODE,
                        CURRENT_STAGE,
                        IDEMPOTENCY_KEY,
                        REQUEST_STATUS,
                        CREATED_AT,
                        EXPIRES_AT,
                        RETURN_REMARKS
                    )
                    SELECT
                        -ABS(ORA_HASH(?)),
                        1,
                        'TEST_CHECKER_001',
                        1,
                        ?,
                        'RETURN',
                        0,
                        ?,
                        'IN_PROGRESS',
                        SYSTIMESTAMP,
                        SYSTIMESTAMP + INTERVAL '10' MINUTE,
                        'Integration test return remarks'
                    FROM DUAL
                    """,
                    marker,
                    marker,
                    marker
                );

                throw new RuntimeException("Force transaction rollback");
            })
        );

        Integer remaining = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM CONFIRM_REQUEST WHERE REQUEST_KEY = ?",
            Integer.class,
            marker
        );

        assertEquals(0, remaining);
    }
}
