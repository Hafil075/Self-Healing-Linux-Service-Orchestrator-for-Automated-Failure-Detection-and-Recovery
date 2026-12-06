# RACPR – Architecture

**Scope:** the technical design that code must follow. For the *why*, the principles, the roadmap and the evaluation plan, read `PROJECT_OVERVIEW.md`.
**Status:** v0.1 (design baseline). Items marked **[proposed]** are not yet agreed or built. Items marked **[frozen]** change only by PR with both teammates' approval.
**Rule for humans and AI agents:** do not add modules, packages, dependencies, endpoints or DTO fields that are not described here without updating this file first.

---

## 1. Architectural drivers

| Driver | Consequence for the design |
|---|---|
| Safety over speed | A separate Policy Guard with independent gates sits between diagnosis and execution |
| Explainability (research paper) | Rule-based core, every decision stored with its evidence |
| Prediction must not act | Prediction output feeds monitoring and diagnosis only, never the executor |
| Agents run on production-like hosts | Agent is small, pull-based and executes whitelisted actions only |
| Testing without real servers | All OS calls sit behind interfaces so unit tests use fakes |
| Two developers, two AI agents | Strict module boundaries, shared DTOs, ownership per module |

---

## 2. Module view **[frozen]**

```
              ┌────────────┐
              │   common   │   DTOs, enums, constants. No Spring, no I/O, no logic.
              └─────▲──────┘
          ┌─────────┴─────────┐
   ┌──────┴──────┐     ┌──────┴───────┐
   │    agent    │     │  controller  │
   └─────────────┘     └──────────────┘
   agent  ──✗──►  controller        (forbidden)
   controller ─✗─► agent            (forbidden)
```

| Module | Packaging | Spring Boot app | Default port | Owner **[proposed]** |
|---|---|---|---|---|
| `common` | jar (library) | no | n/a | shared |
| `agent` | executable jar | yes | 8081 | Madhan |
| `controller` | executable jar | yes | 8080 | Hafil |

Rules:
- `common` may depend only on the JDK (plus plain annotations if truly needed). It must not use Spring.
- The two applications communicate **only** through REST using `common` DTOs.
- No class from `agent` is imported in `controller` and vice versa. This is enforced by ArchUnit tests **[proposed]**.

---

## 3. Deployment view

```
┌──────────────── Controller host ────────────────┐
│  controller (Spring Boot, :8080)                │
│  MySQL (:3306)  ← docker compose                │
└───────────────▲─────────────────────────────────┘
                │ HTTPS (agent initiates every call)
   ┌────────────┴────────────┐   ┌─────────────────────────┐
   │ Ubuntu VM 1             │   │ Ubuntu VM 2 (later)     │
   │ agent (:8081, local)    │   │ agent                   │
   │ apache2, mysql, ...     │   │ ...                     │
   │ systemd + journald      │   │                         │
   └─────────────────────────┘   └─────────────────────────┘
```

- **The agent initiates all communication.** It pushes telemetry and pulls approved actions. The controller never opens a connection into a VM, so no inbound command endpoint exists on agents.
- The agent's own HTTP port is for local health/diagnostics only and must not run actions.
- Real systemd testing needs Linux (WSL2 with systemd, Multipass or a VM). Windows can only run the unit tests that use fakes.

---

## 4. Agent design

### 4.1 Responsibilities
1. Collect telemetry (systemd state, application health, later host metrics and journal excerpts).
2. Send `TelemetrySnapshot` to the controller on a schedule.
3. Poll the controller for approved actions.
4. Execute **only** whitelisted actions with a timeout, then report an `ActionResult`.

The agent **never** decides what to recover.

### 4.2 Planned package layout
```
com.racpr.agent
 ├── AgentApplication
 ├── config        AgentProperties (host id, controller URL, whitelist, intervals)
 ├── collect       SystemdStateCollector, HttpHealthChecker, (later) MetricsCollector, LogCollector
 ├── os            CommandRunner (interface) + ProcessCommandRunner (real) + FakeCommandRunner (tests)
 ├── report        TelemetrySender (REST client)
 ├── action        ActionPoller, ActionExecutor, ActionWhitelist
 └── scheduler     collection and polling schedules
```

### 4.3 Key interfaces **[proposed]**
```java
// os
public interface CommandRunner {
    CommandOutput run(List<String> args, Duration timeout);   // argument list, never a shell string
}

// collect
public interface ServiceStateCollector {
    ServiceStatus collect(String serviceName);                // name must be whitelisted
}
public interface HealthChecker {
    HealthCheckResult check(HealthTarget target);
}

// action
public interface ActionExecutor {
    ActionResult execute(ActionCommand command);              // rejects anything not whitelisted
}
```

