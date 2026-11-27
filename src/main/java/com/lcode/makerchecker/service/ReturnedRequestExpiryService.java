package com.lcode.makerchecker.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReturnedRequestExpiryService {
    private final JdbcTemplate jdbc;
    public ReturnedRequestExpiryService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public java.util.List<Long> unresolvedReturnedRequestIds() {
        // A reviewed exception belongs to one synthetic iteration, never to the request forever.
        return jdbc.queryForList("""
                SELECT A.AUTH_ID FROM CORPAUTH A WHERE A.AUTH_STATUS='Q' AND A.RETURNED_AT IS NULL
                AND NOT EXISTS (
                    SELECT 1 FROM CORPAUTH_ITERATION I JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
                    JOIN MC_SECURITY_AUDIT R ON R.ENTITY_ID=C.ENTITY_ID
                    WHERE I.AUTH_ID=A.AUTH_ID AND I.ITERATION_NO=A.ITER_SL AND I.ITERATION_STATUS='Q'
                    AND A.ITER_SL=1 AND A.COMP_STEPS=0 AND A.BUSINESS_REF LIKE 'RESUBMIT-IT-%'
                    AND R.EVENT_CODE='LEGACY_RETURN_FIXTURE_EXEMPT'
                    AND R.TARGET_REF='AUTH:'||TO_CHAR(A.AUTH_ID,'TM9')||'/ITER:'||TO_CHAR(I.ITERATION_ID,'TM9')
                    AND NOT EXISTS (SELECT 1 FROM MC_SECURITY_AUDIT V WHERE V.ENTITY_ID=R.ENTITY_ID
                        AND V.TARGET_REF=R.TARGET_REF AND V.EVENT_CODE='LEGACY_RETURN_EXEMPT_REVOKED' AND V.EVENT_ID>R.EVENT_ID)
                    AND NOT EXISTS (SELECT 1 FROM CORPAUTHACTIONS X WHERE X.ITERATION_ID=I.ITERATION_ID)
                    AND NOT EXISTS (SELECT 1 FROM CORPAUTH_AUDIT X WHERE X.ITERATION_ID=I.ITERATION_ID)
                    AND NOT EXISTS (SELECT 1 FROM CORPAUTH_CHAT X WHERE X.ITERATION_ID=I.ITERATION_ID)
                    AND NOT EXISTS (SELECT 1 FROM CORPAUTHQ X WHERE X.ITERATION_ID=I.ITERATION_ID)
                    AND NOT EXISTS (SELECT 1 FROM POSTING_ATTEMPT X WHERE X.AUTH_ID=A.AUTH_ID)
                ) ORDER BY A.AUTH_ID FETCH FIRST 100 ROWS ONLY
                """, Long.class);
    }

    private void requireReviewedReturnDates() {
        var unresolved=unresolvedReturnedRequestIds();
        if (!unresolved.isEmpty()) throw new IllegalStateException("Expiry blocked: returned requests need date review: "+unresolved);
    }

    @Transactional(rollbackFor = Exception.class)
    public int expireDueRequests(int returnedOpenDays) {
        validateDays(returnedOpenDays);
        requireReviewedReturnDates();
        var due = jdbc.queryForList("""
                SELECT AUTH_ID FROM CORPAUTH WHERE AUTH_STATUS='Q'
                AND RETURNED_AT <= LOCALTIMESTAMP - NUMTODSINTERVAL(?, 'DAY')
                AND ROWNUM<=100 FOR UPDATE SKIP LOCKED
                """, Long.class, returnedOpenDays);
        for (long auth : due) {
            jdbc.update("UPDATE CORPAUTH SET AUTH_STATUS='E' WHERE AUTH_ID=? AND AUTH_STATUS='Q'", auth);
            jdbc.update("""
                    INSERT INTO CORPAUTH_AUDIT (ITERATION_ID,ACTOR_ID,ACTION_CODE,REMARKS,REQ_FROM)
                    SELECT I.ITERATION_ID,'SYSTEM','E','Returned request expired','SYSTEM'
                    FROM CORPAUTH_ITERATION I JOIN CORPAUTH A ON A.AUTH_ID=I.AUTH_ID
                    WHERE A.AUTH_ID=? AND I.ITERATION_NO=A.ITER_SL
                    """, auth);
            jdbc.update("""
                    UPDATE CORPAUTH_ITERATION SET ITERATION_STATUS='E',ENDED_AT=LOCALTIMESTAMP
                    WHERE AUTH_ID=? AND ITERATION_NO=(SELECT ITER_SL FROM CORPAUTH WHERE AUTH_ID=?)
                    """, auth, auth);
            notifyMaker(auth, "RETURN_EXPIRED");
        }
        return due.size();
    }

    @Transactional(rollbackFor = Exception.class)
    public int warnDueRequests(int returnedOpenDays) {
        validateDays(returnedOpenDays);
        requireReviewedReturnDates();
        var due = jdbc.queryForList("""
                SELECT A.AUTH_ID FROM CORPAUTH A WHERE A.AUTH_STATUS='Q'
                AND A.RETURNED_AT <= LOCALTIMESTAMP - NUMTODSINTERVAL(?, 'DAY')
                AND A.RETURNED_AT > LOCALTIMESTAMP - NUMTODSINTERVAL(?, 'DAY')
                AND NOT EXISTS (SELECT 1 FROM MC_RETURN_WARNING W JOIN CORPAUTH_ITERATION I
                    ON I.ITERATION_ID=W.ITERATION_ID WHERE I.AUTH_ID=A.AUTH_ID AND I.ITERATION_NO=A.ITER_SL)
                AND ROWNUM<=100 FOR UPDATE SKIP LOCKED
                """, Long.class, Math.max(0, returnedOpenDays - 2), returnedOpenDays);
        for (long auth : due) {
            jdbc.update("""
                    INSERT INTO MC_RETURN_WARNING (ITERATION_ID)
                    SELECT I.ITERATION_ID FROM CORPAUTH_ITERATION I JOIN CORPAUTH A ON A.AUTH_ID=I.AUTH_ID
                    WHERE A.AUTH_ID=? AND I.ITERATION_NO=A.ITER_SL
                    """, auth);
            notifyMaker(auth, "RETURN_WARNING");
        }
        return due.size();
    }

    private void notifyMaker(long auth, String event) {
        jdbc.update("""
                INSERT INTO NOTIFICATION (AUTH_ID,RECIPIENT_ID,EVENT_TYPE,CHANNEL)
                SELECT AUTH_ID,CR_BY,?,'IN_APP' FROM CORPAUTH WHERE AUTH_ID=?
                """, event, auth);
    }

    private void validateDays(int days) {
        if (days < 2 || days > 365) throw new IllegalArgumentException("Returned expiry must be 2-365 days");
    }
}
