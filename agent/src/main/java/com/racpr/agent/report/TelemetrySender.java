package com.racpr.agent.report;

import com.racpr.common.model.TelemetrySnapshot;

public interface TelemetrySender {
    SendOutcome send(TelemetrySnapshot snapshot);
}
