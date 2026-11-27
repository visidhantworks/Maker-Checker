package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.ConfirmApprovalRequest;
import com.lcode.makerchecker.service.PinConfirmationFacade;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReturnStageTwoControllerTest {
    private final PinConfirmationFacade service = mock(PinConfirmationFacade.class);
    private final ReturnStageTwoController controller = new ReturnStageTwoController(service);

    @Test
    void rejectsMissingSession() {
        var response = controller.execute(12, new ConfirmApprovalRequest("1234"), new MockHttpServletRequest());
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verifyNoInteractions(service);
    }

    @Test
    void forwardsValidatedSessionAndReturnsResult() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("MC_SESSION_ID", 7L);
        request.setAttribute("MC_SESSION_TOKEN", "session-token");
        when(service.returned(12, 7, "session-token", "1234"))
                .thenReturn(Map.of("successful", true, "code", "RETURN_COMPLETED"));
        var response = controller.execute(12, new ConfirmApprovalRequest("1234"), request);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("RETURN_COMPLETED", response.getBody().get("code"));
    }
}
