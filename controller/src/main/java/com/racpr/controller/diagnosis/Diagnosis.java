package com.racpr.controller.diagnosis;

import com.racpr.controller.detection.Symptom;

import java.util.List;
import java.util.Objects;

/**
 * Rule-based root-cause hypothesis produced by {@link DiagnosisEngine}.
 *
 * <p>{@code likelyRootCause} may be {@code null} when telemetry points to an unknown or
 * application-level fault rather than a specific managed service.
 */
public record Diagnosis(
        String likelyRootCause,
        Confidence confidence,
        List<Symptom> symptoms,
        List<EvidenceItem> evidence,
        String explanation,
        FailureClass failureClass) {

    public Diagnosis {
        Objects.requireNonNull(confidence, "confidence must not be null");
        Objects.requireNonNull(symptoms, "symptoms must not be null");
        Objects.requireNonNull(evidence, "evidence must not be null");
        if (explanation == null || explanation.isBlank()) {
            throw new IllegalArgumentException("explanation must not be blank");
        }
        if (failureClass == null) {
            failureClass = FailureClass.UNKNOWN;
        }
        symptoms = List.copyOf(symptoms);
        evidence = List.copyOf(evidence);
    }

    /**
     * Backward-compatible constructor defaulting {@code failureClass} to {@link FailureClass#UNKNOWN}.
     */
    public Diagnosis(
            String likelyRootCause,
            Confidence confidence,
            List<Symptom> symptoms,
            List<EvidenceItem> evidence,
            String explanation) {
        this(likelyRootCause, confidence, symptoms, evidence, explanation, FailureClass.UNKNOWN);
    }
}
