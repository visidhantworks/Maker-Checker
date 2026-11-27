package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class BackofficeSecurityOracleTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BackofficeSecurityService service;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService random;
    long makerSession, checkerSession, rule;
    int stage, count;
    String makerToken, checkerToken;
    private static final String MAKER="TEST_CHECKER_002", CHECKER="TEST_MAKER_001";

    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
        jdbc.update("UPDATE APP_USER SET USER_STATUS='A',FAILED_TPIN_ATTEMPTS=0 WHERE USER_ID IN (?,?)",MAKER,CHECKER);
        jdbc.update("DELETE FROM MC_BACKOFFICE_ROLE WHERE USER_ID IN (?,?)",MAKER,CHECKER);
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,1,'MAKER')",MAKER);
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,1,'CHECKER')",CHECKER);
        makerToken=random.generateToken(); checkerToken=random.generateToken();
        makerSession=sessions.createSession(MAKER,1,"WEB",makerToken,random.generateSalt()).longValue();
        checkerSession=sessions.createSession(CHECKER,1,"WEB",checkerToken,random.generateSalt()).longValue();
        Map<String,Object> row=jdbc.queryForMap("""
                SELECT R.RULE_ID,S.STAGE_ORDER,S.REQUIRED_COUNT FROM APPROVAL_RULE R
                JOIN APPROVAL_RULE_STAGE S ON S.RULE_ID=R.RULE_ID WHERE R.ACTIVE_FLAG='Y'
                AND EXISTS (SELECT 1 FROM APPROVAL_RULE_SLAB L JOIN CORPORATE_ACCOUNT A ON A.ACCOUNT_ID=L.ACCOUNT_ID
                    WHERE L.RULE_ID=R.RULE_ID AND A.ENTITY_ID=1)
                ORDER BY R.RULE_ID,S.STAGE_ORDER FETCH FIRST 1 ROW ONLY
                """);
        rule=((Number)row.get("RULE_ID")).longValue(); stage=((Number)row.get("STAGE_ORDER")).intValue();
        count=((Number)row.get("REQUIRED_COUNT")).intValue();
    }

    @Test void approvalCreatesNewVersionAndKeepsOriginalStages() {
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        assertEquals(count,required(rule));
        service.decide(checkerSession,checkerToken,id,true);
        long replacement=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_CHANGE WHERE CHANGE_ID=?",Long.class,id);
        assertNotEquals(rule,replacement);
        assertEquals(count,required(rule));
        assertEquals(count+1,required(replacement));
        assertEquals("N",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,rule));
        assertEquals("Y",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,replacement));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM MC_SECURITY_AUDIT WHERE TARGET_REF=? AND EVENT_CODE IN ('RULE_PROPOSED','RULE_APPROVED')",Integer.class,String.valueOf(id)));
        assertThrows(RuntimeException.class,()->service.decide(checkerSession,checkerToken,id,true));
    }

    @Test void countOnlyCopyPreservesUnorderedCustomMode() {
        jdbc.update("UPDATE APPROVAL_RULE SET RULE_TYPE='C',ORDERED_FLAG='N' WHERE RULE_ID=?",rule);
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        service.decide(checkerSession,checkerToken,id,true);
        long replacement=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_CHANGE WHERE CHANGE_ID=?",Long.class,id);
        assertEquals("N",jdbc.queryForObject("SELECT ORDERED_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,replacement));
        assertEquals("C",jdbc.queryForObject("SELECT RULE_TYPE FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,replacement));
    }

    @Test void selfApprovalRemainsForbiddenEvenWithBothRoles() {
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,1,'CHECKER')",MAKER);
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        assertThrows(RuntimeException.class,()->service.decide(makerSession,makerToken,id,true));
        assertEquals("PENDING",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_CHANGE WHERE CHANGE_ID=?",String.class,id));
    }

    @Test void rejectionDoesNotChangeActiveRule() {
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        service.decide(checkerSession,checkerToken,id,false);
        assertEquals(count,required(rule));
        assertEquals("REJECTED",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_CHANGE WHERE CHANGE_ID=?",String.class,id));
    }

    @Test void roleRevocationIsEffectiveOnTheNextAction() {
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        jdbc.update("UPDATE MC_BACKOFFICE_ROLE SET ACTIVE_FLAG='N' WHERE USER_ID=?",CHECKER);
        assertThrows(RuntimeException.class,()->service.decide(checkerSession,checkerToken,id,true));
        assertThrows(SecurityException.class,()->service.changes(checkerSession,checkerToken));
    }

    @Test void staleProposalCannotReplaceNewerApprovedVersion() {
        long first=service.propose(makerSession,makerToken,rule,stage,count+1);
        long second=service.propose(makerSession,makerToken,rule,stage,count+2);
        service.decide(checkerSession,checkerToken,first,true);
        assertThrows(RuntimeException.class,()->service.decide(checkerSession,checkerToken,second,true));
    }

    @Test void unlockPreservesPasswordAndPinButRevokesOldSessions() {
        Map<String,Object> before=jdbc.queryForMap("SELECT PASSWORD_HASH,TPIN_HASH FROM APP_USER WHERE USER_ID=?",MAKER);
        jdbc.update("UPDATE APP_USER SET USER_STATUS='L',FAILED_TPIN_ATTEMPTS=5 WHERE USER_ID=?",MAKER);
        service.unlock(checkerSession,checkerToken,MAKER);
        assertEquals(before,jdbc.queryForMap("SELECT PASSWORD_HASH,TPIN_HASH FROM APP_USER WHERE USER_ID=?",MAKER));
        assertEquals("A",jdbc.queryForObject("SELECT USER_STATUS FROM APP_USER WHERE USER_ID=?",String.class,MAKER));
        assertNull(jdbc.queryForObject("SELECT SESSION_SALT FROM USER_SESSION WHERE SESSION_ID=?",String.class,makerSession));
        assertThrows(RuntimeException.class,()->service.unlock(checkerSession,checkerToken,CHECKER));
    }

    @Test void securityAuditIsAppendOnly() {
        long id=service.propose(makerSession,makerToken,rule,stage,count+1);
        assertThrows(RuntimeException.class,()->jdbc.update("DELETE FROM MC_SECURITY_AUDIT WHERE TARGET_REF=?",String.valueOf(id)));
    }
    private int required(long id) { return jdbc.queryForObject("SELECT REQUIRED_COUNT FROM APPROVAL_RULE_STAGE WHERE RULE_ID=? AND STAGE_ORDER=?",Integer.class,id,stage); }
}
