package com.racpr.controller.risk;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import com.racpr.controller.detection.Symptom;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.diagnosis.FailureClass;
import com.racpr.controller.policy.ActionCandidate;
import com.racpr.controller.policy.IncidentContext;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Generates candidate recovery actions from a {@link Diagnosis} and {@link IncidentContext}.
 */
@Component
public class ActionCandidateGenerator {

    public List<ActionCandidate> generate(Diagnosis diagnosis, IncidentContext context) {
        Objects.requireNonNull(context, "context must not be null");
        if (diagnosis == null || diagnosis.likelyRootCause() == null || diagnosis.likelyRootCause().isBlank()) {
            return List.of();
        }

        String hostId = context.snapshot().hostId();
        String rootCause = diagnosis.likelyRootCause();

        if (diagnosis.failureClass() == FailureClass.HANG) {
            return List.of(new ActionCandidate(
                    hostId,
                    ActionType.RESTART_SERVICE,
                    rootCause,
                    "Service '" + rootCause + "' is likely hung"));
        }

        if (diagnosis.failureClass() == FailureClass.DISK_PRESSURE) {
            boolean allowed = context.dependencyGraph().allowedActionsOf(rootCause)
                    .map(actions -> actions.contains(ActionType.CLEAN_PATH))
                    .orElse(true);
            if (!allowed) {
                return List.of();
            }
            return List.of(new ActionCandidate(
                    hostId,
                    ActionType.CLEAN_PATH,
                    rootCause,
                    "Disk pressure detected for service '" + rootCause + "'"));
        }

        Map<CandidateKey, ActionCandidate> deduplicated = new LinkedHashMap<>();

        Optional<ServiceStatus> rootCauseStatus = context.serviceStatus(rootCause);
        if (rootCauseStatus.isPresent()) {
            ActiveState state = rootCauseStatus.get().activeState();
            if (state == ActiveState.INACTIVE || state == ActiveState.FAILED) {
                ActionCandidate startCandidate = new ActionCandidate(
                        hostId,
                        ActionType.START_SERVICE,
                        rootCause,
                        "Likely root cause '" + rootCause + "' is in state " + state);
                deduplicated.put(new CandidateKey(ActionType.START_SERVICE, rootCause), startCandidate);
            }
        }

        for (Symptom symptom : diagnosis.symptoms()) {
            String serviceName = symptom.serviceName();
            if (serviceName == null || serviceName.isBlank()) {
                continue;
            }
            CandidateKey key = new CandidateKey(ActionType.RESTART_SERVICE, serviceName);
            deduplicated.putIfAbsent(key, new ActionCandidate(
                    hostId,
                    ActionType.RESTART_SERVICE,
                    serviceName,
                    "Service '" + serviceName + "' exhibited symptom: " + symptom.type()));
        }

        return List.copyOf(deduplicated.values());
    }

    private record CandidateKey(ActionType type, String targetService) {}
}
