
package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UserEntityRepository {

    private final JdbcTemplate jdbcTemplate;

    public UserEntityRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long findActiveEntityIdByUserId(String userId) {
        String sql = """
                SELECT ENTITY_ID
                FROM USER_ENTITY
                WHERE USER_ID = ?
                  AND ACTIVE_FLAG = 'Y'
                ORDER BY ENTITY_ID
                FETCH FIRST 1 ROW ONLY
                """;

        return jdbcTemplate.query(
                sql,
                rs -> rs.next() ? rs.getLong("ENTITY_ID") : null,
                userId
        );
    }
}
