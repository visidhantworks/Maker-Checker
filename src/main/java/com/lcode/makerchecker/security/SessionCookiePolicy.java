package com.lcode.makerchecker.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class SessionCookiePolicy {
    private final boolean secure;

    public SessionCookiePolicy(Environment environment,
            @Value("${makerchecker.security.allow-local-http:false}") boolean allowLocalHttp) {
        secure = !(allowLocalHttp && environment.acceptsProfiles(Profiles.of("dev & !prod & !production")));
    }

    public boolean secure() { return secure; }
}
