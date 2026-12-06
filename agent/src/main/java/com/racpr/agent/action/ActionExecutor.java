package com.racpr.agent.action;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;

public interface ActionExecutor {
    ActionResult execute(ActionCommand command);
}
