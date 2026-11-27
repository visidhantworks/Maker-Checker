package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.repository.OtpPolicyRepository;
import java.sql.Timestamp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class SessionLifecycleSecurityOracleTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService random;
    @Autowired SessionContextService context;
    @Autowired TrustedContextTransactionService trusted;
    @Autowired SessionActivityService activity;
    @Autowired SessionExpiryService expiry;
    @Autowired PasswordChangeService passwords;
    @Autowired PasswordHashService hashes;
    @Autowired OtpPolicyRepository policies;
    private long id;
    private String token;
    private static final String USER = "TEST_MAKER_001";

    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL", String.class).startsWith("MC_LOAD_"));
        jdbc.update("UPDATE APP_USER SET USER_STATUS='A',FAILED_TPIN_ATTEMPTS=0 WHERE USER_ID=?", USER);
        token = random.generateToken();
        id = sessions.createSession(USER, 1, "WEB", token, random.generateSalt()).longValue();
    }

    @Test void realActivityRefreshesIdleButNeverAbsoluteExpiry() {
        jdbc.update("UPDATE USER_SESSION SET CREATED_AT=LOCALTIMESTAMP-INTERVAL '3' MINUTE, LAST_ACTIVITY_AT=LOCALTIMESTAMP-INTERVAL '2' MINUTE, EXPIRES_AT=LOCALTIMESTAMP+INTERVAL '3' MINUTE, ABSOLUTE_EXPIRES_AT=LOCALTIMESTAMP+INTERVAL '27' MINUTE WHERE SESSION_ID=?", id);
        Timestamp before = jdbc.queryForObject("SELECT LAST_ACTIVITY_AT FROM USER_SESSION WHERE SESSION_ID=?", Timestamp.class, id);
        Timestamp absolute = jdbc.queryForObject("SELECT ABSOLUTE_EXPIRES_AT FROM USER_SESSION WHERE SESSION_ID=?", Timestamp.class, id);
        context.validateSession(id, token);
        assertEquals(before, jdbc.queryForObject("SELECT LAST_ACTIVITY_AT FROM USER_SESSION WHERE SESSION_ID=?", Timestamp.class, id));
        activity.recordUserAction(id, token);
        assertTrue(jdbc.queryForObject("SELECT LAST_ACTIVITY_AT FROM USER_SESSION WHERE SESSION_ID=?", Timestamp.class, id).after(before));
        assertEquals(absolute, jdbc.queryForObject("SELECT ABSOLUTE_EXPIRES_AT FROM USER_SESSION WHERE SESSION_ID=?", Timestamp.class, id));
    }

    @Test void expiredSessionsCannotBeRevivedAndCleanupDestroysSalt() {
        jdbc.update("UPDATE USER_SESSION SET CREATED_AT=LOCALTIMESTAMP-INTERVAL '12' MINUTE, LAST_ACTIVITY_AT=LOCALTIMESTAMP-INTERVAL '11' MINUTE, EXPIRES_AT=LOCALTIMESTAMP-INTERVAL '1' MINUTE, ABSOLUTE_EXPIRES_AT=LOCALTIMESTAMP+INTERVAL '18' MINUTE WHERE SESSION_ID=?", id);
        assertThrows(RuntimeException.class, () -> activity.recordUserAction(id, token));
        expiry.expireSessions();
        assertNull(jdbc.queryForObject("SELECT SESSION_SALT FROM USER_SESSION WHERE SESSION_ID=?", String.class, id));
        assertEquals("ENDED", jdbc.queryForObject("SELECT SESSION_STATUS FROM USER_SESSION WHERE SESSION_ID=?", String.class, id));
    }

    @Test void passwordChangeRevokesEveryChannelWithoutChangingPin() {
        String mobile = random.generateToken();
        sessions.createSession(USER, 1, "MOBILE", mobile, random.generateSalt());
        String pinHash = jdbc.queryForObject("SELECT TPIN_HASH FROM APP_USER WHERE USER_ID=?", String.class, USER);
        jdbc.update("UPDATE APP_USER SET PASSWORD_HASH=? WHERE USER_ID=?", hashes.hashPassword("test-current-password"), USER);
        passwords.change(id, token, "test-current-password", "test-new-password");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM USER_SESSION WHERE USER_ID=? AND (SESSION_STATUS='ACTIVE' OR SESSION_SALT IS NOT NULL)", Integer.class, USER));
        assertEquals(pinHash, jdbc.queryForObject("SELECT TPIN_HASH FROM APP_USER WHERE USER_ID=?", String.class, USER));
        assertTrue(hashes.matches("test-new-password", jdbc.queryForObject("SELECT PASSWORD_HASH FROM APP_USER WHERE USER_ID=?", String.class, USER)));
    }

    @Test void wrongCurrentPasswordDoesNotChangeCredentials() {
        String before = jdbc.queryForObject("SELECT PASSWORD_HASH FROM APP_USER WHERE USER_ID=?", String.class, USER);
        assertThrows(PinProtocolException.class, () -> passwords.change(id, token, "wrong", "test-new-password"));
        assertEquals(before, jdbc.queryForObject("SELECT PASSWORD_HASH FROM APP_USER WHERE USER_ID=?", String.class, USER));
    }

    @Test void entityOtpPolicyOverridesDefaultsAndRejectsInvalidValues() {
        jdbc.update("DELETE FROM ENTITY_WORKFLOW_CONFIG WHERE ENTITY_ID=1 AND CONFIG_KEY='OTP_MAX_ATTEMPTS'");
        jdbc.update("INSERT INTO ENTITY_WORKFLOW_CONFIG (ENTITY_ID,CONFIG_KEY,CONFIG_VALUE) VALUES (1,'OTP_MAX_ATTEMPTS',2)");
        assertEquals(2, policies.forSession(id, USER).getMaxAttempts());
        jdbc.update("UPDATE ENTITY_WORKFLOW_CONFIG SET CONFIG_VALUE=100 WHERE ENTITY_ID=1 AND CONFIG_KEY='OTP_MAX_ATTEMPTS'");
        assertThrows(IllegalStateException.class, () -> policies.forSession(id, USER));
    }

    @Autowired com.lcode.makerchecker.repository.EntityWorkflowConfigRepository entityConfig;
    @Test void entityRiskFlagForcesOtpWithoutChangingAmountThreshold() {
        var threshold=entityConfig.findOtpAmountThreshold(1L);
        jdbc.update("DELETE FROM ENTITY_WORKFLOW_CONFIG WHERE ENTITY_ID=1 AND CONFIG_KEY='FORCE_OTP'");
        assertFalse(entityConfig.isOtpForced(1L));
        jdbc.update("INSERT INTO ENTITY_WORKFLOW_CONFIG (ENTITY_ID,CONFIG_KEY,CONFIG_VALUE) VALUES (1,'FORCE_OTP',1)");
        assertTrue(entityConfig.isOtpForced(1L));
        assertEquals(threshold,entityConfig.findOtpAmountThreshold(1L));
    }

    @Test void requestMetadataUsesPeerAddressAndClearsOnPooledConnection() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "203.0.113.100");
        request.addHeader("User-Agent", "Security-test");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            trusted.establish(id, token);
            assertEquals("127.0.0.1", jdbc.queryForObject("SELECT SYS_CONTEXT('MC_HTTP_AUDIT_CTX','CLIENT_IP') FROM DUAL", String.class));
            assertEquals("Security-test", jdbc.queryForObject("SELECT SYS_CONTEXT('MC_HTTP_AUDIT_CTX','USER_AGENT') FROM DUAL", String.class));
            trusted.clear();
            assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_HTTP_AUDIT_CTX','CLIENT_IP') FROM DUAL", String.class));
            assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID') FROM DUAL", String.class));
        } finally { trusted.clear(); RequestContextHolder.resetRequestAttributes(); }
    }
}