### 4.4 Agent safety rules **[frozen]**
- OS commands are built as `List<String>` arguments. No `sh -c`, no string concatenation.
- Service names and action types are checked against the configured whitelist **before** any command is built.
- Every command has a timeout. Output size is capped.
- An action is executed only if it came from the controller as an approved `ActionCommand` carrying a valid action id.
- Every execution is logged locally with the action id, arguments and result.

### 4.5 systemd data source
```
systemctl show <service> --property=ActiveState,SubState,NRestarts,ActiveEnterTimestamp
```
Parsed as `KEY=VALUE` lines. A missing or unknown service yields a `ServiceStatus` with state `unknown`, not an exception.

---

## 5. Controller design

### 5.1 Responsibilities
Receive telemetry, detect problems, build the dependency view, diagnose, estimate risk, choose and gate actions, dispatch approved actions, verify outcomes, roll back or escalate, and record every incident.

### 5.2 Planned package layout
```
com.racpr.controller
 ├── ControllerApplication
 ├── api            TelemetryController, ActionController, IncidentController (REST)
 ├── telemetry      TelemetryService, normalisation, repository
 ├── detection      FailureDetector (abnormal state, repeated patterns)
 ├── dependency     DependencyGraph, DependencyConfigLoader
 ├── diagnosis      DiagnosisEngine, Diagnosis, EvidenceItem
 ├── prediction     RiskEstimator (rules first; ML plug-in later)
 ├── risk           ActionCandidateGenerator, RiskEvaluator
 ├── policy         PolicyGuard, SafetyGate (interface), gate implementations
 ├── recovery       ActionPlanner, ActionQueue
 ├── verification   VerificationManager
 ├── incident       Incident, IncidentRepository, IncidentService
 └── config         ControllerProperties, whitelist/policy config
```

### 5.3 Internal pipeline
```
TelemetrySnapshot
      │
      ▼
 FailureDetector ──► symptoms
      │
      ▼
 RiskEstimator ──► risk level   (affects monitoring only)
      │
      ▼
 DependencyGraph ──► relevant upstream/downstream view
      │
      ▼
 DiagnosisEngine ──► Diagnosis(likelyRootCause, confidence, evidence[])
      │
      ▼
 ActionCandidateGenerator ──► candidate actions
      │
      ▼
 PolicyGuard ──► gates pass/fail per candidate      (independent gates)
      │
      ▼
 RiskEvaluator ──► rank ONLY the candidates that passed
      │
      ├── none passed ──► Escalate
      ▼
 ActionQueue ──► agent pulls ──► ActionResult
      │
      ▼
 VerificationManager ──► verified? ──► Rollback / Escalate / Close
      │
      ▼
 IncidentService (stores everything)
```
Important ordering: **gates run before ranking.** A low risk score can never rescue a candidate that failed a gate.

### 5.4 Key interfaces **[proposed]**
```java
public interface SafetyGate {
    String name();
    GateResult evaluate(ActionCandidate candidate, IncidentContext context);  // pass/fail + reason
}

public interface RiskEstimator {
    RiskAssessment estimate(ServiceHistory history);   // output never triggers an action by itself
}

public interface DiagnosisEngine {
    Diagnosis diagnose(IncidentContext context, DependencyGraph graph);
}
```

### 5.5 Policy Guard gates (initial set)
| Gate | Fails when |
|---|---|
| `WhitelistGate` | Action type or target service is not whitelisted |
| `PermissionGate` | Action requires approval level the system does not have |
| `PreconditionGate` | Required state not met (for example target already active, cooldown not over) |
| `ReversibilityGate` | Action is irreversible and policy demands reversibility |
| `ImpactGate` | Estimated blast radius exceeds the configured limit |
| `RateLimitGate` | Too many actions on this service/host within the window (restart-loop protection) |

All gates must pass. Each gate returns a reason that is stored in the incident record.

### 5.6 Risk scoring **[proposed weights tuned by experiment]**
```
R(a) = w1·B(a) + w2·D(a) + w3·U(a) + w4·I(a)
```
Used only to rank candidates that already passed all gates. Weights live in configuration, not code.

### 5.7 Verification
After an action, the `VerificationManager` checks, in order: service state, application endpoint, dependency availability, error rate/latency, then stability across the observation window. Success is declared only when all pass for the whole window.

