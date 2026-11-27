package com.lcode.makerchecker.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("!prod & !production")
@ConditionalOnProperty(name = "makerchecker.workflow.jobs-enabled", havingValue = "true")
public class DemoPushDispatcher {
    private final JdbcTemplate jdbc;
    public DemoPushDispatcher(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Scheduled(fixedDelayString = "${makerchecker.workflow.push-delay-ms:5000}",
            initialDelayString = "${makerchecker.workflow.push-initial-delay-ms:5000}")
    @Transactional
    public void dispatch() {
        for (Long id : jdbc.queryForList("""
                SELECT NOTIFICATION_ID FROM MC_PUSH_OUTBOX WHERE ROWNUM<=100 FOR UPDATE SKIP LOCKED
                """, Long.class)) {
            jdbc.update("""
                    INSERT INTO MC_DEMO_PUSH_RECEIPT (NOTIFICATION_ID,DEVICE_ID)
                    SELECT N.NOTIFICATION_ID,D.DEVICE_ID FROM NOTIFICATION N
                    JOIN CORPAUTH A ON A.AUTH_ID=N.AUTH_ID JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
                    JOIN MC_DEVICE D ON D.USER_ID=N.RECIPIENT_ID AND D.ENTITY_ID=C.ENTITY_ID
                    WHERE N.NOTIFICATION_ID=? AND D.ACTIVE_FLAG='Y'
                    AND NOT EXISTS (SELECT 1 FROM MC_DEMO_PUSH_RECEIPT R
                        WHERE R.NOTIFICATION_ID=N.NOTIFICATION_ID AND R.DEVICE_ID=D.DEVICE_ID)
                    """, id);
            jdbc.update("DELETE FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", id);
        }
    }
}
