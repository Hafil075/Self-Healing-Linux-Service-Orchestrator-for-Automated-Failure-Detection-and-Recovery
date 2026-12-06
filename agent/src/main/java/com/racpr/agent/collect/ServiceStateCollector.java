package com.racpr.agent.collect;

import com.racpr.common.model.ServiceStatus;

public interface ServiceStateCollector {
    ServiceStatus collect(String serviceName);
}
