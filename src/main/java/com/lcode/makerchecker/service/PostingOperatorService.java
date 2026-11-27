package com.lcode.makerchecker.service;

import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation=Propagation.MANDATORY)
public class PostingOperatorService {
    private final JdbcTemplate jdbc;
    private final TrustedContextTransactionService context;
    static final String ENTITY_SCOPE = """
            C.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')) AND C.ACTIVE_FLAG='Y'
            AND E.ACTIVE_FLAG='Y' AND E.CUSTOMER_CODE=SYS_CONTEXT('MC_TRUSTED_CTX','CUSTOMER_CODE')
            """;
    public PostingOperatorService(JdbcTemplate jdbc,TrustedContextTransactionService context) { this.jdbc=jdbc; this.context=context; }

    public <T> T authorized(long session,String token,Long auth,Supplier<T> action) {
        try {
            context.establish(session,token);
            Integer allowed=jdbc.queryForObject("""
                    SELECT COUNT(*) FROM MC_BACKOFFICE_ROLE R JOIN USER_ENTITY U ON U.USER_ID=R.USER_ID AND U.ENTITY_ID=R.ENTITY_ID
                    JOIN APP_USER A ON A.USER_ID=R.USER_ID
                    WHERE R.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND R.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                    AND R.ROLE_CODE='CHECKER' AND R.ACTIVE_FLAG='Y' AND U.ACTIVE_FLAG='Y' AND A.USER_STATUS='A'
                    """,Integer.class);
            if (allowed==null || allowed==0) throw new SecurityException("Back-office checker permission required");
            if (auth!=null) {
                Integer count=jdbc.queryForObject("""
                        SELECT COUNT(*) FROM CORPAUTH A JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
                        JOIN CORPORATE_ENTITY E ON E.ENTITY_ID=C.ENTITY_ID WHERE A.AUTH_ID=? AND
                        """+ENTITY_SCOPE,Integer.class,auth);
                if (count==null || count==0) throw new SecurityException("Posting access denied");
            }
            return action.get();
        } finally { context.clear(); }
    }

    public void audit(String event,long auth,long attempt) {
        jdbc.update("""
                INSERT INTO MC_SECURITY_AUDIT (ACTOR_ID,ENTITY_ID,EVENT_CODE,TARGET_REF,REQ_FROM,CLIENT_IP,USER_AGENT,SESSION_ID_HASH)
                SELECT SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID'),TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')),?,?,S.CHANNEL,
                SYS_CONTEXT('MC_HTTP_AUDIT_CTX','CLIENT_IP'),SYS_CONTEXT('MC_HTTP_AUDIT_CTX','USER_AGENT',500),S.SESSION_ID_HASH
                FROM USER_SESSION S WHERE S.SESSION_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','SESSION_ID'))
                """,event,"POSTING:"+auth+":"+attempt);
    }
}
