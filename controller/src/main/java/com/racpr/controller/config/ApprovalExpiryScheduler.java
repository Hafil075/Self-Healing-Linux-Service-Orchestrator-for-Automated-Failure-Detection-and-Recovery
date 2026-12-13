package com.racpr.controller.config;

import com.racpr.controller.incident.IncidentService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

/**
 * Periodically expires stale {@code PENDING_APPROVAL} incidents when scheduling is enabled.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "racpr.approval.expiry-check-enabled", havingValue = "true", matchIfMissing = true)
public class ApprovalExpiryScheduler {

    private final IncidentService incidentService;

    public ApprovalExpiryScheduler(IncidentService incidentService) {
        this.incidentService = Objects.requireNonNull(incidentService, "incidentService must not be null");
    }

    @Scheduled(fixedDelayString = "${racpr.approval.expiry-check-interval-ms:60000}")
    public void checkExpiredApprovals() {
        incidentService.expirePendingApprovals();
    }
}
