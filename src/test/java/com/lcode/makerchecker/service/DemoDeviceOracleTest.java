package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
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
class DemoDeviceOracleTest {
    @Autowired DemoDeviceService devices;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    long maker,checker;
    String makerToken,checkerToken;
    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
        jdbc.update("DELETE FROM MC_DEVICE WHERE USER_ID IN ('TEST_MAKER_001','TEST_CHECKER_001')");
        makerToken=tokens.generateToken(); checkerToken=tokens.generateToken();
        maker=sessions.createSession("TEST_MAKER_001",1,"WEB",makerToken,tokens.generateSalt()).longValue();
        checker=sessions.createSession("TEST_CHECKER_001",1,"WEB",checkerToken,tokens.generateSalt()).longValue();
    }
    @Test void registrationIsIdempotentAndIdentityScoped() {
        String id=UUID.randomUUID().toString();
        devices.register(maker,makerToken,id,true);
        devices.register(maker,makerToken,id,true);
        assertEquals(1,devices.list(maker,makerToken).size());
        assertTrue(devices.list(checker,checkerToken).isEmpty());
        devices.register(checker,checkerToken,id,false);
        assertEquals("Y",devices.list(maker,makerToken).getFirst().get("ACTIVE_FLAG"));
        devices.register(maker,makerToken,id,false);
        assertEquals("N",devices.list(maker,makerToken).getFirst().get("ACTIVE_FLAG"));
    }
    @Test void onlyOneDeviceRemainsActiveAndOldDeviceCanBeReactivated() {
        String first=UUID.randomUUID().toString(),second=UUID.randomUUID().toString();
        devices.register(maker,makerToken,first,true);
        devices.register(maker,makerToken,second,true);
        devices.register(maker,makerToken,first,true);
        var rows=devices.list(maker,makerToken);
        assertEquals(1,rows.stream().filter(row->"Y".equals(row.get("ACTIVE_FLAG"))).count());
        assertTrue(rows.stream().anyMatch(row->first.equals(row.get("DEVICE_ID")) && "Y".equals(row.get("ACTIVE_FLAG"))));
    }
    @Test void malformedAndUntrustedRegistrationFail() {
        assertThrows(IllegalArgumentException.class,()->devices.register(maker,makerToken,"invalid",true));
        assertThrows(RuntimeException.class,()->devices.register(maker,"invalid",UUID.randomUUID().toString(),true));
        assertTrue(devices.list(maker,makerToken).isEmpty());
    }
}
