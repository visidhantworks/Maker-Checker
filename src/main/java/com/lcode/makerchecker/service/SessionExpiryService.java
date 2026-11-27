package com.lcode.makerchecker.service;

import com.lcode.makerchecker.security.SessionRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@EnableScheduling
public class SessionExpiryService {
    private final JdbcTemplate jdbc;
    private final SessionRegistry registry;
    public SessionExpiryService(JdbcTemplate jdbc, SessionRegistry registry) { this.jdbc = jdbc; this.registry = registry; }

    @Scheduled(fixedDelayString = "${makerchecker.security.session-cleanup-ms:60000}", initialDelay = 60000)
    @Transactional
    public int expireSessions() {
        registry.prune();
        // Invalidation already happens on every use; this removes expired salts without client polling.
        return jdbc.update("""
                UPDATE USER_SESSION S SET SESSION_STATUS='ENDED', SESSION_SALT=NULL, ENDED_AT=LOCALTIMESTAMP
                WHERE SESSION_STATUS='ACTIVE' AND (EXPIRES_AT<=LOCALTIMESTAMP
                    OR ABSOLUTE_EXPIRES_AT<=LOCALTIMESTAMP OR ABSOLUTE_EXPIRES_AT IS NULL
                    OR EXISTS (SELECT 1 FROM APP_USER U WHERE U.USER_ID=S.USER_ID AND U.USER_STATUS<>'A')
                    OR EXISTS (SELECT 1 FROM ENTITY_WORKFLOW_CONFIG C WHERE C.ENTITY_ID=S.ENTITY_ID
                        AND C.CONFIG_KEY=CASE S.CHANNEL WHEN 'WEB' THEN 'WEB_IDLE_TIMEOUT_MIN'
                            ELSE 'MOBILE_IDLE_TIMEOUT_MIN' END
                        AND S.LAST_ACTIVITY_AT + NUMTODSINTERVAL(C.CONFIG_VALUE,'MINUTE')<=LOCALTIMESTAMP))
                """);
    }
}
