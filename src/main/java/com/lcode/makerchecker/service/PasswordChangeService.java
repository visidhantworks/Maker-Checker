package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.UserCredentialRepository;
import com.lcode.makerchecker.repository.SessionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordChangeService {
    private final TrustedContextTransactionService context;
    private final UserCredentialRepository users;
    private final PasswordHashService passwords;
    private final JdbcTemplate jdbc;
    private final SessionRepository sessions;

    public PasswordChangeService(TrustedContextTransactionService context, UserCredentialRepository users,
            PasswordHashService passwords, JdbcTemplate jdbc, SessionRepository sessions) {
        this.context = context;
        this.users = users;
        this.passwords = passwords;
        this.jdbc = jdbc;
        this.sessions = sessions;
    }

    @Transactional
    public void change(long sessionId, String token, String currentPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 72
                || newPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || newPassword.equals(currentPassword)) throw new IllegalArgumentException("Invalid new password");
        try {
            context.establish(sessionId, token);
            String user = jdbc.queryForObject("SELECT SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID') FROM DUAL", String.class);
            String existing = users.lockPasswordHash(user);
            if (!passwords.matches(currentPassword, existing))
                throw new PinProtocolException("INVALID_CREDENTIALS", 403, "Current password is incorrect");
            // Recheck after acquiring the same user lock used by login and PIN lockout.
            context.establish(sessionId, token);
            jdbc.update("UPDATE APP_USER SET PASSWORD_HASH=? WHERE USER_ID=?", passwords.hashPassword(newPassword), user);
            sessions.endAllSessions(user);
        } finally { context.clear(); }
    }
}
