package com.lcode.makerchecker.service;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class WorkspaceService {
    private final JdbcTemplate jdbc;
    private final TrustedContextTransactionService context;
    private final org.springframework.core.env.Environment environment;
    // Every request read uses current entity and account permissions, including detail reads.
    private static final String SCOPE = """
            FROM CORPAUTH A JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
            WHERE C.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')) AND C.ACTIVE_FLAG='Y'
            AND EXISTS (SELECT 1 FROM USER_ACCOUNT_ROLE L JOIN WORKFLOW_ROLE W ON W.ROLE_ID=L.ROLE_ID
                WHERE L.ACCOUNT_ID=A.ACCOUNT_ID AND L.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                AND L.ACTIVE_FLAG='Y' AND (W.ROLE_CODE='V'
                    OR (W.ROLE_CODE IN ('M','MC') AND A.CR_BY=L.USER_ID)
                    OR (W.ROLE_CODE IN ('C','MC') AND EXISTS (SELECT 1 FROM CORPAUTHQ Q
                        JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=Q.ITERATION_ID
                        WHERE I.AUTH_ID=A.AUTH_ID AND Q.CHECKER_ID=L.USER_ID))))
            """;
    public WorkspaceService(JdbcTemplate jdbc, TrustedContextTransactionService context,org.springframework.core.env.Environment environment) {
        this.jdbc=jdbc; this.context=context; this.environment=environment;
    }
    public Map<String,Object> capabilities(long session,String token) {
        return trusted(session,token,()-> {
            var roles=jdbc.queryForList("""
                    SELECT DISTINCT W.ROLE_CODE FROM USER_ACCOUNT_ROLE L JOIN WORKFLOW_ROLE W ON W.ROLE_ID=L.ROLE_ID
                    JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=L.ACCOUNT_ID
                    WHERE L.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID') AND L.ACTIVE_FLAG='Y'
                    AND C.ACTIVE_FLAG='Y' AND C.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                    """,String.class);
            var office=jdbc.queryForList("""
                    SELECT ROLE_CODE FROM MC_BACKOFFICE_ROLE WHERE USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')) AND ACTIVE_FLAG='Y'
                    """,String.class);
            return Map.of("canMake",roles.contains("M")||roles.contains("MC"),
                    "canCheck",roles.contains("C")||roles.contains("MC"),"backofficeRoles",office,
                    "demoDevices",environment.acceptsProfiles(org.springframework.core.env.Profiles.of("dev & !prod & !production")));
        });
    }
    public List<Map<String,Object>> requests(long session,String token,String status,int page) {
        if (page<0 || page>10000 || !status.matches("[PAQRXE]?")) throw new IllegalArgumentException("Invalid request filter");
        return trusted(session,token,()->jdbc.queryForList("""
                SELECT A.AUTH_ID,A.BUSINESS_REF,A.AUTH_STATUS,A.AMOUNT,A.CR_BY,A.ITER_SL,A.CREATED_AT,C.ACCOUNT_REF
                """+SCOPE+" AND (? IS NULL OR A.AUTH_STATUS=?) ORDER BY A.AUTH_ID DESC OFFSET ? ROWS FETCH NEXT 25 ROWS ONLY",
                status,status,page*25));
    }
    public Map<String,Object> detail(long session,String token,long auth) {
        return trusted(session,token,()-> {
            var rows=jdbc.queryForList("SELECT A.AUTH_ID,A.BUSINESS_REF,A.AUTH_STATUS,A.AMOUNT,A.CR_BY,A.ITER_SL,A.RETURNED_AT,C.ACCOUNT_REF "+SCOPE+" AND A.AUTH_ID=?",auth);
            if (rows.isEmpty()) throw new SecurityException("Request access denied");
            var history=jdbc.queryForList("""
                    SELECT I.ITERATION_NO,X.ACTION_CODE,X.ACTOR_ID,X.REMARKS,X.CREATED_AT
                    FROM CORPAUTH_AUDIT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID
                    WHERE I.AUTH_ID=? ORDER BY X.CREATED_AT,X.AUDIT_ID FETCH FIRST 500 ROWS ONLY
                    """,auth);
            var chats=jdbc.queryForList("""
                    SELECT I.ITERATION_NO,X.SENDER_ID,X.MESSAGE_TYPE,X.MESSAGE_TEXT,X.CREATED_AT
                    FROM CORPAUTH_CHAT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID
                    WHERE I.AUTH_ID=? AND (
                        EXISTS (SELECT 1 FROM CORPAUTH A WHERE A.AUTH_ID=I.AUTH_ID
                            AND A.CR_BY=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID'))
                        OR EXISTS (SELECT 1 FROM CORPAUTHQ Q WHERE Q.ITERATION_ID=I.ITERATION_ID
                            AND Q.CHECKER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID'))
                        OR EXISTS (SELECT 1 FROM CORPAUTHACTIONS D WHERE D.ITERATION_ID=I.ITERATION_ID
                            AND D.ACTOR_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')))
                    ORDER BY X.CREATED_AT,X.MESSAGE_ID FETCH FIRST 500 ROWS ONLY
                    """,auth);
            var posting=jdbc.queryForList("""
                    SELECT ATTEMPT_NO,POSTING_STATUS,CBS_REFERENCE,ERROR_CODE,STARTED_AT,COMPLETED_AT
                    FROM POSTING_ATTEMPT WHERE AUTH_ID=? ORDER BY ATTEMPT_NO DESC FETCH FIRST 100 ROWS ONLY
                    """,auth);
            return Map.of("request",rows.getFirst(),"history",history,"conversation",chats,"posting",posting);
        });
    }
    private <T> T trusted(long session,String token,Supplier<T> operation) {
        try { context.establish(session,token); return operation.get(); }
        finally { context.clear(); }
    }
}