### 5.8 Incident lifecycle
```
OPEN ─► DIAGNOSED ─► ACTION_APPROVED ─► ACTION_EXECUTED ─► VERIFYING ─┬─► RESOLVED
  │                                                                    ├─► ROLLED_BACK
  └────────────────────────────► ESCALATED ◄───────────────────────────┘
```
Every transition is timestamped and stored.

---

## 6. Shared contract (`common`) **[frozen once merged]**

Changing any field requires approval from both teammates.

```java
public enum ActiveState { ACTIVE, INACTIVE, FAILED, ACTIVATING, DEACTIVATING, UNKNOWN }

public record ServiceStatus(
    String serviceName,
    ActiveState activeState,
    String subState,
    int restartCount,
    Instant observedAt) {}

public record HealthCheckResult(
    String targetName,
    String url,
    Integer httpStatus,      // null if no response
    long latencyMs,
    boolean healthy,
    String errorMessage,     // null when healthy
    Instant checkedAt) {}

public record TelemetrySnapshot(
    String hostId,
    Instant collectedAt,
    List<ServiceStatus> services,
    List<HealthCheckResult> healthChecks) {}
```

Added in later phases (not to be created earlier):
```java
public enum ActionType { WAIT, DEEP_HEALTH_CHECK, RESTART_SERVICE, START_SERVICE /* extend only via PR */ }

public record ActionCommand(String actionId, String hostId, ActionType type,
                            String targetService, Duration timeout) {}

public record ActionResult(String actionId, boolean success,
                           String summary, long durationMs, Instant finishedAt) {}
```
Notes: records are immutable; use `Instant` for time; no framework annotations in `common`.

---

## 7. REST contract **[proposed v0]**

All calls are initiated by the agent. Authenticated HTTPS with a per-agent token (mutual TLS later).

| Method | Path | Caller | Purpose | Body → Response |
|---|---|---|---|---|
| POST | `/api/v1/telemetry` | agent | Submit a snapshot | `TelemetrySnapshot` → `202 Accepted` |
| GET | `/api/v1/agents/{hostId}/actions/pending` | agent | Pull approved actions | → `List<ActionCommand>` (may be empty) |
| POST | `/api/v1/actions/{actionId}/result` | agent | Report execution outcome | `ActionResult` → `200 OK` |
| GET | `/api/v1/incidents` | dashboard/human | List incidents | → incident summaries |
| GET | `/api/v1/incidents/{id}` | dashboard/human | Incident detail with evidence and gate decisions | → incident detail |

Rules:
- No endpoint accepts a command string or script.
- Unknown action types are rejected with `400`.
- Telemetry intake never triggers an action synchronously; processing is separate from the request.

---

## 8. Data model (MySQL) **[proposed]**

| Table | Key columns | Purpose |
|---|---|---|
| `hosts` | `host_id`, name, registered_at, last_seen_at | Known agents |
| `service_observations` | host_id, service_name, active_state, sub_state, restart_count, observed_at | Time-series of service state |
| `health_observations` | host_id, target_name, url, http_status, latency_ms, healthy, error_message, checked_at | Application-level probes |
| `incidents` | id, host_id, status, root_cause, confidence, opened_at, closed_at | One row per incident |
| `incident_events` | incident_id, seq, type, detail_json, at | Ordered log: symptoms, candidates, gate results, action, verification, rollback |
| `actions` | action_id, incident_id, host_id, type, target, status, result_summary, created_at, finished_at | Approved and executed actions |
| `audit_log` | id, actor, event, detail_json, at | Append-only security/audit trail |

Conventions: index `(host_id, observed_at)` on observation tables; schema changes go through versioned migrations (Flyway or Liquibase, pick one before Phase 1 storage); store only measured data, never invented values.

---

## 9. Configuration

### 9.1 Dependency graph file (controller) **[proposed]**
```yaml
services:
  apache2:
    dependsOn: [mysql]
    healthTarget: website
    importance: high
  mysql:
    dependsOn: []
    importance: critical
healthTargets:
  website:
    url: http://localhost/health
    timeoutMs: 2000
```
Meaning: `apache2` depends on `mysql`. If `website` is unhealthy while `apache2` is active and `mysql` is not, the likely root cause is `mysql`.

### 9.2 Agent configuration
```yaml
agent:
  hostId: vm-1
  controllerUrl: https://controller:8080
  collectIntervalSeconds: 10
  pollIntervalSeconds: 5
  whitelist:
    services: [apache2, mysql]
    actions: [RESTART_SERVICE, START_SERVICE]
```

### 9.3 Controller policy configuration
Weights `w1..w4`, impact limit, rate-limit window and count, observation window length, and which action types are auto-approved versus needing administrator approval. All configurable, none hard-coded.

