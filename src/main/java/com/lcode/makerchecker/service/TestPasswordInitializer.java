
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.UserCredentialRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TestPasswordInitializer {

    private final UserCredentialRepository repository;
    private final PasswordHashService passwordHashService;

    public TestPasswordInitializer(
            UserCredentialRepository repository,
            PasswordHashService passwordHashService) {
        this.repository = repository;
        this.passwordHashService = passwordHashService;
    }

    @Transactional
    public void initialize(String username, String password) {
        String hash = passwordHashService.hashPassword(password);

        int updated = repository.initializePasswordHash(username, hash);

        if (updated != 1) {
            throw new IllegalStateException(
                    "Password not initialized. Check that the user exists, " +
                    "is active, and has no password hash already."
            );
        }
    }
}
