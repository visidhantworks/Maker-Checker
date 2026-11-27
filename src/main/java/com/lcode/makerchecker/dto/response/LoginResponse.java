
package com.lcode.makerchecker.dto.response;

public class LoginResponse {

    private String message;
    private String userId;
    private String channel;
    private Long entityId;
    private Long sessionId;

    public LoginResponse() {
    }

    public LoginResponse(
            String message,
            String userId,
            String channel) {
        this.message = message;
        this.userId = userId;
        this.channel = channel;
    }

    public LoginResponse(
            String message,
            String userId,
            String channel,
            Long entityId,
            Long sessionId) {
        this.message = message;
        this.userId = userId;
        this.channel = channel;
        this.entityId = entityId;
        this.sessionId = sessionId;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getChannel() {
        return channel;
    }

    public void setChannel(String channel) {
        this.channel = channel;
    }

    public Long getEntityId() {
        return entityId;
    }

    public void setEntityId(Long entityId) {
        this.entityId = entityId;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public void setSessionId(Long sessionId) {
        this.sessionId = sessionId;
    }
}
