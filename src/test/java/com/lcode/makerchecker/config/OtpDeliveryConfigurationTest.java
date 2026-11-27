
package com.lcode.makerchecker.config;

import com.lcode.makerchecker.service.InMemoryDevOtpDeliveryService;
import com.lcode.makerchecker.service.OtpDeliveryService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;

class OtpDeliveryConfigurationTest {

    @Test
    void productionProfileCannotEnableDemoDeliveryEvenWithDevFlag() {
        contextRunner.withPropertyValues("spring.profiles.active=dev,prod", "makerchecker.otp.dev-delivery-enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(InMemoryDevOtpDeliveryService.class));
    }

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner()
                    .withUserConfiguration(OtpDeliveryConfiguration.class);

    @Test
    void defaultProfileWithFlagOffUsesDisabledAdapter() {
        contextRunner
                .withPropertyValues(
                        "makerchecker.otp.dev-delivery-enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OtpDeliveryService.class);
                    assertThat(context)
                            .doesNotHaveBean(InMemoryDevOtpDeliveryService.class);
                    assertThat(context.getBean(OtpDeliveryService.class))
                            .isNotInstanceOf(InMemoryDevOtpDeliveryService.class);
                });
    }

    @Test
    void devProfileWithFlagOffUsesDisabledAdapter() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=dev",
                        "makerchecker.otp.dev-delivery-enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OtpDeliveryService.class);
                    assertThat(context)
                            .doesNotHaveBean(InMemoryDevOtpDeliveryService.class);
                    assertThat(context.getBean(OtpDeliveryService.class))
                            .isNotInstanceOf(InMemoryDevOtpDeliveryService.class);
                });
    }

    @Test
    void devProfileWithFlagOnUsesInMemoryAdapter() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=dev",
                        "makerchecker.otp.dev-delivery-enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OtpDeliveryService.class);
                    assertThat(context)
                            .hasSingleBean(InMemoryDevOtpDeliveryService.class);
                    assertThat(context.getBean(OtpDeliveryService.class))
                            .isInstanceOf(InMemoryDevOtpDeliveryService.class);
                });
    }
}
