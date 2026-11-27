
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionSecurityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SessionContextService {

    private final SessionSecurityRepository sessionSecurityRepository;

    public SessionContextService(
            SessionSecurityRepository sessionSecurityRepository) {
        this.sessionSecurityRepository = sessionSecurityRepository;
    }

    @Transactional
    public void validateSession(long sessionId, String sessionToken) {
        try {
            sessionSecurityRepository.establishContext(sessionId, sessionToken);
        } finally {
            // Context belongs to the physical connection, not to the HTTP request.
            sessionSecurityRepository.clearContext();
        }
    }

    @Transactional
    public void clearContext() {
        sessionSecurityRepository.clearContext();
    }
}
