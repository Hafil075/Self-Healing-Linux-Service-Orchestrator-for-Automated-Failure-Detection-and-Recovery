package com.racpr.agent.collect;

import java.util.Collection;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates service names against a strict character pattern and an explicit allow-list
 * before any OS command is constructed.
 */
public class ServiceWhitelist {

    private static final Pattern VALID_SERVICE_NAME = Pattern.compile("[A-Za-z0-9_.@-]+");

    private final Set<String> allowedServices;

    public ServiceWhitelist(Collection<String> allowedServices) {
        if (allowedServices == null) {
            throw new IllegalArgumentException("allowedServices must not be null");
        }
        for (String service : allowedServices) {
            if (!matchesPattern(service)) {
                throw new IllegalArgumentException("Invalid service name in whitelist: " + service);
            }
        }
        this.allowedServices = Set.copyOf(allowedServices);
    }

    public boolean isAllowed(String serviceName) {
        return matchesPattern(serviceName) && allowedServices.contains(serviceName);
    }

    public void requireAllowed(String serviceName) {
        if (!isAllowed(serviceName)) {
            throw new IllegalArgumentException("Service is not whitelisted or invalid: " + serviceName);
        }
    }

    public Set<String> allowedServices() {
        return allowedServices;
    }

    private static boolean matchesPattern(String serviceName) {
        return serviceName != null && VALID_SERVICE_NAME.matcher(serviceName).matches();
    }
}
