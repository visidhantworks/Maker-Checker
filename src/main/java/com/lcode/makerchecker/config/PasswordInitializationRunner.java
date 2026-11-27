package com.lcode.makerchecker.config;

import com.lcode.makerchecker.service.TestPasswordInitializer;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.Console;

@Component
@Profile("password-init & dev & !prod & !production")
public class PasswordInitializationRunner implements CommandLineRunner {

    private final TestPasswordInitializer initializer;
    private final String configuredUsers;

    public PasswordInitializationRunner(
            TestPasswordInitializer initializer,
            @org.springframework.beans.factory.annotation.Value("${makerchecker.password-init.users:}") String configuredUsers) {
        this.initializer = initializer;
        this.configuredUsers = configuredUsers;
    }

    @Override
    public void run(String... args) {
        Console console = System.console();

        if (console == null) {
            throw new IllegalStateException(
                    "Run from a terminal so passwords can be entered securely."
            );
        }

        if (configuredUsers.isBlank()) throw new IllegalStateException("Explicit initialization accounts are required");
        String[] users = configuredUsers.split(",");

        for (String user : users) {
            user = user.trim();
            if (!user.matches("[A-Za-z0-9_.-]{1,100}")) throw new IllegalArgumentException("Invalid initialization account");
            console.printf("%nSet password for %s%n", user);

            char[] password = console.readPassword("Password: ");
            char[] confirmation = console.readPassword("Confirm password: ");

            try {
                if (password == null || confirmation == null
                        || password.length < 12
                        || !java.security.MessageDigest.isEqual(
                                new String(password).getBytes(
                                        java.nio.charset.StandardCharsets.UTF_8),
                                new String(confirmation).getBytes(
                                        java.nio.charset.StandardCharsets.UTF_8))) {
                    console.printf("Invalid or mismatched password. Stopping.%n");
                    return;
                }

                initializer.initialize(user, new String(password));
                console.printf("Password initialized for %s%n", user);
            } finally {
                if (password != null) java.util.Arrays.fill(password, '\0');
                if (confirmation != null) java.util.Arrays.fill(confirmation, '\0');
            }
        }

        console.printf("%nPassword initialization completed.%n");
    }
}
