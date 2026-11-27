package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionSecurityRepository;
import com.lcode.makerchecker.security.SessionRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SessionActivityService {
    private final SessionSecurityRepository security;
    private final JdbcTemplate jdbc;
    private final SessionRegistry registry;

    public SessionActivityService(SessionSecurityRepository security, JdbcTemplate jdbc, SessionRegistry registry) {
        this.security = security;
        this.jdbc = jdbc;
        this.registry = registry;
    }

    @Transactional
    public void recordUserAction(long sessionId, String token) {
        try {
            security.establishContext(sessionId, token);
            int count = jdbc.update("""
                    UPDATE USER_SESSION S SET LAST_ACTIVITY_AT = LOCALTIMESTAMP,
                        EXPIRES_AT = LEAST(ABSOLUTE_EXPIRES_AT, LOCALTIMESTAMP + NUMTODSINTERVAL(
                            (SELECT CONFIG_VALUE FROM ENTITY_WORKFLOW_CONFIG C WHERE C.ENTITY_ID=S.ENTITY_ID
                             AND C.CONFIG_KEY=CASE S.CHANNEL WHEN 'WEB' THEN 'WEB_IDLE_TIMEOUT_MIN'
                                 ELSE 'MOBILE_IDLE_TIMEOUT_MIN' END), 'MINUTE'))
                    WHERE S.SESSION_ID=? AND S.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                        AND S.SESSION_STATUS='ACTIVE' AND S.EXPIRES_AT>LOCALTIMESTAMP
                        AND S.ABSOLUTE_EXPIRES_AT>LOCALTIMESTAMP
                    """, sessionId);
            if (count != 1) {
                security.refuseIfReplaced(sessionId, token);
                throw new PinProtocolException("INVALID_SESSION", 401, "Session invalid or expired");
            }
            jdbc.queryForObject("SELECT LAST_ACTIVITY_AT, EXPIRES_AT FROM USER_SESSION WHERE SESSION_ID=?",
                    (row, position) -> {
                        registry.refreshAfterCommit(sessionId, row.getTimestamp(1).toInstant(), row.getTimestamp(2).toInstant());
                        return sessionId;
                    }, sessionId);
        } finally { security.clearContext(); }
    }
}
