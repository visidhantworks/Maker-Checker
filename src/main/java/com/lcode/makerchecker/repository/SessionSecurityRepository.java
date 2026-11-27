
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.security.SessionReplacedException;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.SQLException;

@Repository
public class SessionSecurityRepository {

    private final JdbcTemplate jdbcTemplate;
    
    public SessionSecurityRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void establishContext(long sessionId, String sessionToken) {
        try {
            jdbcTemplate.execute((Connection connection) -> {
                try (var statement = connection.prepareCall("{call MC_SESSION_SECURITY_PKG.ESTABLISH_CONTEXT(?, ?)}")) {
                    statement.setLong(1, sessionId);
                    statement.setString(2, sessionToken);
                    statement.execute();
                }
                return null;
            });
        } catch (DataAccessException failure) {
            if (failure.getCause() instanceof SQLException sql
                    && (sql.getErrorCode() == 20081 || sql.getErrorCode() == 20082)) {
                refuseIfReplaced(sessionId, sessionToken);
            }
            throw failure;
        }
    }

    public void refuseIfReplaced(long sessionId, String sessionToken) {
        // A newer same-user, same-channel cookie can replace the old cookie across browser tabs.
        boolean replaced = jdbcTemplate.query("""
                WITH TOKEN_HASH AS (SELECT RAWTOHEX(STANDARD_HASH(?, 'SHA512')) HASH_VALUE FROM DUAL)
                SELECT 1 FROM USER_SESSION S JOIN MC_SECURITY_AUDIT A
                  ON A.SESSION_ID_HASH=S.SESSION_ID_HASH AND A.EVENT_CODE='SESSION_REPLACED'
                  AND A.ACTOR_ID=S.USER_ID AND A.ENTITY_ID=S.ENTITY_ID AND A.REQ_FROM=S.CHANNEL
                CROSS JOIN TOKEN_HASH H
                WHERE S.SESSION_ID=? AND S.SESSION_STATUS='ENDED'
                  AND (UPPER(S.SESSION_ID_HASH)=H.HASH_VALUE OR EXISTS (
                      SELECT 1 FROM USER_SESSION N WHERE N.SESSION_ID_HASH=H.HASH_VALUE
                        AND N.USER_ID=S.USER_ID AND N.CHANNEL=S.CHANNEL
                        AND N.CREATED_AT>=S.ENDED_AT
                        AND N.SESSION_STATUS='ACTIVE' AND N.EXPIRES_AT>LOCALTIMESTAMP
                        AND N.ABSOLUTE_EXPIRES_AT>LOCALTIMESTAMP))
                FETCH FIRST 1 ROW ONLY
                """, rs -> { return rs.next(); }, sessionToken, sessionId);
        if (replaced) throw new SessionReplacedException();
    }
    public void lockActiveSessionForOtp(long sessionId, String userId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT SESSION_ID
                FROM USER_SESSION
                WHERE SESSION_ID = ?
                AND USER_ID = ?
                AND SESSION_STATUS = 'ACTIVE'
                AND EXPIRES_AT > SYSTIMESTAMP
                AND (
                    ABSOLUTE_EXPIRES_AT IS NULL
                    OR ABSOLUTE_EXPIRES_AT > SYSTIMESTAMP
                )
                FOR UPDATE
                """, sessionId, userId);

        if (rows.isEmpty()) {
            throw new IllegalStateException(
                    "Session invalid or expired"
            );
        }
    }
    public void clearContext() {
        jdbcTemplate.execute((java.sql.Connection connection) -> {
            try (java.sql.CallableStatement statement =
                         connection.prepareCall(
                                 "BEGIN MC_HTTP_AUDIT_PKG.CLEAR_CONTEXT; MC_SESSION_SECURITY_PKG.CLEAR_CONTEXT; END;")) {
                statement.execute();
            } catch (SQLException failure) {
                discardContextConnection(connection, failure);
                throw failure;
            }
            return null;
        });
    }

    public void attachRequestMetadata() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        String ip = null;
        String agent = "INTERNAL";
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            ip = servlet.getRequest().getRemoteAddr();
            String supplied = servlet.getRequest().getHeader("User-Agent");
            // Headers are untrusted data. Do not accept a forwarded identity/address from the client.
            agent = supplied == null ? "UNSPECIFIED" : supplied.replaceAll("[^\\x20-\\x7E]", "?");
            agent = agent.substring(0, Math.min(agent.length(), 500));
        }
        jdbcTemplate.update("BEGIN MC_HTTP_AUDIT_PKG.SET_METADATA(?,?); END;", ip, agent);
    }

    private void discardContextConnection(Connection connection, SQLException failure) {
        // Oracle session context survives rollback; do not return a suspect connection to the pool.
        Connection target = DataSourceUtils.getTargetConnection(connection);
        if (jdbcTemplate.getDataSource() instanceof HikariDataSource pool) {
            try {
                pool.evictConnection(target);
                return;
            } catch (RuntimeException evictionFailure) {
                failure.addSuppressed(evictionFailure);
            }
        }
        try {
            target.abort(Runnable::run);
        } catch (SQLException | RuntimeException discardFailure) {
            failure.addSuppressed(discardFailure);
        }
    }
}
