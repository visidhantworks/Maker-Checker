package com.lcode.makerchecker.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.lcode.makerchecker.service.InMemoryDevOtpDeliveryService;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class DevOtpResponseAdviceTest {
    private final DevOtpResponseAdvice advice = new DevOtpResponseAdvice();

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void issuedOtpIsReturnedOnlyForItsAuthenticatedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("MC_SESSION_ID", 42L);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        new InMemoryDevOtpDeliveryService().deliver(42L, "maker", 7L, "request", "S", "123456");
        MockHttpServletResponse response = new MockHttpServletResponse();

        Object result = advice.beforeBodyWrite(Map.of("code", "OTP_ISSUED"), null, null, null,
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response));

        assertEquals("123456", ((Map<?, ?>) result).get("demoOtp"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    void differentSessionAndNonIssuedResponsesDoNotExposeOtp() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("MC_SESSION_ID", 43L);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        new InMemoryDevOtpDeliveryService().deliver(42L, "maker", 7L, "request", "S", "123456");
        assertNull(request.getAttribute(InMemoryDevOtpDeliveryService.REQUEST_OTP_ATTRIBUTE));

        Map<String, Object> body = Map.of("code", "OTP_NOT_REQUIRED");
        Object result = advice.beforeBodyWrite(body, null, null, null,
                new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(new MockHttpServletResponse()));
        assertSame(body, result);
    }
}
