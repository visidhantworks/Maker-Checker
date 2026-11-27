
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.response.ChatMessageResponse;
import com.lcode.makerchecker.repository.ChatRepository;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class ChatService {

    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final int MAX_MESSAGES_PER_MINUTE = 10;

    private static final Pattern HTML_TAG_PATTERN =
            Pattern.compile("<[^>]*>", Pattern.CASE_INSENSITIVE);

    private final ChatRepository chatRepository;
    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final JdbcTemplate jdbcTemplate;

    public ChatService(
            ChatRepository chatRepository,
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService,
            JdbcTemplate jdbcTemplate) {

        this.chatRepository = chatRepository;
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Retrieves messages for the current iteration.
     * Only the maker and checker participants may read the conversation.
     */
    @Transactional(rollbackFor = Exception.class)
    public List<ChatMessageResponse> getMessages(
            long authId,
            long sessionId,
            String sessionToken) {

        validateSessionInput(authId, sessionId, sessionToken);

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = validateTrustedIdentity(identity, sessionId);

            Map<String, Object> authorization =
                    chatRepository.findCurrentAuthorization(authId);

            long iterationId = getPositiveLong(
                    authorization.get("ITERATION_ID"),
                    "Current iteration is invalid");

            boolean maker =
                    chatRepository.isMaker(authId, userId);

            boolean checker =
                    chatRepository.isCheckerParticipant(iterationId, userId);

            if (!maker && !checker) {
                throw new SecurityException(
                        "You are not a participant in this conversation");
            }

            return chatRepository.findMessages(iterationId);

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    /**
     * Posts a new chat message to the current iteration.
     */
    @Transactional(rollbackFor = Exception.class)
    public ChatMessageResponse postMessage(
            long authId,
            long sessionId,
            String sessionToken,
            String messageText,
            String clientIp,
            String userAgent) {

        validateSessionInput(authId, sessionId, sessionToken);

        String validatedMessage = validateMessage(messageText);

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = validateTrustedIdentity(identity, sessionId);

            // Serialize sends with each other and with request transitions, then read fresh state.
            chatRepository.lockAuthorizationForChat(authId);
            Map<String, Object> authorization =
                    chatRepository.findCurrentAuthorization(authId);

            long iterationId = getPositiveLong(
                    authorization.get("ITERATION_ID"),
                    "Current iteration is invalid");

            String status = String.valueOf(
                    authorization.get("AUTH_STATUS")).trim();

            boolean maker =
                    chatRepository.isMaker(authId, userId);

            boolean checker =
                    chatRepository.isCheckerParticipant(iterationId, userId);

            if (!maker && !checker) {
                throw new SecurityException(
                        "You are not a participant in this conversation");
            }

            if (!chatRepository.hasPostingRole(authId, userId, maker)) {
                throw new SecurityException("Current maker or checker permission is required to post chat");
            }

            if (!"P".equals(status) && !"Q".equals(status)) {
                throw new IllegalStateException(
                        "Chat is closed for this request");
            }

            if ("Q".equals(status)) {
                boolean returningChecker =
                        chatRepository.isReturningChecker(
                                iterationId, userId);

                if (!maker && !returningChecker) {
                    throw new SecurityException(
                            "Only the maker and returning checker "
                                    + "can post while the request is returned");
                }
            }

            String channel = getActiveSessionChannel(
                    sessionId, userId);

            String sessionHash = getSessionHash(
                    sessionId, userId);

            if (chatRepository.countRecentMessages(authId, userId) >= MAX_MESSAGES_PER_MINUTE) {
                throw new ChatRateLimitException();
            }

            long messageId = chatRepository.insertMessage(
                    iterationId,
                    userId,
                    validatedMessage,
                    channel,
                    limit(clientIp, 45),
                    limit(userAgent, 500),
                    sessionHash);

            return new ChatMessageResponse(
                    messageId,
                    iterationId,
                    userId,
                    "CHAT",
                    validatedMessage,
                    null);

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    /**
     * Validates the request without trusting client-supplied identity.
     */
    private void validateSessionInput(
            long authId,
            long sessionId,
            String sessionToken) {

        if (authId <= 0 || sessionId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID and session ID must be positive");
        }

        if (sessionToken == null || sessionToken.isBlank()) {
            throw new SecurityException(
                    "A valid authenticated session is required");
        }
    }

    private String validateTrustedIdentity(
            Map<String, Object> identity,
            long expectedSessionId) {

        String userId = (String) identity.get("ACTOR_ID");
        Object sessionValue = identity.get("SESSION_ID");
        Object entityValue = identity.get("ENTITY_ID");

        if (userId == null
                || userId.isBlank()
                || sessionValue == null
                || entityValue == null) {

            throw new SecurityException(
                    "Trusted session identity is incomplete");
        }

        long trustedSessionId;

        try {
            trustedSessionId = Long.parseLong(
                    sessionValue.toString());
        } catch (NumberFormatException exception) {
            throw new SecurityException(
                    "Trusted session identity is invalid");
        }

        if (trustedSessionId != expectedSessionId) {
            throw new SecurityException(
                    "Trusted session does not match the request");
        }

        return userId;
    }

    private long getPositiveLong(
            Object value,
            String errorMessage) {

        if (!(value instanceof Number number)
                || number.longValue() <= 0) {

            throw new IllegalStateException(errorMessage);
        }

        return number.longValue();
    }

    /**
     * Removes control characters and rejects HTML tags.
     * The message is never silently converted from HTML into plain text.
     */
    private String validateMessage(String messageText) {

        if (messageText == null) {
            throw new IllegalArgumentException(
                    "Message cannot be empty");
        }

        StringBuilder cleaned = new StringBuilder();

        messageText.codePoints()
                .filter(codePoint -> !Character.isISOControl(codePoint))
                .forEach(cleaned::appendCodePoint);

        String message = cleaned.toString().trim();

        if (message.isEmpty()) {
            throw new IllegalArgumentException(
                    "Message cannot be empty");
        }

        if (message.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException(
                    "Message cannot exceed 1000 characters");
        }

        if (HTML_TAG_PATTERN.matcher(message).find()
                || message.contains("<")
                || message.contains(">")) {

            throw new IllegalArgumentException(
                    "HTML and script content are not allowed");
        }

        return message;
    }

    private String getActiveSessionChannel(
            long sessionId,
            String userId) {

        String channel = jdbcTemplate.queryForObject("""
                SELECT CHANNEL
                FROM USER_SESSION
                WHERE SESSION_ID = ?
                  AND USER_ID = ?
                  AND SESSION_STATUS = 'ACTIVE'
                  AND EXPIRES_AT > SYSTIMESTAMP
                  AND ABSOLUTE_EXPIRES_AT > SYSTIMESTAMP
                """,
                String.class,
                sessionId,
                userId);

        if (channel == null || channel.isBlank()) {
            throw new SecurityException(
                    "The authenticated session is no longer active");
        }

        return channel;
    }

    private String getSessionHash(
            long sessionId,
            String userId) {

        String sessionHash = jdbcTemplate.queryForObject("""
                SELECT SESSION_ID_HASH
                FROM USER_SESSION
                WHERE SESSION_ID = ?
                  AND USER_ID = ?
                  AND SESSION_STATUS = 'ACTIVE'
                """,
                String.class,
                sessionId,
                userId);

        if (sessionHash == null || sessionHash.isBlank()) {
            throw new SecurityException(
                    "Session metadata could not be verified");
        }

        return sessionHash;
    }

    private String limit(String value, int maxLength) {
        if (value == null) {
            return null;
        }

        return value.length() <= maxLength
                ? value
                : value.substring(0, maxLength);
    }
}
