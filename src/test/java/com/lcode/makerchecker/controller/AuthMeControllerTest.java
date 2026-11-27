package com.lcode.makerchecker.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lcode.makerchecker.service.CheckerQueueService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthMeControllerTest {
    @Test
    void returnsCheckerCapabilityFromTrustedSession() {
        CheckerQueueService service = mock(CheckerQueueService.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("MC_SESSION_ID", 42L);
        request.setAttribute("MC_SESSION_TOKEN", "test-token");
        when(service.hasCheckerRole(42L, "test-token")).thenReturn(true, false);
        AuthMeController controller = new AuthMeController(service);

        assertEquals(true, controller.me(request).get("canCheck"));
        assertEquals(false, controller.me(request).get("canCheck"));
    }
}
