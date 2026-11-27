package com.lcode.makerchecker.service;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BackofficeAuditService {
    private static final int REQUESTS_PER_PAGE = 25;
    private static final int EVENTS_PER_PAGE = 50;
    private static final String ENTITY_SCOPE = """
            FROM CORPAUTH A JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID = A.ACCOUNT_ID
            JOIN CORPORATE_ENTITY E ON E.ENTITY_ID = C.ENTITY_ID
            WHERE E.ENTITY_ID = TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID'))
              AND E.CUSTOMER_CODE = SYS_CONTEXT('MC_TRUSTED_CTX', 'CUSTOMER_CODE')
              AND E.ACTIVE_FLAG = 'Y'
            """;
    private static final String REQUEST_FIELDS = """
            SELECT A.AUTH_ID, A.BUSINESS_REF, A.AUTH_STATUS, A.CR_BY, A.ITER_SL
            """;

    private final JdbcTemplate jdbc;
    private final TrustedContextTransactionService context;

    public BackofficeAuditService(JdbcTemplate jdbc, TrustedContextTransactionService context) {
        this.jdbc = jdbc;
        this.context = context;
    }

    public record RequestPage(List<Map<String, Object>> requests, boolean hasMore) { }
    public record TimelinePage(Map<String, Object> request, List<Map<String, Object>> events, boolean hasMore) { }

    @Transactional(readOnly = true)
    public RequestPage requests(long sessionId, String token, Long authId, int page) {
        validatePage(authId, page);
        context.establish(sessionId, token);
        try {
            requireBackofficeRole();
            var rows = jdbc.queryForList(REQUEST_FIELDS + ENTITY_SCOPE + """
                    AND (? IS NULL OR A.AUTH_ID = ?)
                    ORDER BY A.AUTH_ID DESC OFFSET ? ROWS FETCH NEXT ? ROWS ONLY
                    """, authId, authId, (long) page * REQUESTS_PER_PAGE, REQUESTS_PER_PAGE + 1);
            return new RequestPage(visibleRows(rows, REQUESTS_PER_PAGE), rows.size() > REQUESTS_PER_PAGE);
        } finally {
            context.clear();
        }
    }

    @Transactional(readOnly = true)
    public TimelinePage timeline(long sessionId, String token, long authId, int page) {
        validatePage(authId, page);
        context.establish(sessionId, token);
        try {
            requireBackofficeRole();
            var requests = jdbc.queryForList(REQUEST_FIELDS + ENTITY_SCOPE + "AND A.AUTH_ID = ?", authId);
            if (requests.isEmpty()) throw new SecurityException("Request access denied");

            var rows = jdbc.queryForList("""
                    WITH SCOPED_REQUEST AS (SELECT A.AUTH_ID
                    """ + ENTITY_SCOPE + """
                    AND A.AUTH_ID = ?), REQUEST_ITERATIONS AS (
                        SELECT I.ITERATION_ID, I.ITERATION_NO FROM CORPAUTH_ITERATION I
                        JOIN SCOPED_REQUEST S ON S.AUTH_ID = I.AUTH_ID
                    ), EVENTS AS (
                        SELECT X.AUDIT_ID AS EVENT_ID, I.ITERATION_NO, 'ACTION' AS EVENT_SOURCE,
                               X.ACTION_CODE AS EVENT_CODE, X.ACTOR_ID, X.REMARKS AS EVENT_TEXT, X.CREATED_AT,
                               COALESCE(X.REQ_FROM, X.CHANNEL) AS REQ_FROM, X.CLIENT_IP, X.USER_AGENT,
                               X.SESSION_ID_HASH, 0 AS SOURCE_ORDER
                        FROM REQUEST_ITERATIONS I JOIN CORPAUTH_AUDIT X ON X.ITERATION_ID = I.ITERATION_ID
                        UNION ALL
                        SELECT X.MESSAGE_ID, I.ITERATION_NO, 'CHAT', X.MESSAGE_TYPE, X.SENDER_ID,
                               X.MESSAGE_TEXT, X.CREATED_AT, X.REQ_FROM, X.CLIENT_IP, X.USER_AGENT,
                               X.SESSION_ID_HASH, 1
                        FROM REQUEST_ITERATIONS I JOIN CORPAUTH_CHAT X ON X.ITERATION_ID = I.ITERATION_ID
                    )
                    SELECT EVENT_ID, ITERATION_NO, EVENT_SOURCE, EVENT_CODE, ACTOR_ID, EVENT_TEXT,
                           CREATED_AT, REQ_FROM, CLIENT_IP, USER_AGENT, SESSION_ID_HASH
                    FROM EVENTS
                    ORDER BY CREATED_AT ASC NULLS LAST, ITERATION_NO, SOURCE_ORDER, EVENT_ID
                    OFFSET ? ROWS FETCH NEXT ? ROWS ONLY
                    """, authId, (long) page * EVENTS_PER_PAGE, EVENTS_PER_PAGE + 1);
            return new TimelinePage(requests.getFirst(), visibleRows(rows, EVENTS_PER_PAGE), rows.size() > EVENTS_PER_PAGE);
        } finally {
            context.clear();
        }
    }

    private void requireBackofficeRole() {
        Integer roles = jdbc.queryForObject("""
                SELECT COUNT(*) FROM MC_BACKOFFICE_ROLE R JOIN CORPORATE_ENTITY E ON E.ENTITY_ID = R.ENTITY_ID
                WHERE R.USER_ID = SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND E.ENTITY_ID = TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID'))
                  AND E.CUSTOMER_CODE = SYS_CONTEXT('MC_TRUSTED_CTX', 'CUSTOMER_CODE')
                  AND E.ACTIVE_FLAG = 'Y' AND R.ACTIVE_FLAG = 'Y' AND R.ROLE_CODE IN ('MAKER', 'CHECKER')
                """, Integer.class);
        if (roles == null || roles == 0) throw new SecurityException("Back-office audit access is required");
    }

    private static List<Map<String, Object>> visibleRows(List<Map<String, Object>> rows, int limit) {
        return rows.subList(0, Math.min(rows.size(), limit));
    }

    private static void validatePage(Long authId, int page) {
        if (page < 0 || (authId != null && authId <= 0)) {
            throw new IllegalArgumentException("Invalid audit request or page");
        }
    }
}
