package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.security.ApiErrors;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice(basePackages = "com.lcode.makerchecker.controller")
public class ApiErrorResponseAdvice implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType type,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
            ServerHttpResponse response) {
        int status = response instanceof ServletServerHttpResponse servlet
                ? servlet.getServletResponse().getStatus() : 200;
        if (body instanceof Map<?, ?> map && map.containsKey("correlationId")) return body;
        if (status < 400 && !(body instanceof Map<?, ?> map && Boolean.FALSE.equals(map.get("successful"))))
            return body;
        String code = status == 401 ? "INVALID_SESSION" : status == 403 ? "ACCESS_DENIED" : "REQUEST_FAILED";
        String message = status == 401 ? "Sign in again to continue" : "The request could not be completed";
        if (body instanceof Map<?, ?> map) {
            // Only application-generated error fields, never a throwable or SQL error body.
            if (map.get("code") instanceof String value && value.matches("[A-Z0-9_]{1,64}")) code = value;
            if (status < 500 && map.get("message") instanceof String value) message = value;
        }
        Map<String, Object> result = new LinkedHashMap<>(ApiErrors.body(new ApiErrors.Error(status, code, message)));
        response.getHeaders().setCacheControl("no-store");
        return result;
    }
}
