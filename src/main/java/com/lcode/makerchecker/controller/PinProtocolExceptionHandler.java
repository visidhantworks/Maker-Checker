package com.lcode.makerchecker.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

@RestControllerAdvice
public class PinProtocolExceptionHandler {

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handle(Exception exception) {
        var error = com.lcode.makerchecker.security.ApiErrors.classify(exception);
        return ResponseEntity.status(error.status()).header("Cache-Control", "no-store")
                .body(com.lcode.makerchecker.security.ApiErrors.body(error));
    }
}
