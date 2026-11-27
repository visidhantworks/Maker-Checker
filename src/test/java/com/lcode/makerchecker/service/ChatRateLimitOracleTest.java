package com.lcode.makerchecker.service;

import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class ChatRateLimitOracleTest extends WorkflowOracleTestSupport {
    @Autowired MockMvc mvc;
    private Scenario scenario;
    private Actor maker;
    private Actor checker;

    @BeforeEach void prepareActors() {
        transactions.executeWithoutResult(status -> {
            scenario = scenario();
            maker = actor(MAKER, scenario.entity());
            checker = actor(FIRST, scenario.entity());
        });
    }

    @Test void resubmissionDoesNotResetTheRequestBudget() {
        long auth = returnedRequest();
        long firstIteration = iteration(auth);
        sendMessages(auth, maker, 9);

        transactions.executeWithoutResult(status -> {
            as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null,
                    new BigDecimal("100.00"), UUID.randomUUID().toString()));
            returnToMaker(checker, auth);
        });

        assertNotEquals(firstIteration, iteration(auth));
        sendMessages(auth, maker, 1);
        assertThrows(ChatRateLimitException.class, () -> sendMessages(auth, maker, 1));
        assertEquals(10, chatCount(auth, maker));
        sendMessages(auth, checker, 1);
        assertEquals(1, chatCount(auth, checker));
        long otherRequest = returnedRequest();
        sendMessages(otherRequest, maker, 1);
        assertEquals(1, chatCount(otherRequest, maker));
    }

    @Test void expiredMessagesAndReturnNotesDoNotUseTheRollingBudget() {
        long auth = returnedRequest();
        jdbc.update("""
                INSERT INTO CORPAUTH_CHAT (ITERATION_ID,SENDER_ID,MESSAGE_TYPE,MESSAGE_TEXT,CREATED_AT)
                VALUES (?,?,'CHAT','Older chat message',CAST(SYSTIMESTAMP AS TIMESTAMP)-INTERVAL '61' SECOND)
                """, iteration(auth), checker.user());

        // The checker is also the author of the system-created RETURN note.
        sendMessages(auth, checker, 10);
        assertThrows(ChatRateLimitException.class, () -> sendMessages(auth, checker, 1));
        assertEquals(11, chatCount(auth, checker));
    }

    @Test void onlyOneOfTwoConcurrentSendsUsesTheLastSlotAcrossChannels() throws Exception {
        long auth = returnedRequest();
        Actor mobileMaker = transactions.execute(status -> actor(MAKER, scenario.entity(), "MOBILE"));
        sendMessages(auth, maker, 9);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);

        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transactions.executeWithoutResult(status -> {
                sendMessages(auth, maker, 1);
                inserted.countDown();
                await(release);
            }));
            try {
                await(inserted);
                var second = workers.submit(() -> {
                    secondStarted.countDown();
                    return mvc.perform(post("/api/authorizations/{auth}/chat", auth)
                            .cookie(new Cookie("MC_SESSION", mobileMaker.token()))
                            .header("X-Session-Id", mobileMaker.session())
                            .contentType("application/json")
                            .content("{\"messageText\":\"Competing chat message\"}"));
                });
                await(secondStarted);
                assertThrows(TimeoutException.class, () -> second.get(400, TimeUnit.MILLISECONDS));
                release.countDown();
                first.get(5, TimeUnit.SECONDS);
                second.get(5, TimeUnit.SECONDS)
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("CHAT_RATE_LIMITED"));
            } finally {
                release.countDown();
            }
        }

        assertEquals(10, chatCount(auth, maker));
        assertEquals(10, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='CHAT_MESSAGE'", auth));
    }

    private long returnedRequest() {
        return transactions.execute(status -> {
            long auth = submit(scenario);
            returnToMaker(checker, auth);
            return auth;
        });
    }

    private void sendMessages(long auth, Actor sender, int messages) {
        for (int i = 0; i < messages; i++) {
            chat.postMessage(auth, sender.session(), sender.token(), "Correction question " + i,
                    "127.0.0.1", "CHAT_LIMIT_TEST");
        }
    }

    private int chatCount(long auth, Actor sender) {
        return count("""
                SELECT COUNT(*) FROM CORPAUTH_CHAT C JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=C.ITERATION_ID
                WHERE I.AUTH_ID=? AND C.SENDER_ID=? AND C.MESSAGE_TYPE='CHAT'
                """, auth, sender.user());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out synchronizing chat workers");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
