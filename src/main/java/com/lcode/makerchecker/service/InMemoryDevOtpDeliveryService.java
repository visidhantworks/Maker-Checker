
package com.lcode.makerchecker.service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

public final class InMemoryDevOtpDeliveryService
        implements OtpDeliveryService {

    public static final String REQUEST_OTP_ATTRIBUTE =
            InMemoryDevOtpDeliveryService.class.getName() + ".otp";

    private final Map<DeliveryKey, String> inbox =
            new ConcurrentHashMap<>();

    @Override
    public void deliver(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode,
            String otp
    ) {
        if (sessionId <= 0 || serviceId <= 0
                || userId == null || userId.isBlank()
                || requestKey == null || requestKey.isBlank()
                || actionCode == null || actionCode.isBlank()
                || otp == null || !otp.matches("\\d{6}")) {
            throw new IllegalArgumentException(
                    "Valid OTP delivery details are required");
        }

        inbox.put(
                new DeliveryKey(
                        sessionId, userId, serviceId,
                        requestKey, actionCode),
                otp);

        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes != null && Long.valueOf(sessionId).equals(
                attributes.getAttribute("MC_SESSION_ID", RequestAttributes.SCOPE_REQUEST))) {
            attributes.setAttribute(REQUEST_OTP_ATTRIBUTE, otp, RequestAttributes.SCOPE_REQUEST);
        }
    }

    public Optional<String> findOtp(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        return Optional.ofNullable(inbox.get(
                new DeliveryKey(
                        sessionId, userId, serviceId,
                        requestKey, actionCode)));
    }

    public void removeOtp(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        inbox.remove(new DeliveryKey(
                sessionId, userId, serviceId,
                requestKey, actionCode));
    }

    private record DeliveryKey(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {}
}
