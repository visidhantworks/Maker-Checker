package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class CheckerNotificationRepository {

    private final JdbcTemplate jdbcTemplate;
    private static final String REQUEST_SCOPE = """
            EXISTS (SELECT 1 FROM CORPAUTH a
                JOIN CORPORATE_ACCOUNT c ON c.ACCOUNT_ID=a.ACCOUNT_ID
                JOIN CORPORATE_ENTITY e ON e.ENTITY_ID=c.ENTITY_ID
                WHERE a.AUTH_ID=n.AUTH_ID AND c.ACTIVE_FLAG='Y' AND e.ACTIVE_FLAG='Y'
                AND e.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                AND e.CUSTOMER_CODE=SYS_CONTEXT('MC_TRUSTED_CTX','CUSTOMER_CODE')
                AND EXISTS (SELECT 1 FROM USER_ACCOUNT_ROLE l JOIN WORKFLOW_ROLE w ON w.ROLE_ID=l.ROLE_ID
                    WHERE l.ACCOUNT_ID=c.ACCOUNT_ID AND l.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND l.ACTIVE_FLAG='Y' AND w.ROLE_CODE IN ('M','MC','C','V')))
            """;

    public CheckerNotificationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> findNotifications() {
        return jdbcTemplate.queryForList("""
                SELECT
                    n.NOTIFICATION_ID,
                    n.AUTH_ID,
                    n.EVENT_TYPE,
                    n.MESSAGE_TEXT,
                    n.CREATED_AT,
                    n.READ_AT,
                    n.DELIVERY_STATUS,
                    n.CHANNEL
                FROM NOTIFICATION n
                WHERE n.RECIPIENT_ID =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                AND
                """ + REQUEST_SCOPE + """
                ORDER BY n.CREATED_AT DESC, n.NOTIFICATION_ID DESC
                """);
    }

    public long countUnread() {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM NOTIFICATION n
                WHERE n.RECIPIENT_ID =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND n.READ_AT IS NULL
                  AND
                """ + REQUEST_SCOPE, Long.class);

        return count == null ? 0L : count;
    }

    public int markAsRead(long notificationId) {
        return jdbcTemplate.update("""
                UPDATE NOTIFICATION n
                SET READ_AT = SYSTIMESTAMP
                WHERE NOTIFICATION_ID = ?
                  AND RECIPIENT_ID =
                      SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND READ_AT IS NULL
                  AND
                """ + REQUEST_SCOPE, notificationId);
    }
}
