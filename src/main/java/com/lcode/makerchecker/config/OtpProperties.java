
package com.lcode.makerchecker.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
@Validated 
@Component
@ConfigurationProperties(prefix = "makerchecker.otp")
public class OtpProperties {
    @Min(1)
    private long ttlSeconds = 300;
    @Min(1)
    private int maxAttempts = 5;
    @Min(1)
    private int maxRegenerations = 3;
    @Min(1)
    private long regenerationIntervalSeconds = 30;

    private boolean devDeliveryEnabled = false;

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    public void setTtlSeconds(long ttlSeconds) {
        this.ttlSeconds = ttlSeconds;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public int getMaxRegenerations() {
        return maxRegenerations;
    }

    public void setMaxRegenerations(int maxRegenerations) {
        this.maxRegenerations = maxRegenerations;
    }

    public long getRegenerationIntervalSeconds() {
        return regenerationIntervalSeconds;
    }

    public void setRegenerationIntervalSeconds(
            long regenerationIntervalSeconds) {
        this.regenerationIntervalSeconds = regenerationIntervalSeconds;
    }
    public boolean isDevDeliveryEnabled() {
    return devDeliveryEnabled;
    }

    public void setDevDeliveryEnabled(boolean devDeliveryEnabled) {
        this.devDeliveryEnabled = devDeliveryEnabled;
    }
}
