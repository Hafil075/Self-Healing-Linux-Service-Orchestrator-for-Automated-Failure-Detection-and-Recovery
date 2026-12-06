package com.racpr.agent.action;

import com.racpr.common.model.ActionType;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;

/**
 * Explicit allow-list of {@link ActionType} values the agent is permitted to execute.
 */
public class ActionWhitelist {

    private final Set<ActionType> allowedActions;

    public ActionWhitelist(Collection<ActionType> allowedActions) {
        if (allowedActions == null) {
            throw new IllegalArgumentException("allowedActions must not be null");
        }
        EnumSet<ActionType> set = EnumSet.noneOf(ActionType.class);
        for (ActionType type : allowedActions) {
            if (type == null) {
                throw new IllegalArgumentException("allowedActions must not contain null");
            }
            set.add(type);
        }
        this.allowedActions = Set.copyOf(set);
    }

    public boolean isAllowed(ActionType type) {
        return type != null && allowedActions.contains(type);
    }

    public Set<ActionType> allowedActions() {
        return allowedActions;
    }
}
