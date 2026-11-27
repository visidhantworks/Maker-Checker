package com.lcode.makerchecker.security;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@Profile("prod | production")
public class ProductionSecurityGuard {
    public ProductionSecurityGuard(Environment environment) {
        String user = environment.getProperty("spring.datasource.username", "");
        if (user.isBlank() || "MAKER_CHECKER".equalsIgnoreCase(user)
                || "SYS".equalsIgnoreCase(user) || "SYSTEM".equalsIgnoreCase(user)) {
            throw new IllegalStateException("Production requires a dedicated least-privilege database account");
        }
        if (environment.getProperty("makerchecker.otp.dev-delivery-enabled", Boolean.class, false)
                || environment.getProperty("makerchecker.security.allow-local-http", Boolean.class, false)) {
            throw new IllegalStateException("Development security settings must be disabled in production");
        }
    }
}
