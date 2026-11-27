package com.lcode.makerchecker.service;

import com.lcode.makerchecker.controller.CheckerQueueController;
import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.security.SessionAuthFilter;
import com.lcode.makerchecker.security.SessionRegistry;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=1")
@EnabledIfEnvironmentVariable(named = "MC_QUEUE_ORACLE_TEST", matches = "true")
class CheckerQueueOracleIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired SessionContextService sessionContext;
    @Autowired CheckerQueueController controller;

    @Test
    void scopesQueueToTheSessionAndCurrentAccountLinksAndClearsContext() {
        String marker = "QUEUE-IT-" + UUID.randomUUID();
        String checker = marker + "-checker";
        String maker = marker + "-maker";
        // These rollback-only sessions never enter the local registry. Exercise Oracle's independent guard.
        SessionRegistry admission = mock(SessionRegistry.class);
        when(admission.validate(anyLong(), anyString())).thenReturn(SessionRegistry.Status.ACTIVE);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new SessionAuthFilter(sessionContext, admission)).build();
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            long entity = createEntity(marker + "-A");
            long otherEntity = createEntity(marker + "-B");
            jdbc.update("INSERT INTO APP_USER (USER_ID, USER_NAME, EMAIL) VALUES (?, ?, ?)",
                    checker, "Queue test checker", checker + "@example.test");
            jdbc.update("INSERT INTO APP_USER (USER_ID, USER_NAME, EMAIL) VALUES (?, ?, ?)",
                    maker, "Queue test maker", maker + "@example.test");
            for (long assignedEntity : new long[] {entity, otherEntity}) {
                jdbc.update("""
                        INSERT INTO USER_ENTITY (USER_ENTITY_ID, USER_ID, ENTITY_ID)
                        SELECT NVL(MAX(USER_ENTITY_ID), 0) + 1, ?, ? FROM USER_ENTITY
                        """, checker, assignedEntity);
            }
            long ownAccount = createAccount(entity, marker + "-1");
            long unlinkedAccount = createAccount(entity, marker + "-2");
            long foreignAccount = createAccount(otherEntity, marker + "-3");
            for (long account : new long[] {ownAccount, unlinkedAccount, foreignAccount}) {
                jdbc.update("""
                        INSERT INTO USER_ACCOUNT_ROLE (USER_ACCOUNT_ROLE_ID, USER_ID, ACCOUNT_ID, ROLE_ID)
                        SELECT (SELECT NVL(MAX(USER_ACCOUNT_ROLE_ID), 0) + 1 FROM USER_ACCOUNT_ROLE),
                               ?, ?, ROLE_ID
                        FROM WORKFLOW_ROLE WHERE ROLE_CODE = 'C'
                        """, checker, account);
            }
            long ownAuth = queueItem(ownAccount, marker + "-1", maker, checker);
            long unlinkedAuth = queueItem(unlinkedAccount, marker + "-2", maker, checker);
            queueItem(foreignAccount, marker + "-3", maker, checker);
            String token = tokens.generateToken();
            long session = sessions.createSession(checker, entity, "WEB", token, tokens.generateSalt()).longValue();

            assertDoesNotThrow(() -> {
                queue(mvc, session, token).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                        .andExpect(jsonPath("$[0].AUTH_ID").value(ownAuth))
                        .andExpect(jsonPath("$[1].AUTH_ID").value(unlinkedAuth));
                assertContextCleared();
                queue(mvc, session, tokens.generateToken()).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("INVALID_SESSION"));
                assertContextCleared();

                jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG = 'N' WHERE USER_ID = ? AND ACCOUNT_ID = ?",
                        checker, unlinkedAccount);
                queue(mvc, session, token).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].AUTH_ID").value(ownAuth));
                assertContextCleared();

                jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG = 'N' WHERE USER_ID = ? AND ACCOUNT_ID = ?",
                        checker, ownAccount);
                queue(mvc, session, token).andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("CHECKER_ROLE_REQUIRED"));
                assertContextCleared();

                sessions.endSession(session, token);
                queue(mvc, session, token).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("INVALID_SESSION"));
                assertContextCleared();

                String expiredToken = tokens.generateToken();
                long expiredSession = sessions.createSession(checker, entity, "WEB", expiredToken,
                        tokens.generateSalt()).longValue();
                jdbc.update("""
                        UPDATE USER_SESSION
                        SET CREATED_AT = LOCALTIMESTAMP - INTERVAL '2' MINUTE,
                            LAST_ACTIVITY_AT = LOCALTIMESTAMP - INTERVAL '2' MINUTE,
                            EXPIRES_AT = LOCALTIMESTAMP - INTERVAL '1' MINUTE
                        WHERE SESSION_ID = ?
                        """, expiredSession);
                queue(mvc, expiredSession, expiredToken).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("INVALID_SESSION"));
                assertContextCleared();
            });
        });
        assertContextCleared();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM APP_USER WHERE USER_ID IN (?, ?)",
                Integer.class, checker, maker));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM CORPAUTH WHERE CR_BY = ?", Integer.class, maker));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM USER_SESSION WHERE USER_ID = ?", Integer.class, checker));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM CORPORATE_ENTITY WHERE ENTITY_CODE IN (?, ?)",
                Integer.class, marker + "-A", marker + "-B"));
    }

    private ResultActions queue(MockMvc mvc, long session, String token) throws Exception {
        return mvc.perform(get("/api/checker/queue").header("X-Session-Id", session)
                .cookie(new Cookie("MC_SESSION", token)));
    }

    private void assertContextCleared() {
        assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID') FROM DUAL", String.class));
        assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID') FROM DUAL", String.class));
    }

    private long createEntity(String code) {
        long id = jdbc.queryForObject("SELECT NVL(MAX(ENTITY_ID), 0) + 1 FROM CORPORATE_ENTITY", Long.class);
        jdbc.update("INSERT INTO CORPORATE_ENTITY (ENTITY_ID, ENTITY_CODE, ENTITY_NAME, CUSTOMER_CODE) VALUES (?, ?, ?, ?)",
                id, code, "Queue test entity", code);
        jdbc.update("""
                INSERT INTO ENTITY_WORKFLOW_CONFIG (ENTITY_CONFIG_ID, ENTITY_ID, CONFIG_KEY, CONFIG_VALUE)
                SELECT NVL(MAX(ENTITY_CONFIG_ID), 0) + 1, ?, 'WEB_IDLE_TIMEOUT_MIN', 10
                FROM ENTITY_WORKFLOW_CONFIG
                """, id);
        return id;
    }

    private long createAccount(long entity, String reference) {
        long id = jdbc.queryForObject("SELECT NVL(MAX(ACCOUNT_ID), 0) + 1 FROM CORPORATE_ACCOUNT", Long.class);
        jdbc.update("INSERT INTO CORPORATE_ACCOUNT (ACCOUNT_ID, ENTITY_ID, ACCOUNT_REF) VALUES (?, ?, ?)",
                id, entity, reference);
        return id;
    }

    private long queueItem(long account, String reference, String maker, String checker) {
        long authId = jdbc.queryForObject("SELECT NVL(MAX(AUTH_ID), 0) + 1 FROM CORPAUTH", Long.class);
        jdbc.update("INSERT INTO CORPAUTH (AUTH_ID, CR_BY, BUSINESS_REF, ACCOUNT_ID) VALUES (?, ?, ?, ?)",
                authId, maker, reference, account);
        long iterationId = jdbc.queryForObject("SELECT NVL(MAX(ITERATION_ID), 0) + 1 FROM CORPAUTH_ITERATION", Long.class);
        jdbc.update("""
                INSERT INTO CORPAUTH_ITERATION (ITERATION_ID, AUTH_ID, ITERATION_NO, ITERATION_STATUS)
                VALUES (?, ?, 1, 'P')
                """, iterationId, authId);
        jdbc.update("""
                INSERT INTO CORPAUTHQ (QUEUE_ID, ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS)
                SELECT NVL(MAX(QUEUE_ID), 0) + 1, ?, ?, 1, 'P' FROM CORPAUTHQ
                """, iterationId, checker);
        return authId;
    }
}
