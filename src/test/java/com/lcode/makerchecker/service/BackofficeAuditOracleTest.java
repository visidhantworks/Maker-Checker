package com.lcode.makerchecker.service;

import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class BackofficeAuditOracleTest extends WorkflowOracleTestSupport {
    private static final String BASE = "/api/backoffice/audit/requests";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    private Scenario fixture;
    private Actor maker;
    private Actor checker;
    private Actor officeMaker;
    private Actor officeChecker;

    @BeforeEach void actors() {
        transactions.executeWithoutResult(status -> {
            fixture = scenario();
            maker = actor(MAKER, fixture.entity());
            checker = actor(FIRST, fixture.entity());
            officeMaker = actor(THIRD, fixture.entity());
            officeChecker = actor(COMBINED, fixture.entity());
            jdbc.update("DELETE FROM USER_ACCOUNT_ROLE WHERE ACCOUNT_ID=? AND USER_ID IN (?,?)",
                    fixture.account(), THIRD, COMBINED);
            jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,?,'MAKER')",
                    officeMaker.user(), fixture.entity());
            jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,?,'CHECKER')",
                    officeChecker.user(), fixture.entity());
        });
    }

    @Test void bothBackofficeRolesCanReplayActionsAndChatAcrossIterations() throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        transactions.executeWithoutResult(status -> returnToMaker(checker, auth));
        mvc.perform(post("/api/authorizations/{authId}/chat", auth)
                .cookie(new Cookie("MC_SESSION", maker.token())).header("X-Session-Id", maker.session())
                .header("User-Agent", "AUDIT_TEST").contentType("application/json")
                .content("{\"messageText\":\"Updated details will follow\"}"))
                .andExpect(status().isOk());
        transactions.executeWithoutResult(status -> {
            as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null,
                    new BigDecimal("100.00"), UUID.randomUUID().toString()));
            approve(checker, auth);
        });
        var before = snapshot(auth);
        JsonNode events = body(read(officeMaker, BASE + "/" + auth).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.AUTH_ID").value(auth))).get("events");

        assertEquals(List.of("S", "Q", "CHAT", "T", "A"), values(events, "EVENT_CODE"));
        assertEquals(List.of("ACTION", "ACTION", "CHAT", "ACTION", "ACTION"), values(events, "EVENT_SOURCE"));
        assertEquals(1, events.get(2).get("ITERATION_NO").asInt());
        assertEquals(2, events.get(4).get("ITERATION_NO").asInt());
        assertEquals(MAKER, events.get(2).get("ACTOR_ID").asString());
        assertEquals("Updated details will follow", events.get(2).get("EVENT_TEXT").asString());
        assertEquals("WEB", events.get(2).get("REQ_FROM").asString());
        assertEquals("127.0.0.1", events.get(2).get("CLIENT_IP").asString());
        assertEquals("AUDIT_TEST", events.get(2).get("USER_AGENT").asString());
        assertFalse(events.get(2).get("SESSION_ID_HASH").asString().isBlank());
        assertFalse(events.get(2).has("SESSION_ID"));
        assertEquals(events, body(read(officeChecker, BASE + "/" + auth).andExpect(status().isOk())).get("events"));
        read(officeChecker, BASE + "?authId=" + auth).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests[0].AUTH_ID").value(auth));
        assertEquals(before, snapshot(auth));
    }

    @Test void workflowUsersAndRevokedBackofficeUsersAreDenied() throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        Actor viewer = transactions.execute(status -> {
            onlyRole(fixture.account(), FIRST, "V");
            return checker;
        });
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/" + auth)).andExpect(status().isUnauthorized());
        for (Actor outsider : List.of(maker, viewer)) {
            read(outsider, BASE).andExpect(status().isForbidden());
            read(outsider, BASE + "/" + auth).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.events").doesNotExist());
        }
        jdbc.update("UPDATE MC_BACKOFFICE_ROLE SET ACTIVE_FLAG='N' WHERE USER_ID=? AND ENTITY_ID=?",
                officeChecker.user(), fixture.entity());
        read(officeChecker, BASE).andExpect(status().isForbidden());
        read(officeChecker, BASE + "/" + auth).andExpect(status().isForbidden());
    }

    @Test void anAuditRoleNeverExposesAnotherEntity() throws Exception {
        long own = transactions.execute(status -> submit(fixture));
        long foreign = transactions.execute(status -> submit(scenario()));
        read(officeMaker, BASE).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests.length()").value(1))
                .andExpect(jsonPath("$.requests[0].AUTH_ID").value(own));
        read(officeMaker, BASE + "?authId=" + foreign).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests.length()").value(0));
        read(officeMaker, BASE + "/" + foreign).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.request").doesNotExist());
    }

    @Test void timestampTiesAreStableAcrossTimelinePages() throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        long iteration = iteration(auth);
        jdbc.update("""
                INSERT INTO CORPAUTH_CHAT (ITERATION_ID,SENDER_ID,MESSAGE_TYPE,MESSAGE_TEXT,CREATED_AT)
                SELECT ?,?,'SYSTEM','Paged note '||LEVEL,TIMESTAMP '2099-01-01 00:00:00'
                FROM DUAL CONNECT BY LEVEL <= 51
                """, iteration, maker.user());
        jdbc.update("""
                INSERT INTO CORPAUTH_AUDIT (ITERATION_ID,ACTOR_ID,ACTION_CODE,REMARKS,CREATED_AT)
                VALUES (?,?,'A','Same timestamp decision',TIMESTAMP '2099-01-01 00:00:00')
                """, iteration, checker.user());

        JsonNode first = body(read(officeMaker, BASE + "/" + auth).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.events.length()").value(50))).get("events");
        JsonNode second = body(read(officeMaker, BASE + "/" + auth + "?page=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.events.length()").value(3))).get("events");
        assertEquals(List.of("S", "A", "SYSTEM"), values(first, "EVENT_CODE").subList(0, 3));
        var texts = new HashSet<>(values(first, "EVENT_TEXT"));
        for (String text : values(second, "EVENT_TEXT")) assertTrue(texts.add(text));
        assertEquals(53, texts.size());
        assertEquals(first, body(read(officeMaker, BASE + "/" + auth).andExpect(status().isOk())).get("events"));
        read(officeMaker, BASE + "/" + auth + "?page=-1").andExpect(status().isBadRequest());
    }

    private ResultActions read(Actor actor, String url) throws Exception {
        return mvc.perform(get(url).cookie(new Cookie("MC_SESSION", actor.token()))
                .header("X-Session-Id", actor.session()));
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    private static List<String> values(JsonNode rows, String key) {
        var values = new ArrayList<String>();
        rows.forEach(row -> values.add(row.get(key).asString()));
        return values;
    }
}
