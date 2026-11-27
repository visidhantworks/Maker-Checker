package com.lcode.makerchecker.service;

public interface OtpDeliveryService {

    void deliver(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode,
            String otp
    );
}
