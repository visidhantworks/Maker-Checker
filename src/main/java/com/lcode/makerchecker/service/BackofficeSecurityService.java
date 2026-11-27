package com.lcode.makerchecker.service;

import com.lcode.makerchecker.security.SessionRegistry;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class BackofficeSecurityService {
    private final TrustedContextTransactionService context;
    private final JdbcTemplate jdbc;
    private final SessionRegistry registry;
    public BackofficeSecurityService(TrustedContextTransactionService context, JdbcTemplate jdbc, SessionRegistry registry) {
        this.context=context; this.jdbc=jdbc; this.registry=registry;
    }
    public long propose(long session, String token, long rule, int stage, int count) {
        try {
            context.establish(session, token);
            return jdbc.execute((java.sql.Connection connection) -> {
                try (var call=connection.prepareCall("{call MC_BACKOFFICE_PKG.PROPOSE(?,?,?,?)}")) {
                    call.setLong(1,rule); call.setInt(2,stage); call.setInt(3,count);
                    call.registerOutParameter(4,Types.NUMERIC); call.execute(); return call.getLong(4);
                }
            });
        } finally { context.clear(); }
    }
    public void decide(long session, String token, long change, boolean approve) {
        try {
            context.establish(session, token);
            jdbc.update("BEGIN MC_BACKOFFICE_PKG.DECIDE(?,?); END;",change,approve ? 1 : 0);
        } finally { context.clear(); }
    }
    public void unlock(long session, String token, String user) {
        try {
            context.establish(session, token);
            jdbc.update("BEGIN MC_BACKOFFICE_PKG.UNLOCK_USER(?); END;",user);
            registry.endUserAfterCommit(user);
        } finally { context.clear(); }
    }
    public List<Map<String,Object>> changes(long session, String token) {
        try {
            context.establish(session, token);
            Integer allowed=jdbc.queryForObject("""
                    SELECT COUNT(*) FROM MC_BACKOFFICE_ROLE WHERE USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')) AND ACTIVE_FLAG='Y'
                    """,Integer.class);
            if (allowed==null || allowed==0) throw new SecurityException("Back-office role required");
            return jdbc.queryForList("""
                    SELECT CHANGE_ID,RULE_ID,STAGE_ORDER,OLD_COUNT,NEW_COUNT,PROPOSED_BY,DECIDED_BY,STATUS,RESULT_RULE_ID
                    FROM MC_RULE_CHANGE WHERE ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                    ORDER BY CHANGE_ID DESC FETCH FIRST 100 ROWS ONLY
                    """);
        } finally { context.clear(); }
    }
}
