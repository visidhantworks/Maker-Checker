package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PostingConsoleService {
    private final JdbcTemplate jdbc;
    private final PostingOperatorService operators;
    private final CbsClient cbs;
    private static final String SCOPE="""
            FROM CORPAUTH A JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
            JOIN CORPORATE_ENTITY E ON E.ENTITY_ID=C.ENTITY_ID
            OUTER APPLY (SELECT P.POSTING_ATTEMPT_ID,P.POSTING_STATUS,P.ERROR_CODE,P.CBS_REFERENCE,P.OPERATION_TOKEN,P.OPERATION_EXPIRES_AT
                FROM POSTING_ATTEMPT P WHERE P.AUTH_ID=A.AUTH_ID ORDER BY P.ATTEMPT_NO DESC FETCH FIRST 1 ROW ONLY) P
            WHERE A.AUTH_STATUS='A' AND
            """+PostingOperatorService.ENTITY_SCOPE;
    public PostingConsoleService(JdbcTemplate jdbc,PostingOperatorService operators,CbsClient cbs) {
        this.jdbc=jdbc; this.operators=operators; this.cbs=cbs;
    }
    public Map<String,Object> list(long session,String token,String state,int page) {
        if (page<0 || page>10000 || state==null || !List.of("ALL","NOT_STARTED","FAILED","PENDING","SUCCESS").contains(state))
            throw new IllegalArgumentException("Invalid posting filter");
        return operators.authorized(session,token,null,()->Map.of("demo",cbs.demo(),"items",jdbc.queryForList("""
                SELECT A.AUTH_ID,A.BUSINESS_REF,C.ACCOUNT_REF,A.CR_BY,P.POSTING_ATTEMPT_ID,
                NVL(P.POSTING_STATUS,'NOT_STARTED') POSTING_STATUS,P.ERROR_CODE,P.CBS_REFERENCE
                """+SCOPE+" AND (?='ALL' OR NVL(P.POSTING_STATUS,'NOT_STARTED')=?) ORDER BY A.AUTH_ID DESC OFFSET ? ROWS FETCH NEXT 25 ROWS ONLY",
                state,state,page*25)));
    }
    public Map<String,Object> detail(long session,String token,long auth) {
        return operators.authorized(session,token,auth,()-> {
            var requests=jdbc.queryForList("SELECT A.AUTH_ID,A.BUSINESS_REF,C.ACCOUNT_REF,A.CR_BY,NVL(P.POSTING_STATUS,'NOT_STARTED') POSTING_STATUS "+SCOPE+" AND A.AUTH_ID=?",auth);
            if (requests.isEmpty()) throw new PostingStateException("Only approved requests are available for posting operations");
            var attempts=jdbc.queryForList("""
                    SELECT POSTING_ATTEMPT_ID,ATTEMPT_NO,POSTING_STATUS,CBS_REFERENCE,ERROR_CODE,RETRY_OF_ATTEMPT_ID,STARTED_AT,COMPLETED_AT,
                    CASE WHEN OPERATION_TOKEN IS NOT NULL AND OPERATION_EXPIRES_AT>SYS_EXTRACT_UTC(SYSTIMESTAMP) THEN 1 ELSE 0 END OPERATION_ACTIVE
                    FROM POSTING_ATTEMPT WHERE AUTH_ID=? ORDER BY ATTEMPT_NO DESC FETCH FIRST 100 ROWS ONLY
                    """,auth);
            boolean busy=!attempts.isEmpty() && ((Number)attempts.getFirst().get("OPERATION_ACTIVE")).intValue()==1;
            String status=(String)requests.getFirst().get("POSTING_STATUS");
            return Map.of("request",requests.getFirst(),"attempts",attempts,"demo",cbs.demo(),
                    "canRetry","FAILED".equals(status),"canReconcile","PENDING".equals(status)&&!busy,"busy",busy);
        });
    }
}
