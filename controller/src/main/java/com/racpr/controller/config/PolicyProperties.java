package com.racpr.controller.config;

import com.racpr.common.model.ActionType;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Validated controller policy, safety-gate, rate-limit, and risk-scoring configuration.
 */
@ConfigurationProperties(prefix = "policy")
public class PolicyProperties {

    private Whitelist whitelist = new Whitelist();
    private List<ActionType> autoApprove = new ArrayList<>(List.of(ActionType.START_SERVICE));
    private boolean requireReversible = false;
    private int maxBlastRadius = 5;
    private RateLimit rateLimit = new RateLimit();
    private long actionTimeoutSeconds = 30;
    private RiskWeights riskWeights = new RiskWeights();
    private Verification verification = new Verification();
    private IncidentPolicy incident = new IncidentPolicy();
    private Hang hang = new Hang();
    private Approval approval = new Approval();

    @PostConstruct
    public void validate() {
        if (whitelist == null || whitelist.getServices() == null || whitelist.getActions() == null) {
            throw new IllegalStateException("policy.whitelist.services and policy.whitelist.actions must not be null");
        }
        if (autoApprove == null) {
            throw new IllegalStateException("policy.autoApprove must not be null");
        }
        if (maxBlastRadius < 0) {
            throw new IllegalStateException("policy.maxBlastRadius must not be negative");
        }
        if (rateLimit == null) {
            throw new IllegalStateException("policy.rateLimit must not be null");
        }
        if (rateLimit.getMaxActions() <= 0) {
            throw new IllegalStateException("policy.rateLimit.maxActions must be positive");
        }
        if (rateLimit.getWindowMinutes() <= 0) {
            throw new IllegalStateException("policy.rateLimit.windowMinutes must be positive");
        }
        if (actionTimeoutSeconds <= 0) {
            throw new IllegalStateException("policy.actionTimeoutSeconds must be positive");
        }
        if (riskWeights == null) {
            throw new IllegalStateException("policy.riskWeights must not be null");
        }
        if (riskWeights.getW1() < 0 || riskWeights.getW2() < 0
                || riskWeights.getW3() < 0 || riskWeights.getW4() < 0) {
            throw new IllegalStateException("policy.riskWeights must not contain negative weights");
        }
        if (verification == null) {
            throw new IllegalStateException("policy.verification must not be null");
        }
        if (verification.getWindowSeconds() <= 0) {
            throw new IllegalStateException("policy.verification.windowSeconds must be positive");
        }
        if (verification.getTimeoutSeconds() <= 0) {
            throw new IllegalStateException("policy.verification.timeoutSeconds must be positive");
        }
        if (incident == null) {
            throw new IllegalStateException("policy.incident must not be null");
        }
        if (incident.getClearSnapshots() <= 0) {
            throw new IllegalStateException("policy.incident.clearSnapshots must be positive");
        }
        if (hang == null) {
            throw new IllegalStateException("policy.hang must not be null");
        }
        if (hang.getConsecutiveSnapshots() < 1) {
            throw new IllegalStateException("policy.hang.consecutiveSnapshots must be >= 1");
        }
        if (approval == null) {
            throw new IllegalStateException("policy.approval must not be null");
        }
        if (approval.getTimeoutMinutes() < 1) {
            throw new IllegalStateException("policy.approval.timeoutMinutes must be >= 1");
        }
    }

    public Whitelist getWhitelist() {
        return whitelist;
    }

    public void setWhitelist(Whitelist whitelist) {
        this.whitelist = whitelist;
    }

    public List<ActionType> getAutoApprove() {
        return autoApprove;
    }

    public void setAutoApprove(List<ActionType> autoApprove) {
        this.autoApprove = autoApprove;
    }

    public boolean isRequireReversible() {
        return requireReversible;
    }

    public void setRequireReversible(boolean requireReversible) {
        this.requireReversible = requireReversible;
    }

    public int getMaxBlastRadius() {
        return maxBlastRadius;
    }

    public void setMaxBlastRadius(int maxBlastRadius) {
        this.maxBlastRadius = maxBlastRadius;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public long getActionTimeoutSeconds() {
        return actionTimeoutSeconds;
    }

    public void setActionTimeoutSeconds(long actionTimeoutSeconds) {
        this.actionTimeoutSeconds = actionTimeoutSeconds;
    }

    public RiskWeights getRiskWeights() {
        return riskWeights;
    }

    public void setRiskWeights(RiskWeights riskWeights) {
        this.riskWeights = riskWeights;
    }

    public Verification getVerification() {
        return verification;
    }

    public void setVerification(Verification verification) {
        this.verification = verification;
    }

    public IncidentPolicy getIncident() {
        return incident;
    }

    public void setIncident(IncidentPolicy incident) {
        this.incident = incident;
    }

    public Hang getHang() {
        return hang;
    }

    public void setHang(Hang hang) {
        this.hang = hang;
    }

    public Approval getApproval() {
        return approval;
    }

    public void setApproval(Approval approval) {
        this.approval = approval;
    }

    public static class Whitelist {
        private List<String> services = new ArrayList<>();
        private List<ActionType> actions = new ArrayList<>();

        public List<String> getServices() {
            return services;
        }

        public void setServices(List<String> services) {
            this.services = services;
        }

        public List<ActionType> getActions() {
            return actions;
        }

        public void setActions(List<ActionType> actions) {
            this.actions = actions;
        }
    }

    public static class RateLimit {
        private int maxActions = 3;
        private long windowMinutes = 10;

        public int getMaxActions() {
            return maxActions;
        }

        public void setMaxActions(int maxActions) {
            this.maxActions = maxActions;
        }

        public long getWindowMinutes() {
            return windowMinutes;
        }

        public void setWindowMinutes(long windowMinutes) {
            this.windowMinutes = windowMinutes;
        }
    }

    public static class RiskWeights {
        private double w1 = 0.30;
        private double w2 = 0.30;
        private double w3 = 0.20;
        private double w4 = 0.20;

        public double getW1() {
            return w1;
        }

        public void setW1(double w1) {
            this.w1 = w1;
        }

        public double getW2() {
            return w2;
        }

        public void setW2(double w2) {
            this.w2 = w2;
        }

        public double getW3() {
            return w3;
        }

        public void setW3(double w3) {
            this.w3 = w3;
        }

        public double getW4() {
            return w4;
        }

        public void setW4(double w4) {
            this.w4 = w4;
        }
    }

    public static class Verification {
        private long windowSeconds = 30;
        private long timeoutSeconds = 60;

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }

        public long getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(long timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }
    }

    public static class IncidentPolicy {
        private int clearSnapshots = 3;

        public int getClearSnapshots() {
            return clearSnapshots;
        }

        public void setClearSnapshots(int clearSnapshots) {
            this.clearSnapshots = clearSnapshots;
        }
    }

    public static class Hang {
        private int consecutiveSnapshots = 3;

        public int getConsecutiveSnapshots() {
            return consecutiveSnapshots;
        }

        public void setConsecutiveSnapshots(int consecutiveSnapshots) {
            this.consecutiveSnapshots = consecutiveSnapshots;
        }
    }

    public static class Approval {
        private long timeoutMinutes = 30;

        public long getTimeoutMinutes() {
            return timeoutMinutes;
        }

        public void setTimeoutMinutes(long timeoutMinutes) {
            this.timeoutMinutes = timeoutMinutes;
        }
    }
}
