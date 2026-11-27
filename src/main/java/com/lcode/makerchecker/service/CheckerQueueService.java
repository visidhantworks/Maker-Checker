package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.CheckerQueueRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

@Service
public class CheckerQueueService {

    private final CheckerQueueRepository checkerQueueRepository;
    private final TrustedContextTransactionService trustedContextService;

    public CheckerQueueService(
            CheckerQueueRepository checkerQueueRepository,
            TrustedContextTransactionService trustedContextService) {
        this.checkerQueueRepository = checkerQueueRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean hasCheckerRole(long sessionId, String sessionToken) {
        boolean established = false;
        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;
            return checkerQueueRepository.hasCheckerRole();
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public List<Map<String, Object>> getPendingQueue(
            long sessionId,
            String sessionToken) {

        try {
            establishQueueSession(sessionId, sessionToken);

            if (!checkerQueueRepository.hasCheckerRole()) {
                throw new SecurityException("Checker Role Required!!");
            }

            return checkerQueueRepository.findPendingQueue();
        } finally {
            trustedContextService.clear();
        }
    }

    private void establishQueueSession(long sessionId, String sessionToken) {
        try {
            trustedContextService.establish(sessionId, sessionToken);
        } catch (DataAccessException exception) {
            for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getErrorCode() >= 20081 && sql.getErrorCode() <= 20087) {
                    throw new InvalidQueueSessionException(exception);
                }
            }
            throw exception;
        }
    }

    public static final class InvalidQueueSessionException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private InvalidQueueSessionException(DataAccessException cause) {
            super("Session invalid or expired", cause);
        }
    }
}
