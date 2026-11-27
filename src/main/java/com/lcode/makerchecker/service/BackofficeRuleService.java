package com.lcode.makerchecker.service;

import com.lcode.makerchecker.controller.BackofficeRuleController.Definition;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
public class BackofficeRuleService {
    private final JdbcTemplate jdbc;
    private final TrustedContextTransactionService context;
    private final ObjectMapper json;
    private static final String RULE_SCOPE = """
            EXISTS (SELECT 1 FROM APPROVAL_RULE_SLAB L JOIN CORPORATE_ACCOUNT A ON A.ACCOUNT_ID=L.ACCOUNT_ID
                WHERE L.RULE_ID=R.RULE_ID AND A.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')))
            AND NOT EXISTS (SELECT 1 FROM APPROVAL_RULE_SLAB L JOIN CORPORATE_ACCOUNT A ON A.ACCOUNT_ID=L.ACCOUNT_ID
                WHERE L.RULE_ID=R.RULE_ID AND A.ENTITY_ID<>TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')))
            """;
    public BackofficeRuleService(JdbcTemplate jdbc,TrustedContextTransactionService context,ObjectMapper json) {
        this.jdbc=jdbc; this.context=context; this.json=json;
    }
    public Map<String,Object> catalog(long session,String token) {
        return trusted(session,token,"ANY",()->Map.of(
                "rules",jdbc.queryForList("SELECT R.RULE_ID,R.RULE_NAME,R.RULE_TYPE,R.ORDERED_FLAG,R.AUTO_AUTH_ALLOWED,R.SERVICE_ID FROM APPROVAL_RULE R WHERE R.ACTIVE_FLAG='Y' AND "+RULE_SCOPE+" ORDER BY R.RULE_ID DESC FETCH FIRST 200 ROWS ONLY"),
                "accounts",jdbc.queryForList("""
                        SELECT ACCOUNT_ID,ACCOUNT_REF FROM CORPORATE_ACCOUNT WHERE ACTIVE_FLAG='Y'
                        AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')) ORDER BY ACCOUNT_ID
                        """),
                "services",jdbc.queryForList("SELECT SERVICE_ID,SERVICE_NAME FROM SERVICES WHERE ACTIVE_FLAG='Y' ORDER BY SERVICE_ID")));
    }
    public Map<String,Object> rule(long session,String token,long rule) {
        return trusted(session,token,"ANY",()->ruleDetail(rule));
    }
    private Map<String,Object> ruleDetail(long rule) {
        var rows=jdbc.queryForList("SELECT R.RULE_ID,R.RULE_NAME,R.RULE_TYPE,R.MIN_APPROVERS,R.ORDERED_FLAG,R.AUTO_AUTH_ALLOWED,R.SERVICE_ID,R.ACTIVE_FLAG FROM APPROVAL_RULE R WHERE R.RULE_ID=? AND "+RULE_SCOPE,rule);
        if (rows.isEmpty()) throw new SecurityException("Rule access denied");
        return Map.of("rule",rows.getFirst(),"stages",jdbc.queryForList("SELECT STAGE_ORDER,REQUIRED_ROLE,REQUIRED_COUNT FROM APPROVAL_RULE_STAGE WHERE RULE_ID=? ORDER BY STAGE_ORDER",rule),
                "slabs",jdbc.queryForList("""
                        SELECT ACCOUNT_ID,TO_CHAR(MIN_AMOUNT,'FM9999999999999990D00','NLS_NUMERIC_CHARACTERS=''.,''') MIN_AMOUNT,
                        TO_CHAR(MAX_AMOUNT,'FM9999999999999990D00','NLS_NUMERIC_CHARACTERS=''.,''') MAX_AMOUNT,ACTIVE_FLAG
                        FROM APPROVAL_RULE_SLAB WHERE RULE_ID=? ORDER BY SLAB_ID
                        """,rule));
    }
    public List<Map<String,Object>> drafts(long session,String token) {
        return trusted(session,token,"ANY",()->jdbc.queryForList("""
                SELECT DRAFT_ID,BASE_RULE_ID,RULE_NAME,RULE_TYPE,ORDERED_FLAG,AUTO_AUTH_ALLOWED,PROPOSED_BY,DECIDED_BY,STATUS,RESULT_RULE_ID,CREATED_AT
                FROM MC_RULE_DRAFT WHERE ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                ORDER BY DRAFT_ID DESC FETCH FIRST 100 ROWS ONLY
                """));
    }
    public Map<String,Object> draft(long session,String token,long draft) {
        return trusted(session,token,"ANY",()-> {
            var rows=jdbc.queryForList("SELECT DRAFT_ID,BASE_RULE_ID,SERVICE_ID,RULE_NAME,RULE_TYPE,MIN_APPROVERS,ORDERED_FLAG,AUTO_AUTH_ALLOWED,PROPOSED_BY,DECIDED_BY,STATUS,RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=? AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))",draft);
            if (rows.isEmpty()) throw new SecurityException("Draft access denied");
            var row=rows.getFirst();
            Object original=row.get("BASE_RULE_ID")==null ? Map.of() : ruleDetail(((Number)row.get("BASE_RULE_ID")).longValue());
            return Map.of("draft",row,"original",original,
                    "stages",jdbc.queryForList("SELECT STAGE_ORDER,REQUIRED_ROLE,REQUIRED_COUNT FROM MC_RULE_DRAFT_STAGE WHERE DRAFT_ID=? ORDER BY STAGE_ORDER",draft),
                    "slabs",jdbc.queryForList("""
                            SELECT ACCOUNT_ID,TO_CHAR(MIN_AMOUNT,'FM9999999999999990D00','NLS_NUMERIC_CHARACTERS=''.,''') MIN_AMOUNT,
                            TO_CHAR(MAX_AMOUNT,'FM9999999999999990D00','NLS_NUMERIC_CHARACTERS=''.,''') MAX_AMOUNT
                            FROM MC_RULE_DRAFT_SLAB WHERE DRAFT_ID=? ORDER BY SLAB_ORDER
                            """,draft));
        });
    }
    public long propose(long session,String token,Definition definition) {
        return trusted(session,token,"MAKER",()->jdbc.execute((java.sql.Connection connection)-> {
            try (var call=connection.prepareCall("{call MC_RULE_ADMIN_PKG.PROPOSE(?,?,?)}")) {
                if (definition.baseRuleId()==null) call.setNull(1,Types.NUMERIC); else call.setLong(1,definition.baseRuleId());
                String payload=json.writeValueAsString(definition);
                call.setCharacterStream(2,new java.io.StringReader(payload),payload.length());
                call.registerOutParameter(3,Types.NUMERIC);
                call.execute(); return call.getLong(3);
            }
        }));
    }
    public void decide(long session,String token,long draft,boolean approve) {
        trusted(session,token,"CHECKER",()->jdbc.update("BEGIN MC_RULE_ADMIN_PKG.DECIDE(?,?); END;",draft,approve?1:0));
    }
    private <T> T trusted(long session,String token,String role,Supplier<T> action) {
        try { context.establish(session,token); jdbc.update("BEGIN MC_RULE_ADMIN_PKG.CHECK_ACCESS(?); END;",role); return action.get(); }
        finally { context.clear(); }
    }
}
