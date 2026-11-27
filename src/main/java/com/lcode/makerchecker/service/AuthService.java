
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.repository.UserCredentialRepository;
import com.lcode.makerchecker.repository.UserEntityRepository;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class AuthService {

    private final UserCredentialRepository userCredentialRepository;
    private final UserEntityRepository userEntityRepository;
    private final SessionRepository sessionRepository;
    private final PasswordHashService passwordHashService;
    private final SessionTokenService sessionTokenService;

    public AuthService(
            UserCredentialRepository userCredentialRepository,
            UserEntityRepository userEntityRepository,
            SessionRepository sessionRepository,
            PasswordHashService passwordHashService,
            SessionTokenService sessionTokenService) {
        this.userCredentialRepository = userCredentialRepository;
        this.userEntityRepository = userEntityRepository;
        this.sessionRepository = sessionRepository;
        this.passwordHashService = passwordHashService;
        this.sessionTokenService = sessionTokenService;
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> login(
            String username,
            String password,
            String channel) {

        String storedHash =
                userCredentialRepository.lockPasswordHash(username);

        if (storedHash == null
                || !passwordHashService.matches(password, storedHash)) {
            throw new IllegalArgumentException("Invalid username or password");
        }

        Long entityId =
                userEntityRepository.findActiveEntityIdByUserId(username);

        if (entityId == null) {
            throw new IllegalArgumentException(
                    "No active entity assignment exists for this user");
        }

        String sessionToken = sessionTokenService.generateToken();
        String sessionSalt = sessionTokenService.generateSalt();

        Number sessionId = sessionRepository.createSession(
                username,
                entityId,
                channel,
                sessionToken,
                sessionSalt
        );

        return Map.of(
                "userId", username,
                "channel", channel,
                "entityId", entityId,
                "sessionId", sessionId,
                "sessionToken", sessionToken
        );
    }
}
