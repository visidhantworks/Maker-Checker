package com.lcode.makerchecker.config;

import com.lcode.makerchecker.service.TestPasswordInitializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PasswordInitializationSecurityTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PasswordInitializationRunner.class)
            .withBean(TestPasswordInitializer.class, () -> mock(TestPasswordInitializer.class));

    @Test void initializerCannotRunInProductionEvenWhenRequested() {
        runner.withPropertyValues("spring.profiles.active=dev,prod,password-init")
                .run(context -> assertThat(context).doesNotHaveBean(PasswordInitializationRunner.class));
    }

    @Test void initializerRequiresBothDevelopmentAndExplicitOptIn() {
        runner.withPropertyValues("spring.profiles.active=dev")
                .run(context -> assertThat(context).doesNotHaveBean(PasswordInitializationRunner.class));
        runner.withPropertyValues("spring.profiles.active=password-init")
                .run(context -> assertThat(context).doesNotHaveBean(PasswordInitializationRunner.class));
        runner.withPropertyValues("spring.profiles.active=dev,password-init")
                .run(context -> assertThat(context).hasSingleBean(PasswordInitializationRunner.class));
    }
}
