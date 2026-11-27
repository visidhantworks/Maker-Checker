
package com.lcode.makerchecker.config;

import com.lcode.makerchecker.service.InMemoryDevOtpDeliveryService;
import com.lcode.makerchecker.service.OtpDeliveryService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
public class OtpDeliveryConfiguration {

    @Bean
    @Profile("dev & !prod & !production")
    @ConditionalOnProperty(
            prefix = "makerchecker.otp",
            name = "dev-delivery-enabled",
            havingValue = "true"
    )
    public InMemoryDevOtpDeliveryService inMemoryDevOtpDeliveryService() {
        org.slf4j.LoggerFactory.getLogger(OtpDeliveryConfiguration.class)
                .warn("Development-only on-screen OTP delivery enabled; not for production");
        return new InMemoryDevOtpDeliveryService();
    }

    @Bean
    @ConditionalOnMissingBean(OtpDeliveryService.class)
    public OtpDeliveryService disabledOtpDeliveryService() {
        return (sessionId, userId, serviceId, requestKey, actionCode, otp) -> {
            throw new IllegalStateException("OTP delivery is not configured");
        };
    }
}
