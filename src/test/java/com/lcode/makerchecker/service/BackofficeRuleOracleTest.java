package com.lcode.makerchecker.service;

import com.lcode.makerchecker.controller.BackofficeRuleController.Definition;
import com.lcode.makerchecker.controller.BackofficeRuleController.Slab;
import com.lcode.makerchecker.controller.BackofficeRuleController.Stage;
import com.lcode.makerchecker.repository.SessionRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class BackofficeRuleOracleTest {
    @Autowired BackofficeRuleService rules;
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired BackofficeSecurityService legacyRules;
    long maker,checker,outsider,base,service,account;
    String mt,ct,ot;
    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
        mt=tokens.generateToken(); ct=tokens.generateToken(); ot=tokens.generateToken();
        maker=sessions.createSession("TEST_CHECKER_002",1,"WEB",mt,tokens.generateSalt()).longValue();
        checker=sessions.createSession("TEST_MAKER_001",1,"WEB",ct,tokens.generateSalt()).longValue();
        outsider=sessions.createSession("TEST_CHECKER_001",1,"WEB",ot,tokens.generateSalt()).longValue();
        jdbc.update("DELETE FROM MC_BACKOFFICE_ROLE WHERE USER_ID IN ('TEST_CHECKER_002','TEST_MAKER_001','TEST_CHECKER_001')");
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES ('TEST_CHECKER_002',1,'MAKER')");
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES ('TEST_MAKER_001',1,'CHECKER')");
        var catalog=rules.catalog(maker,mt);
        var row=rows(catalog, "rules").getFirst();
        base=((Number)row.get("RULE_ID")).longValue(); service=((Number)row.get("SERVICE_ID")).longValue();
        account=((Number)rows(catalog, "accounts").getFirst().get("ACCOUNT_ID")).longValue();
    }
    private static List<Map<?, ?>> rows(Map<String, Object> result, String key) {
        return ((List<?>) result.get(key)).stream().<Map<?, ?>>map(row -> (Map<?, ?>) row).toList();
    }
    private Definition definition(String type,String ordered) {
        var source=rules.rule(maker,mt,base);
        var slabs=rows(source, "slabs").stream().filter(s->"Y".equals(s.get("ACTIVE_FLAG")))
                .map(s->new Slab(((Number)s.get("ACCOUNT_ID")).longValue(),new BigDecimal((String)s.get("MIN_AMOUNT")),
                        s.get("MAX_AMOUNT")==null?null:new BigDecimal((String)s.get("MAX_AMOUNT")))).toList();
        return new Definition(base,service,"Edited rule",type,"M".equals(type)?2:1,ordered,List.of(new Stage("C",1)),slabs);
    }
    @ParameterizedTest @CsvSource({"O,N","S,N","M,N","A,N","C,Y","C,N"})
    void approvalCopiesEachRuleTypeAndPreservesOriginal(String type,String ordered) {
        var original=rules.rule(maker,mt,base);
        long id=rules.propose(maker,mt,definition(type,ordered));
        assertEquals("Y",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
        rules.decide(checker,ct,id,true);
        long replacement=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",Long.class,id);
        var current=rules.rule(checker,ct,replacement);
        assertEquals(type,((Map<?,?>)current.get("rule")).get("RULE_TYPE"));
        assertEquals(ordered,((Map<?,?>)current.get("rule")).get("ORDERED_FLAG"));
        assertEquals(original.get("stages"),rules.rule(checker,ct,base).get("stages"));
        assertEquals(original.get("slabs"),rules.rule(checker,ct,base).get("slabs"));
        assertEquals("N",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,id,true));
    }
    @Test void customStageOrderAndCountsAreCopiedExactly() {
        var d=definition("C","N");
        long id=rules.propose(maker,mt,new Definition(base,service,d.name(),d.type(),1,"N",List.of(new Stage("MC",2),new Stage("C",3)),d.slabs()));
        rules.decide(checker,ct,id,true);
        long result=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",Long.class,id);
        var rows=rows(rules.rule(checker,ct,result), "stages");
        assertEquals("MC",rows.get(0).get("REQUIRED_ROLE")); assertEquals(2,((Number)rows.get(0).get("REQUIRED_COUNT")).intValue());
        assertEquals("C",rows.get(1).get("REQUIRED_ROLE")); assertEquals(2,((Number)rows.get(1).get("STAGE_ORDER")).intValue());
    }
    @Test void selfApprovalAndUnauthorizedUsersAreDenied() {
        long id=rules.propose(maker,mt,definition("O","N"));
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES ('TEST_CHECKER_002',1,'CHECKER')");
        assertThrows(RuntimeException.class,()->rules.decide(maker,mt,id,true));
        assertThrows(RuntimeException.class,()->rules.catalog(outsider,ot));
        assertThrows(RuntimeException.class,()->rules.propose(checker,ct,definition("O","N")));
        assertThrows(RuntimeException.class,()->rules.decide(outsider,ot,id,true));
    }
    @Test void staleAndRevokedApprovalsAreDenied() {
        long first=rules.propose(maker,mt,definition("O","N")), second=rules.propose(maker,mt,definition("A","N"));
        rules.decide(checker,ct,first,true);
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,second,true));
        jdbc.update("UPDATE MC_BACKOFFICE_ROLE SET ACTIVE_FLAG='N' WHERE USER_ID='TEST_MAKER_001'");
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,second,false));
    }
    @Test void changedBaseContentIsDetectedEvenWhenStillActive() {
        long id=rules.propose(maker,mt,definition("O","N"));
        jdbc.update("UPDATE APPROVAL_RULE SET ORDERED_FLAG=CASE ORDERED_FLAG WHEN 'Y' THEN 'N' ELSE 'Y' END WHERE RULE_ID=?",base);
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,id,true));
        assertEquals("PENDING",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",String.class,id));
    }
    @Test void rejectionLeavesOriginalRuleActiveAndAuditIsRecorded() {
        long id=rules.propose(maker,mt,definition("O","N"));
        rules.decide(checker,ct,id,false);
        assertEquals("Y",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
        assertEquals("REJECTED",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",String.class,id));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM MC_SECURITY_AUDIT WHERE TARGET_REF=?",Integer.class,"DRAFT:"+id));
    }
    @Test void overlappingSlabsAndInvalidModesDoNotLeaveDrafts() {
        var d=definition("C","Y");
        int before=jdbc.queryForObject("SELECT COUNT(*) FROM MC_RULE_DRAFT",Integer.class);
        var overlap=List.of(new Slab(account,new BigDecimal("0"),new BigDecimal("100")),new Slab(account,new BigDecimal("100"),null));
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,new Definition(base,service,d.name(),"C",1,"Y",d.stages(),overlap)));
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,definition("O","Y")));
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,new Definition(base,service,d.name(),"S",1,"N",List.of(new Stage("C",1),new Stage("MC",1)),d.slabs())));
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM MC_RULE_DRAFT",Integer.class));
    }
    @Test void createNewRuleRechecksConflictsAtApproval() {
        long newService=newService();
        var d=new Definition(null,newService,"New rule","O",1,"N",List.of(new Stage("C",1)),List.of(new Slab(account,BigDecimal.ZERO,null)));
        long first=rules.propose(maker,mt,d), second=rules.propose(maker,mt,d);
        rules.decide(checker,ct,first,true);
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,second,true));
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,d));
        assertEquals("PENDING",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",String.class,second));
    }
    @Test void otherEntityAccountsAndSharedRulesAreDenied() {
        long foreignEntity=jdbc.queryForObject("SELECT NVL(MAX(ENTITY_ID),0)+1 FROM CORPORATE_ENTITY",Long.class);
        jdbc.update("INSERT INTO CORPORATE_ENTITY (ENTITY_ID,ENTITY_CODE,ENTITY_NAME,CUSTOMER_CODE) VALUES (?,?,'Other entity',?)",foreignEntity,"E"+UUID.randomUUID(),"C"+UUID.randomUUID());
        long foreignAccount=jdbc.queryForObject("SELECT NVL(MAX(ACCOUNT_ID),0)+1 FROM CORPORATE_ACCOUNT",Long.class);
        jdbc.update("INSERT INTO CORPORATE_ACCOUNT (ACCOUNT_ID,ENTITY_ID,ACCOUNT_REF,ACCOUNT_TYPE) VALUES (?,?,?,'CURRENT')",foreignAccount,foreignEntity,"BO"+UUID.randomUUID());
        var d=definition("O","N");
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,new Definition(base,service,d.name(),d.type(),1,"N",d.stages(),List.of(new Slab(foreignAccount,BigDecimal.ZERO,null)))));
        jdbc.update("INSERT INTO APPROVAL_RULE_SLAB (RULE_ID,ACCOUNT_ID,MIN_AMOUNT) VALUES (?,?,0)",base,foreignAccount);
        assertThrows(SecurityException.class,()->rules.rule(maker,mt,base));
        assertThrows(RuntimeException.class,()->rules.propose(maker,mt,d));
    }
    @Test void newRulesDoNotRewriteExistingIterationSnapshots() {
        var before=jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE ORDER BY ITERATION_ID,STAGE_ORDER");
        long id=rules.propose(maker,mt,definition("C","N")); rules.decide(checker,ct,id,true);
        assertEquals(before,jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE ORDER BY ITERATION_ID,STAGE_ORDER"));
    }
    @Test void automaticPermissionOnlyActivatesAfterIndependentBackofficeApproval() {
        var d=definition("O","N");
        long id=rules.propose(maker,mt,new Definition(base,service,d.name(),d.type(),d.minApprovers(),d.orderedFlag(),d.stages(),d.slabs(),"Y"));
        assertEquals("N",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
        assertEquals("Y",((Map<?,?>)rules.draft(checker,ct,id).get("draft")).get("AUTO_AUTH_ALLOWED"));
        assertThrows(RuntimeException.class,()->rules.decide(maker,mt,id,true));
        rules.decide(checker,ct,id,true);
        long replacement=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",Long.class,id);
        assertEquals("Y",((Map<?,?>)rules.rule(checker,ct,replacement).get("rule")).get("AUTO_AUTH_ALLOWED"));
        assertEquals("N",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
    }
    @Test void omittedAutomaticPermissionPreservesTheExistingRuleFlag() {
        jdbc.update("UPDATE APPROVAL_RULE SET AUTO_AUTH_ALLOWED='Y' WHERE RULE_ID=?",base);
        long id=rules.propose(maker,mt,definition("O","N"));
        rules.decide(checker,ct,id,true);
        assertEquals("Y",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM APPROVAL_RULE WHERE RULE_ID=(SELECT RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=?)",String.class,id));
    }
    @Test void rejectedAutomaticPermissionDoesNotChangeTheActiveRule() {
        var d=definition("O","N");
        long id=rules.propose(maker,mt,new Definition(base,service,d.name(),d.type(),d.minApprovers(),d.orderedFlag(),d.stages(),d.slabs(),"Y"));
        rules.decide(checker,ct,id,false);
        assertEquals("N",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
        assertEquals("Y",jdbc.queryForObject("SELECT ACTIVE_FLAG FROM APPROVAL_RULE WHERE RULE_ID=?",String.class,base));
    }
    @Test void automaticPermissionChangesInvalidateStaleDrafts() {
        long id=rules.propose(maker,mt,definition("O","N"));
        jdbc.update("UPDATE APPROVAL_RULE SET AUTO_AUTH_ALLOWED='Y' WHERE RULE_ID=?",base);
        assertThrows(RuntimeException.class,()->rules.decide(checker,ct,id,true));
        assertEquals("PENDING",jdbc.queryForObject("SELECT STATUS FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",String.class,id));
    }
    @Test void legacyStageCountChangesPreserveAutomaticPermission() {
        jdbc.update("UPDATE APPROVAL_RULE SET AUTO_AUTH_ALLOWED='Y' WHERE RULE_ID=?",base);
        int stage=jdbc.queryForObject("SELECT MIN(STAGE_ORDER) FROM APPROVAL_RULE_STAGE WHERE RULE_ID=?",Integer.class,base);
        int count=jdbc.queryForObject("SELECT REQUIRED_COUNT FROM APPROVAL_RULE_STAGE WHERE RULE_ID=? AND STAGE_ORDER=?",Integer.class,base,stage);
        long id=legacyRules.propose(maker,mt,base,stage,count+1);
        legacyRules.decide(checker,ct,id,true);
        assertEquals("Y",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM APPROVAL_RULE WHERE RULE_ID=(SELECT RESULT_RULE_ID FROM MC_RULE_CHANGE WHERE CHANGE_ID=?)",String.class,id));
    }
    @Test void newRulesDefaultToNoAutomaticPermission() {
        var d=new Definition(null,newService(),"Default policy","O",1,"N",List.of(new Stage("C",1)),List.of(new Slab(account,BigDecimal.ZERO,null)));
        long id=rules.propose(maker,mt,d);
        assertEquals("N",jdbc.queryForObject("SELECT AUTO_AUTH_ALLOWED FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",String.class,id));
    }
    @Test void largeFiftySlabProposalUsesClobWithoutTruncation() {
        long newService=newService();
        var slabs=java.util.stream.IntStream.range(0,50).mapToObj(index->{
            var min=BigDecimal.valueOf(index*100L);
            return new Slab(account,min,min.add(new BigDecimal("99.99")));
        }).toList();
        long id=rules.propose(maker,mt,new Definition(null,newService,"Large rule","O",1,"N",List.of(new Stage("C",1)),slabs));
        assertEquals(50,((List<?>)rules.draft(checker,ct,id).get("slabs")).size());
        rules.decide(checker,ct,id,true);
        long result=jdbc.queryForObject("SELECT RESULT_RULE_ID FROM MC_RULE_DRAFT WHERE DRAFT_ID=?",Long.class,id);
        assertEquals(50,((List<?>)rules.rule(checker,ct,result).get("slabs")).size());
    }
    private long newService() {
        // Legacy seed IDs need not have advanced the identity generator in a fresh clone.
        long fixtureId=jdbc.queryForObject("SELECT NVL(MAX(SERVICE_ID),0)+1 FROM SERVICES",Long.class);
        return jdbc.execute((java.sql.Connection connection)-> {
            try(var call=connection.prepareCall("BEGIN INSERT INTO SERVICES (SERVICE_ID,SERVICE_CODE,SERVICE_NAME,SERVICE_CATEGORY) VALUES (?,?,'Rule editor test',?) RETURNING SERVICE_ID INTO ?; END;")) {
                call.setLong(1,fixtureId); call.setString(2,"BO-"+UUID.randomUUID());
                call.setString(3,jdbc.queryForObject("SELECT SERVICE_CATEGORY FROM SERVICES WHERE SERVICE_ID=?",String.class,service));
                call.registerOutParameter(4,java.sql.Types.NUMERIC); call.execute(); return call.getLong(4);
            }
        });
    }
}
