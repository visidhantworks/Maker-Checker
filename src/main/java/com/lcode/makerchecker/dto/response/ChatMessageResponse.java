
package com.lcode.makerchecker.dto.response;

import java.time.LocalDateTime;

public class ChatMessageResponse {

    private long messageId;
    private long iterationId;
    private String senderId;
    private String messageType;
    private String messageText;
    private LocalDateTime createdAt;

    public ChatMessageResponse() {
    }

    public ChatMessageResponse(
            long messageId,
            long iterationId,
            String senderId,
            String messageType,
            String messageText,
            LocalDateTime createdAt) {
        this.messageId = messageId;
        this.iterationId = iterationId;
        this.senderId = senderId;
        this.messageType = messageType;
        this.messageText = messageText;
        this.createdAt = createdAt;
    }

    public long getMessageId() {
        return messageId;
    }

    public void setMessageId(long messageId) {
        this.messageId = messageId;
    }

    public long getIterationId() {
        return iterationId;
    }

    public void setIterationId(long iterationId) {
        this.iterationId = iterationId;
    }

    public String getSenderId() {
        return senderId;
    }

    public void setSenderId(String senderId) {
        this.senderId = senderId;
    }

    public String getMessageType() {
        return messageType;
    }

    public void setMessageType(String messageType) {
        this.messageType = messageType;
    }

    public String getMessageText() {
        return messageText;
    }

    public void setMessageText(String messageText) {
        this.messageText = messageText;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
