
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UserCredentialRepository {

    private final JdbcTemplate jdbcTemplate;

    public UserCredentialRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public String findPasswordHashByUsername(String username) {
        String sql = """
                SELECT PASSWORD_HASH
                FROM APP_USER
                WHERE USER_ID = ?
                  AND USER_STATUS = 'A'
                """;

        return jdbcTemplate.query(
                sql,
                rs -> rs.next() ? rs.getString("PASSWORD_HASH") : null,
                username
        );
    }

    public String lockPasswordHash(String username) {
        return jdbcTemplate.query("SELECT PASSWORD_HASH FROM APP_USER WHERE USER_ID=? AND USER_STATUS='A' FOR UPDATE",
                rs -> rs.next() ? rs.getString(1) : null, username);
    }
    public int initializePasswordHash(String username, String passwordHash) {
    String sql = """
            UPDATE APP_USER
            SET PASSWORD_HASH = ?
            WHERE USER_ID = ?
              AND USER_STATUS = 'A'
              AND PASSWORD_HASH IS NULL
            """;

    return jdbcTemplate.update(sql, passwordHash, username);
    }
}
