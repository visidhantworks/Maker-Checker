package com.lcode.makerchecker.service;

import java.sql.Connection;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntitySessionTimeoutOracleTest extends WorkflowOracleTestSupport {
    @ParameterizedTest
    @CsvSource({"WEB,15,11", "MOBILE,8,6"})
    void workflowHonorsAnEntityTimeoutLongerThanTheGlobalDefault(String channel, int timeout, int alreadyIdle) {
        transactions.executeWithoutResult(status -> {
            Scenario fixture = scenario();
            setTimeout(fixture, channel, timeout);
            Actor maker = actor(MAKER, fixture.entity(), channel);
            ageSession(maker, alreadyIdle, timeout);

            long auth = directSubmit(fixture, maker, "IDLE-OVERRIDE-" + UUID.randomUUID());
            assertEquals("P", state(auth));
            status.setRollbackOnly();
        });
    }

    @ParameterizedTest
    @CsvSource({"WEB,10,7,4", "MOBILE,5,4,2"})
    void workflowHonorsAShorterOverrideEvenAfterTheContextWasEstablished(
            String channel, int oldTimeout, int alreadyIdle, int shorterTimeout) {
        transactions.executeWithoutResult(status -> {
            Scenario fixture = scenario();
            setTimeout(fixture, channel, oldTimeout);
            Actor maker = actor(MAKER, fixture.entity(), channel);
            long auth = returnedRequest(fixture, maker);
            ageSession(maker, alreadyIdle, oldTimeout);

            as(maker, () -> {
                setTimeout(fixture, channel, shorterTimeout);
                assertSqlDenied(() -> withdrawWithEstablishedContext(maker, auth), 20001);
            });
            assertEquals("Q", state(auth));
            status.setRollbackOnly();
        });
    }

    @Test void missingOrNonpositiveEntityTimeoutFailsClosed() {
        transactions.executeWithoutResult(status -> {
            Scenario fixture = scenario();
            Actor maker = actor(MAKER, fixture.entity());
            long auth = returnedRequest(fixture, maker);

            as(maker, () -> {
                setTimeout(fixture, "WEB", 0);
                assertSqlDenied(() -> withdrawWithEstablishedContext(maker, auth), 20001);
                jdbc.update("DELETE FROM ENTITY_WORKFLOW_CONFIG WHERE ENTITY_ID=? AND CONFIG_KEY='WEB_IDLE_TIMEOUT_MIN'",
                        fixture.entity());
                assertSqlDenied(() -> withdrawWithEstablishedContext(maker, auth), 20001);
            });
            assertEquals("Q", state(auth));
            status.setRollbackOnly();
        });
    }

    private long returnedRequest(Scenario fixture, Actor maker) {
        long auth = directSubmit(fixture, maker, "IDLE-OVERRIDE-" + UUID.randomUUID());
        returnToMaker(actor(FIRST, fixture.entity()), auth);
        return auth;
    }

    private void setTimeout(Scenario fixture, String channel, int timeout) {
        assertEquals(1, jdbc.update("""
                UPDATE ENTITY_WORKFLOW_CONFIG SET CONFIG_VALUE=? WHERE ENTITY_ID=? AND CONFIG_KEY=?
                """, timeout, fixture.entity(), channel + "_IDLE_TIMEOUT_MIN"));
    }

    private void ageSession(Actor actor, int alreadyIdle, int oldTimeout) {
        assertEquals(1, jdbc.update("""
                UPDATE USER_SESSION
                SET CREATED_AT=LOCALTIMESTAMP-NUMTODSINTERVAL(?,'MINUTE'),
                    LAST_ACTIVITY_AT=LOCALTIMESTAMP-NUMTODSINTERVAL(?,'MINUTE'),
                    EXPIRES_AT=LOCALTIMESTAMP+NUMTODSINTERVAL(?,'MINUTE'),
                    ABSOLUTE_EXPIRES_AT=LOCALTIMESTAMP+NUMTODSINTERVAL(?,'MINUTE')
                WHERE SESSION_ID=?
                """, alreadyIdle, alreadyIdle, oldTimeout - alreadyIdle, 30 - alreadyIdle, actor.session()));
    }

    private void withdrawWithEstablishedContext(Actor maker, long auth) {
        jdbc.execute((Connection connection) -> {
            try (var call = connection.prepareCall("{call MC_WORKFLOW_PKG.WITHDRAW_REQUEST(?,?,?)}")) {
                call.setLong(1, maker.session());
                call.setLong(2, auth);
                call.setString(3, UUID.randomUUID().toString());
                call.execute();
            }
            return null;
        });
    }
}
