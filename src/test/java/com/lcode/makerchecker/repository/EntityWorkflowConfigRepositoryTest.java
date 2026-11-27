package com.lcode.makerchecker.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EntityWorkflowConfigRepositoryTest {

    private JdbcTemplate jdbcTemplate;
    private EntityWorkflowConfigRepository repository;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        repository = new EntityWorkflowConfigRepository(jdbcTemplate);
    }

    @Test
    void returnsConfiguredOtpThreshold() {
        when(jdbcTemplate.queryForObject(
                anyString(),
                eq(BigDecimal.class),
                eq(1L),
                eq("OTP_AMOUNT_THRESHOLD")
        )).thenReturn(new BigDecimal("100000"));

        BigDecimal result = repository.findOtpAmountThreshold(1L);

        assertEquals(new BigDecimal("100000"), result);
    }

    @Test
    void rejectsNonPositiveEntityId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> repository.findOtpAmountThreshold(0L)
        );

        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void propagatesMissingConfiguration() {
        when(jdbcTemplate.queryForObject(
                anyString(),
                eq(BigDecimal.class),
                eq(1L),
                eq("OTP_AMOUNT_THRESHOLD")
        )).thenThrow(new EmptyResultDataAccessException(1));

        assertThrows(
                EmptyResultDataAccessException.class,
                () -> repository.findOtpAmountThreshold(1L)
        );
    }

    @Test
    void rejectsNegativeThreshold() {
        when(jdbcTemplate.queryForObject(
                anyString(),
                eq(BigDecimal.class),
                eq(1L),
                eq("OTP_AMOUNT_THRESHOLD")
        )).thenReturn(new BigDecimal("-1"));

        assertThrows(
                IllegalStateException.class,
                () -> repository.findOtpAmountThreshold(1L)
        );
    }
}