Secrets (database passwords, tokens) come from environment variables or `.env` (git-ignored). Only `.env.example` is committed.

---

## 10. Key sequences

### 10.1 Telemetry path
```
Agent scheduler ─► SystemdStateCollector + HttpHealthChecker
                ─► TelemetrySender ── POST /api/v1/telemetry ──► Controller
Controller: store observations ─► FailureDetector ─► (if abnormal) open/update incident
```

### 10.2 Phase 1 scenario: database down, website erroring
```
1. Agent reports: apache2=ACTIVE, mysql=INACTIVE, website unhealthy (HTTP 500)
2. FailureDetector: symptom = website unhealthy while apache2 active
3. DependencyGraph: apache2 dependsOn mysql → mysql is INACTIVE
4. DiagnosisEngine: likelyRootCause = mysql, confidence = high
5. Candidates: RESTART apache2, START mysql, ESCALATE
6. PolicyGuard: RESTART apache2 → fails PreconditionGate/impact reasoning (root cause is upstream);
                START mysql → passes all gates
7. RiskEvaluator ranks passed candidates → START mysql
8. ActionQueue holds ActionCommand(START_SERVICE, mysql)
9. Agent polls, validates whitelist, executes, posts ActionResult
10. VerificationManager: mysql ACTIVE, website healthy, stable for the window → RESOLVED
11. Incident record stores every step, including why the Apache restart was refused
```

### 10.3 Failed verification
```
ActionResult success but website still unhealthy
  ─► VerificationManager marks failure
  ─► reversible action?  yes: rollback via approved reversal   no: stop automatic actions
  ─► ESCALATED, incident keeps full evidence
```

---

## 11. Cross-cutting concerns

| Concern | Decision |
|---|---|
| Error handling | Collectors never throw for expected failures; they return `unknown`/unhealthy results. Unexpected errors are logged and surfaced as an incident event, not swallowed |
| Time | Use `Instant` (UTC) everywhere; inject a `Clock` so tests control time |
| Logging | Structured JSON logs; the audit log is separate and append-only |
| Idempotency | Every action has a unique `actionId`; the agent ignores an id it has already executed |
| Resilience | If the controller is unreachable, the agent keeps collecting, buffers a bounded number of snapshots, and takes **no** recovery action on its own |
| Timeouts | Every external call (HTTP check, command, REST) has an explicit timeout |
| Overhead | Collection interval and payload size must be measurable, since resource overhead is an evaluation metric |

---

## 12. Testing strategy

| Level | Approach |
|---|---|
| Unit | JUnit 5 with `FakeCommandRunner` and fake clocks. Every diagnosis rule, gate and scoring function has tests, including negative cases |
| Component | Spring Boot tests for REST endpoints and repositories (Testcontainers MySQL when added) |
| Architecture | ArchUnit rules: `agent`↔`controller` independence, `common` has no Spring, gates run before ranking **[proposed]** |
| System / experiment | Fault-injection scripts in `experiments/` against real Ubuntu VMs (Phase 1 scenario first). Results are real measurements only |

CI runs `mvn -B clean verify` on every pull request. Tests that need real `systemctl` are tagged and excluded from the default CI run.

---

## 13. Enforcement checklist **[proposed]**

- [ ] ArchUnit tests for module and package boundaries
- [ ] `CODEOWNERS` for per-module review
- [ ] Pull request template with scope, DTO-change and test checkboxes
- [ ] `build` required as a status check on `main`
- [ ] `AGENTS.md` points agents at `PROJECT_OVERVIEW.md` and this file

---

## 14. Decision log

| # | Decision | Reason |
|---|---|---|
| D1 | Maven multi-module: `common`, `agent`, `controller` | Clear boundaries, shared contract |
| D2 | Agent and controller independent of each other | Prevent hidden coupling; each deploys alone |
| D3 | Agent initiates all communication (push telemetry, pull actions) | No inbound command surface on monitored hosts |
| D4 | Gates run before ranking | A good score must never override a failed safety check |
| D5 | Prediction output cannot trigger actions | Core research principle: prediction is not permission |
| D6 | Whitelist plus argument-list commands | Eliminates arbitrary command execution and injection |
| D7 | OS access behind interfaces | Unit-testable on Windows without systemd |
| D8 | Rule-based core, optional ML plug-in | Explainability, safety and a working system without ML |
| D9 | Everything stored in the incident record | Needed for debugging, evaluation and the paper |

Add a new row, in a PR, whenever the architecture changes.
