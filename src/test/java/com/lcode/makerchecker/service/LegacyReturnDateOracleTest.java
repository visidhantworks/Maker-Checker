package com.lcode.makerchecker.service;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class LegacyReturnDateOracleTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ReturnedRequestExpiryService expiry;
    @BeforeEach void isolated() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
    }
    private long fixture(boolean synthetic) {
        var config=jdbc.queryForMap("SELECT R.RULE_ID,R.SERVICE_ID,L.SLAB_ID FROM APPROVAL_RULE R JOIN APPROVAL_RULE_SLAB L ON L.RULE_ID=R.RULE_ID WHERE R.ACTIVE_FLAG='Y' AND L.ACCOUNT_ID=1 ORDER BY R.RULE_ID FETCH FIRST 1 ROW ONLY");
        long id=jdbc.execute((java.sql.Connection c)-> {
            try(var call=c.prepareCall("BEGIN INSERT INTO CORPAUTH (CR_BY,SERVICE_ID,BUSINESS_REF,AUTH_STATUS,RULE_SL,DTL_SL,ACCOUNT_ID,AMOUNT,ITER_SL,COMP_STEPS,NXT_STEP) VALUES ('TEST_MAKER_001',?,?,'Q',?,?,1,100,1,0,1) RETURNING AUTH_ID INTO ?; END;")) {
                call.setObject(1,config.get("SERVICE_ID")); call.setString(2,(synthetic?"RESUBMIT-IT-":"BUSINESS-")+UUID.randomUUID());
                call.setObject(3,config.get("RULE_ID")); call.setObject(4,config.get("SLAB_ID"));
                call.registerOutParameter(5,java.sql.Types.NUMERIC); call.execute(); return call.getLong(5);
            }
        });
        jdbc.update("INSERT INTO CORPAUTH_ITERATION (AUTH_ID,ITERATION_NO,ITERATION_STATUS) VALUES (?,1,'Q')",id);
        return id;
    }
    private long iteration(long auth) { return jdbc.queryForObject("SELECT I.ITERATION_ID FROM CORPAUTH_ITERATION I JOIN CORPAUTH A ON A.AUTH_ID=I.AUTH_ID WHERE A.AUTH_ID=? AND I.ITERATION_NO=A.ITER_SL",Long.class,auth); }
    private void review(long auth,String event) {
        jdbc.update("""
                INSERT INTO MC_SECURITY_AUDIT (ACTOR_ID,ENTITY_ID,EVENT_CODE,TARGET_REF,REQ_FROM,USER_AGENT)
                VALUES ('DB_REVIEW:'||SYS_CONTEXT('USERENV','SESSION_USER'),1,?,'AUTH:'||TO_CHAR(?,'TM9')||'/ITER:'||TO_CHAR(?,'TM9'),'INTERNAL','LEGACY_RETURN_REVIEW_TEST')
                """,event,auth,iteration(auth));
    }
    @Test void reviewedLegacyFixturesHaveNoInventedReturnDates() {
        assertFalse(expiry.unresolvedReturnedRequestIds().contains(45L));
        assertFalse(expiry.unresolvedReturnedRequestIds().contains(46L));
        for(long auth:new long[]{45,46}) {
            assertEquals("Q",jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?",String.class,auth));
            assertNull(jdbc.queryForObject("SELECT RETURNED_AT FROM CORPAUTH WHERE AUTH_ID=?",java.sql.Timestamp.class,auth));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM MC_SECURITY_AUDIT WHERE EVENT_CODE='LEGACY_RETURN_FIXTURE_EXEMPT' AND TARGET_REF=?",Integer.class,"AUTH:"+auth+"/ITER:"+iteration(auth)));
        }
    }
    @Test void unreviewedMissingDateBlocksBothBatchesBeforeStateChanges() {
        long unknown=fixture(false),due=fixture(false);
        jdbc.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-INTERVAL '8' DAY WHERE AUTH_ID=?",due);
        assertTrue(expiry.unresolvedReturnedRequestIds().contains(unknown));
        assertThrows(IllegalStateException.class,()->expiry.expireDueRequests(7));
        assertThrows(IllegalStateException.class,()->expiry.warnDueRequests(7));
        assertEquals("Q",jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?",String.class,due));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID IN (?,?)",Integer.class,unknown,due));
    }
    @Test void reviewedSyntheticIterationIsNotExpiredFromCreationTime() {
        long auth=fixture(true); review(auth,"LEGACY_RETURN_FIXTURE_EXEMPT");
        jdbc.update("UPDATE CORPAUTH SET CREATED_AT=LOCALTIMESTAMP-INTERVAL '30' DAY WHERE AUTH_ID=?",auth);
        jdbc.update("UPDATE CORPAUTH_ITERATION SET STARTED_AT=LOCALTIMESTAMP-INTERVAL '30' DAY WHERE AUTH_ID=?",auth);
        assertFalse(expiry.unresolvedReturnedRequestIds().contains(auth));
        expiry.expireDueRequests(7); expiry.warnDueRequests(7);
        assertEquals("Q",jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?",String.class,auth));
        assertNull(jdbc.queryForObject("SELECT RETURNED_AT FROM CORPAUTH WHERE AUTH_ID=?",java.sql.Timestamp.class,auth));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=?",Integer.class,auth));
    }
    @Test void exceptionCannotCoverAnOrdinaryBusinessRecord() {
        long auth=fixture(false); review(auth,"LEGACY_RETURN_FIXTURE_EXEMPT");
        assertTrue(expiry.unresolvedReturnedRequestIds().contains(auth));
    }
    @Test void genuineReturnHistoryInvalidatesSyntheticException() {
        long auth=fixture(true); review(auth,"LEGACY_RETURN_FIXTURE_EXEMPT");
        jdbc.update("INSERT INTO CORPAUTHACTIONS (ITERATION_ID,ACTOR_ID,ACTION_CODE,REMARKS) VALUES (?,'TEST_CHECKER_001','Q','Actual checker return evidence')",iteration(auth));
        assertTrue(expiry.unresolvedReturnedRequestIds().contains(auth));
    }
    @Test void laterIterationNeedsItsOwnRealReturnDate() {
        long auth=fixture(true); review(auth,"LEGACY_RETURN_FIXTURE_EXEMPT");
        jdbc.update("UPDATE CORPAUTH SET AUTH_STATUS='P',ITER_SL=2 WHERE AUTH_ID=?",auth);
        jdbc.update("INSERT INTO CORPAUTH_ITERATION (AUTH_ID,ITERATION_NO,ITERATION_STATUS) VALUES (?,2,'Q')",auth);
        jdbc.update("UPDATE CORPAUTH SET AUTH_STATUS='Q' WHERE AUTH_ID=?",auth);
        assertNotNull(jdbc.queryForObject("SELECT RETURNED_AT FROM CORPAUTH WHERE AUTH_ID=?",java.sql.Timestamp.class,auth));
        jdbc.update("UPDATE CORPAUTH SET RETURNED_AT=NULL WHERE AUTH_ID=?",auth);
        assertTrue(expiry.unresolvedReturnedRequestIds().contains(auth));
        jdbc.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-INTERVAL '8' DAY WHERE AUTH_ID=?",auth);
        expiry.expireDueRequests(7);
        assertEquals("E",jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?",String.class,auth));
    }
    @Test void revocationRestoresTheReadinessBlockWithoutEditingAudit() {
        long auth=fixture(true); review(auth,"LEGACY_RETURN_FIXTURE_EXEMPT");
        review(auth,"LEGACY_RETURN_EXEMPT_REVOKED");
        assertTrue(expiry.unresolvedReturnedRequestIds().contains(auth));
    }
    @Test void validDatedReturnsStillExpireWithOneAuditAndNotification() {
        long auth=fixture(false);
        jdbc.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-INTERVAL '8' DAY WHERE AUTH_ID=?",auth);
        expiry.expireDueRequests(7); expiry.expireDueRequests(7);
        assertEquals("E",jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?",String.class,auth));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='E'",Integer.class,iteration(auth)));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_EXPIRED'",Integer.class,auth));
    }
}
