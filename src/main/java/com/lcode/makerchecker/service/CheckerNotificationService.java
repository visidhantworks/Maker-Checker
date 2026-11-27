package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.CheckerNotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class CheckerNotificationService {

    private final CheckerNotificationRepository repository;
    private final TrustedContextTransactionService trustedContextService;

    public CheckerNotificationService(
            CheckerNotificationRepository repository,
            TrustedContextTransactionService trustedContextService) {
        this.repository = repository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public List<Map<String, Object>> getNotifications(
            long sessionId, String sessionToken) {
        return withTrustedContext(sessionId, sessionToken,
                repository::findNotifications);
    }

    @Transactional(rollbackFor = Exception.class)
    public long getUnreadCount(long sessionId, String sessionToken) {
        return withTrustedContext(sessionId, sessionToken,
                repository::countUnread);
    }

    @Transactional(rollbackFor = Exception.class)
    public void markAsRead(
            long sessionId, String sessionToken, long notificationId) {
        if (notificationId <= 0) {
            throw new IllegalArgumentException("Invalid notification ID");
        }

        withTrustedContext(sessionId, sessionToken, () -> {
            int updated = repository.markAsRead(notificationId);

            if (updated == 0) {
                throw new IllegalArgumentException(
                        "Notification not found or already read");
            }

            return null;
        });
    }

    private <T> T withTrustedContext(
            long sessionId, String sessionToken,
            java.util.function.Supplier<T> operation) {
        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;
            return operation.get();
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }
}
