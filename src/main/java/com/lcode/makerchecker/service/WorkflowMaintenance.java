package com.lcode.makerchecker.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "makerchecker.workflow.jobs-enabled", havingValue = "true")
public class WorkflowMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(WorkflowMaintenance.class);
    private final ReturnedRequestExpiryService expiry;
    private final int days;
    public WorkflowMaintenance(ReturnedRequestExpiryService expiry,
            @Value("${makerchecker.workflow.returned-open-days:7}") int days) {
        if (days < 2 || days > 365) throw new IllegalArgumentException("Returned expiry must be 2-365 days");
        this.expiry = expiry;
        this.days = days;
    }
    @Scheduled(fixedDelayString = "${makerchecker.workflow.expiry-delay-ms:60000}",
            initialDelayString = "${makerchecker.workflow.expiry-initial-delay-ms:60000}")
    public void maintain() {
        int expired = expiry.expireDueRequests(days);
        int warned = expiry.warnDueRequests(days);
        if (expired > 0 || warned > 0) {
            LOG.info("Returned-request maintenance: {} expired, {} warned", expired, warned);
        }
    }
}
