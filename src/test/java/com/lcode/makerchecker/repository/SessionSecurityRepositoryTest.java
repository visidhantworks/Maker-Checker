package com.lcode.makerchecker.repository;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionProxy;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionSecurityRepositoryTest {
    @Test
    void discardsThePooledConnectionWhenContextCannotBeCleared() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        HikariDataSource pool = mock(HikariDataSource.class);
        ConnectionProxy callbackConnection = mock(ConnectionProxy.class);
        Connection pooledConnection = mock(Connection.class);
        CallableStatement statement = mock(CallableStatement.class);
        when(callbackConnection.getTargetConnection()).thenReturn(pooledConnection);
        when(callbackConnection.prepareCall("BEGIN MC_HTTP_AUDIT_PKG.CLEAR_CONTEXT; MC_SESSION_SECURITY_PKG.CLEAR_CONTEXT; END;")).thenReturn(statement);
        when(statement.execute()).thenThrow(new SQLException("context clear failed"));
        when(jdbc.getDataSource()).thenReturn(pool);
        when(jdbc.execute(org.mockito.ArgumentMatchers.<ConnectionCallback<Object>>any()))
                .thenAnswer(call -> call.<ConnectionCallback<Object>>getArgument(0).doInConnection(callbackConnection));

        assertThrows(SQLException.class, () -> new SessionSecurityRepository(jdbc).clearContext());

        verify(pool).evictConnection(pooledConnection);
    }
}
