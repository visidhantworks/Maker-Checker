package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.InMemoryDevOtpDeliveryService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@ControllerAdvice(assignableTypes = ConfirmationController.class)
@Profile("dev & !prod & !production")
@ConditionalOnProperty(prefix = "makerchecker.otp", name = "dev-delivery-enabled", havingValue = "true")
public class DevOtpResponseAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request,
            ServerHttpResponse response) {
        if (!(body instanceof Map<?, ?> result) || !"OTP_ISSUED".equals(result.get("code"))
                || !(request instanceof ServletServerHttpRequest servletRequest)) {
            return body;
        }
        Object otp = servletRequest.getServletRequest().getAttribute(InMemoryDevOtpDeliveryService.REQUEST_OTP_ATTRIBUTE);
        if (!(otp instanceof String)) {
            return body;
        }
        Map<Object, Object> demoResult = new LinkedHashMap<>(result);
        demoResult.put("demoOtp", otp);
        response.getHeaders().setCacheControl("no-store");
        return demoResult;
    }
}
