package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class WorkspaceOracleTest {
    @Autowired WorkspaceService workspace;
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    long session;
    String token;
    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
        token=tokens.generateToken();
        session=sessions.createSession("TEST_MAKER_001",1,"WEB",token,tokens.generateSalt()).longValue();
    }
    @Test void makerSeesOwnRequestsAndHistory() {
        var capabilities=workspace.capabilities(session,token);
        assertEquals(true,capabilities.get("canMake"));
        assertEquals(false,capabilities.get("canCheck"));
        var rows=workspace.requests(session,token,"",0);
        assertFalse(rows.isEmpty());
        for (var row:rows) {
            assertEquals("TEST_MAKER_001",row.get("CR_BY"));
            assertNotNull(workspace.detail(session,token,((Number)row.get("AUTH_ID")).longValue()).get("history"));
        }
    }
    @Test void revokedAccountRolesRemoveListAndDetailAccess() {
        long id=((Number)workspace.requests(session,token,"",0).getFirst().get("AUTH_ID")).longValue();
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE USER_ID='TEST_MAKER_001'");
        assertTrue(workspace.requests(session,token,"",0).isEmpty());
        assertThrows(SecurityException.class,()->workspace.detail(session,token,id));
    }
    @Test void filtersAreBoundedAndValidated() {
        assertThrows(IllegalArgumentException.class,()->workspace.requests(session,token,"invalid",0));
        assertThrows(IllegalArgumentException.class,()->workspace.requests(session,token,"",-1));
        assertTrue(workspace.requests(session,token,"",10000).isEmpty());
        for (var row:workspace.requests(session,token,"Q",0)) assertEquals("Q",row.get("AUTH_STATUS"));
    }
    @Test void untrustedTokenCannotReadWorkspace() {
        assertThrows(RuntimeException.class,()->workspace.requests(session,"invalid", "",0));
        assertThrows(SecurityException.class,()->workspace.detail(session,token,Long.MAX_VALUE));
    }
}
