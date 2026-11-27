
package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.security.SessionRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlOutParameter;
import org.springframework.jdbc.core.SqlParameter;
import org.springframework.jdbc.core.simple.SimpleJdbcCall;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.util.Map;

@Repository
public class SessionRepository {

    private final SimpleJdbcCall createSessionCall;
    private final SimpleJdbcCall endSessionCall;
    private final JdbcTemplate jdbcTemplate;
    private final SessionRegistry registry;

    public SessionRepository(JdbcTemplate jdbcTemplate, SessionRegistry registry) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.createSessionCall = new SimpleJdbcCall(jdbcTemplate)
                .withCatalogName("MC_SESSION_LIFECYCLE_PKG")
                .withProcedureName("CREATE_SESSION")
                .withoutProcedureColumnMetaDataAccess()
                .declareParameters(
                        new SqlParameter("P_USER_ID", Types.VARCHAR),
                        new SqlParameter("P_ENTITY_ID", Types.NUMERIC),
                        new SqlParameter("P_CHANNEL", Types.VARCHAR),
                        new SqlParameter("P_SESSION_TOKEN", Types.VARCHAR),
                        new SqlParameter("P_SESSION_SALT", Types.VARCHAR),
                        new SqlOutParameter("P_SESSION_ID", Types.NUMERIC)
                );
        this.endSessionCall = new SimpleJdbcCall(jdbcTemplate)
        .withCatalogName("MC_SESSION_LIFECYCLE_PKG")
        .withProcedureName("END_SESSION")
        .withoutProcedureColumnMetaDataAccess()
        .declareParameters(
                new SqlParameter("P_SESSION_ID", Types.NUMERIC),
                new SqlParameter("P_SESSION_TOKEN", Types.VARCHAR)
        );
    }

    @Transactional
    public Number createSession(
            String userId,
            long entityId,
            String channel,
            String sessionToken,
            String sessionSalt) {

        Map<String, Object> parameters = Map.of(
                "P_USER_ID", userId,
                "P_ENTITY_ID", entityId,
                "P_CHANNEL", channel,
                "P_SESSION_TOKEN", sessionToken,
                "P_SESSION_SALT", sessionSalt
        );

        // Use the lifecycle package's lock order, so only this login can end the captured session.
        jdbcTemplate.query("SELECT USER_ID FROM APP_USER WHERE USER_ID=? FOR UPDATE",
                rs -> { return rs.next(); }, userId);
        Long previousSession = jdbcTemplate.query("""
                SELECT SESSION_ID FROM USER_SESSION
                WHERE USER_ID=? AND CHANNEL=? AND SESSION_STATUS='ACTIVE' FOR UPDATE
                """, rs -> rs.next() ? rs.getLong(1) : null, userId, channel);
        Number newSession = (Number) createSessionCall.execute(parameters).get("P_SESSION_ID");

        Long replacedId = null;
        if (previousSession != null) {
            int recorded = jdbcTemplate.update("""
                    INSERT INTO MC_SECURITY_AUDIT (ACTOR_ID, ENTITY_ID, EVENT_CODE, TARGET_REF, REQ_FROM, SESSION_ID_HASH)
                    SELECT S.USER_ID, S.ENTITY_ID, 'SESSION_REPLACED', TO_CHAR(N.SESSION_ID, 'TM9'), S.CHANNEL, S.SESSION_ID_HASH
                    FROM USER_SESSION S JOIN USER_SESSION N ON N.SESSION_ID=?
                    JOIN ENTITY_WORKFLOW_CONFIG C ON C.ENTITY_ID=S.ENTITY_ID AND C.CONFIG_KEY=
                        CASE S.CHANNEL WHEN 'WEB' THEN 'WEB_IDLE_TIMEOUT_MIN' ELSE 'MOBILE_IDLE_TIMEOUT_MIN' END
                    WHERE S.SESSION_ID=? AND S.SESSION_STATUS='ENDED' AND S.ENDED_AT=N.CREATED_AT
                      AND S.EXPIRES_AT > S.ENDED_AT AND S.ABSOLUTE_EXPIRES_AT > S.ENDED_AT
                      AND S.LAST_ACTIVITY_AT + NUMTODSINTERVAL(C.CONFIG_VALUE,'MINUTE') > S.ENDED_AT
                    """, newSession, previousSession);
            if (recorded == 1) replacedId = previousSession;
        }
        final Long recordedReplacement = replacedId;
        jdbcTemplate.queryForObject("SELECT CREATED_AT, EXPIRES_AT, ABSOLUTE_EXPIRES_AT FROM USER_SESSION WHERE SESSION_ID=?",
                (row, position) -> {
                    registry.registerAfterCommit(newSession.longValue(), userId, channel, sessionToken,
                            row.getTimestamp(1).toInstant(), row.getTimestamp(2).toInstant(),
                            row.getTimestamp(3).toInstant(), recordedReplacement);
                    return newSession;
                }, newSession);
        return newSession;
    }
    public void endSession(long sessionId , String sessionToken){
        endSessionCall.execute(Map.of(
            "P_SESSION_ID" , sessionId,
            "P_SESSION_TOKEN" , sessionToken
        ));
        registry.endAfterCommit(sessionId);
    }

    public void endAllSessions(String userId) {
        jdbcTemplate.update("""
                UPDATE USER_SESSION SET SESSION_STATUS='ENDED', SESSION_SALT=NULL, ENDED_AT=LOCALTIMESTAMP
                WHERE USER_ID=? AND SESSION_STATUS='ACTIVE'
                """, userId);
        registry.endUserAfterCommit(userId);
    }
}
