
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.dto.response.ChatMessageResponse;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Repository
public class ChatRepository {

    private static final String AUTHORIZATION_SCOPE = """
            JOIN CORPORATE_ACCOUNT acct ON acct.ACCOUNT_ID = ca.ACCOUNT_ID
            JOIN CORPORATE_ENTITY ent ON ent.ENTITY_ID = acct.ENTITY_ID
            WHERE ca.AUTH_ID = ?
              AND acct.ACTIVE_FLAG = 'Y'
              AND ent.ACTIVE_FLAG = 'Y'
              AND ent.CUSTOMER_CODE = SYS_CONTEXT('MC_TRUSTED_CTX', 'CUSTOMER_CODE')
              AND acct.ENTITY_ID = TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID'))
              AND EXISTS (SELECT 1 FROM USER_ACCOUNT_ROLE l JOIN WORKFLOW_ROLE w ON w.ROLE_ID = l.ROLE_ID
                  WHERE l.ACCOUNT_ID = acct.ACCOUNT_ID AND l.USER_ID = SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID')
                  AND l.ACTIVE_FLAG = 'Y' AND w.ROLE_CODE IN ('M', 'MC', 'C', 'V'))
            """;

    private final JdbcTemplate jdbcTemplate;

    public ChatRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Loads authorization and current iteration information.
     * Entity scoping is enforced using the trusted Oracle context.
     */
    public Map<String, Object> findCurrentAuthorization(long authId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT
                    ca.AUTH_ID,
                    ca.CR_BY,
                    ca.AUTH_STATUS,
                    ca.ITER_SL,
                    ca.ACCOUNT_ID,
                    ca.ITER_SL AS ITERATION_NO,
                    i.ITERATION_ID,
                    i.ITERATION_STATUS,
                    acct.ENTITY_ID
                FROM CORPAUTH ca
                JOIN CORPAUTH_ITERATION i
                  ON i.AUTH_ID = ca.AUTH_ID
                 AND i.ITERATION_NO = ca.ITER_SL
                """ + AUTHORIZATION_SCOPE, authId);
        if (rows.isEmpty()) throw new SecurityException("Request access denied");
        return rows.getFirst();
    }

    public void lockAuthorizationForChat(long authId) {
        var rows = jdbcTemplate.queryForList("SELECT ca.AUTH_ID FROM CORPAUTH ca\n"
                + AUTHORIZATION_SCOPE + "FOR UPDATE OF ca.AUTH_ID WAIT 5", Long.class, authId);
        if (rows.isEmpty()) throw new SecurityException("Request access denied");
    }

    public int countRecentMessages(long authId, String senderId) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM CORPAUTH_CHAT chat
                JOIN CORPAUTH_ITERATION iteration ON iteration.ITERATION_ID = chat.ITERATION_ID
                WHERE iteration.AUTH_ID = ?
                  AND chat.SENDER_ID = ?
                  AND chat.MESSAGE_TYPE = 'CHAT'
                  AND chat.CREATED_AT >= CAST(SYSTIMESTAMP AS TIMESTAMP) - INTERVAL '1' MINUTE
                """, Integer.class, authId, senderId);
    }

    /**
     * Checks whether a user is the maker of the authorization.
     */
    public boolean isMaker(long authId, String userId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM CORPAUTH
                WHERE AUTH_ID = ?
                  AND CR_BY = ?
                """,
                Integer.class,
                authId,
                userId);

        return count != null && count > 0;
    }

    public boolean hasPostingRole(long authId, String userId, boolean maker) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM CORPAUTH a JOIN USER_ACCOUNT_ROLE l ON l.ACCOUNT_ID=a.ACCOUNT_ID
                JOIN WORKFLOW_ROLE w ON w.ROLE_ID=l.ROLE_ID
                WHERE a.AUTH_ID=? AND l.USER_ID=? AND l.ACTIVE_FLAG='Y'
                AND (w.ROLE_CODE='MC' OR w.ROLE_CODE=?)
                """, Integer.class, authId, userId, maker ? "M" : "C");
        return count != null && count > 0;
    }

    /**
     * Checks whether a user participated in the given iteration
     * as a checker, through an assignment or recorded action.
     */
    public boolean isCheckerParticipant(
            long iterationId,
            String userId) {

        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM (
                    SELECT q.CHECKER_ID AS USER_ID
                    FROM CORPAUTHQ q
                    WHERE q.ITERATION_ID = ?

                    UNION

                    SELECT a.ACTOR_ID AS USER_ID
                    FROM CORPAUTHACTIONS a
                    WHERE a.ITERATION_ID = ?
                )
                WHERE USER_ID = ?
                """,
                Integer.class,
                iterationId,
                iterationId,
                userId);

        return count != null && count > 0;
    }

    /**
     * Identifies the checker who returned the request in this iteration.
     */
    public boolean isReturningChecker(
            long iterationId,
            String userId) {

        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM CORPAUTHACTIONS
                WHERE ITERATION_ID = ?
                  AND ACTOR_ID = ?
                  AND ACTION_CODE = 'Q'
                """,
                Integer.class,
                iterationId,
                userId);

        return count != null && count > 0;
    }

    /**
     * Fetches messages for one specific iteration in chronological order.
     */
    public List<ChatMessageResponse> findMessages(long iterationId) {
        return jdbcTemplate.query("""
                SELECT
                    MESSAGE_ID,
                    ITERATION_ID,
                    SENDER_ID,
                    MESSAGE_TYPE,
                    MESSAGE_TEXT,
                    CREATED_AT
                FROM CORPAUTH_CHAT
                WHERE ITERATION_ID = ?
                ORDER BY CREATED_AT ASC, MESSAGE_ID ASC
                """,
                messageRowMapper(),
                iterationId);
    }

    /**
     * Inserts an ordinary user chat message.
     * Sender and iteration are supplied by the trusted service layer.
     */
    public long insertMessage(
            long iterationId,
            String senderId,
            String messageText,
            String channel,
            String clientIp,
            String userAgent,
            String sessionIdHash) {

        return jdbcTemplate.execute(
                (ConnectionCallback<Long>) connection -> {

                    String sql = """
                            INSERT INTO CORPAUTH_CHAT (
                                ITERATION_ID,
                                SENDER_ID,
                                MESSAGE_TYPE,
                                MESSAGE_TEXT,
                                REQ_FROM,
                                CLIENT_IP,
                                USER_AGENT,
                                SESSION_ID_HASH
                            ) VALUES (?, ?, 'CHAT', ?, ?, ?, ?, ?)
                            """;

                    try (PreparedStatement statement =
                                 connection.prepareStatement(
                                         sql,
                                         new String[]{"MESSAGE_ID"})) {

                        statement.setLong(1, iterationId);
                        statement.setString(2, senderId);
                        statement.setString(3, messageText);
                        statement.setString(4, channel);
                        statement.setString(5, clientIp);
                        statement.setString(6, userAgent);
                        statement.setString(7, sessionIdHash);

                        statement.executeUpdate();

                        try (ResultSet keys = statement.getGeneratedKeys()) {
                            if (keys.next()) {
                                return keys.getLong(1);
                            }
                        }
                    }

                    throw new IllegalStateException(
                            "Oracle did not return the chat message ID");
                });
    }

    private RowMapper<ChatMessageResponse> messageRowMapper() {
        return (rs, rowNum) -> {
            Timestamp timestamp = rs.getTimestamp("CREATED_AT");

            LocalDateTime createdAt = timestamp == null
                    ? null
                    : timestamp.toLocalDateTime();

            return new ChatMessageResponse(
                    rs.getLong("MESSAGE_ID"),
                    rs.getLong("ITERATION_ID"),
                    rs.getString("SENDER_ID"),
                    rs.getString("MESSAGE_TYPE"),
                    rs.getString("MESSAGE_TEXT"),
                    createdAt
            );
        };
    }
}
