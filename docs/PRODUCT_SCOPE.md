# RACPR – Product Scope (v1)

**Status:** agreed scope for the v1 release and its evaluation. Read together with `PROJECT_OVERVIEW.md` and `architecture.md`.
**Rule for humans and AI agents:** anything not listed under "In scope" is out of scope. Change this file in a PR first, then change the code.

---

## 1. Product statement

RACPR is a self-healing agent and controller for Linux hosts. It detects failures in systemd-managed services, diagnoses the likely root cause using service dependencies and host metrics, applies only pre-registered and policy-gated fixes, verifies that the application really recovered, asks a human to approve risky actions, and records an audit trail of every decision.

**What it is not:** a generic automation platform, a script runner, a Kubernetes operator, or a monitoring system replacement.

## 2. Positioning and honesty rules

- Dependency checks before remediation exist in prior work, including patents. v1 does **not** claim novelty of that idea.
- v1 claims only: an open, tested implementation of policy-gated, verification-driven remediation, **measured** against three baselines on four failure classes.
- Baselines: **B2** systemd `Restart=on-failure`; **B3** alert-triggered restart (stands in for the Alertmanager-to-playbook pattern); **B4** RACPR.
- Literature and patent review must be finished and cited before any novelty wording is used in the report.
- Never write expected or sample numbers as results. Only measured data from `experiments/results/`.

## 3. Supported failure classes (the complete v1 list)

| ID | Class | Evidence signature | Diagnosis | Remediation | Verification | Default approval |
|---|---|---|---|---|---|---|
| FC1 (F1) | Crash | unit FAILED or INACTIVE, upstream all ACTIVE | the service itself | `START_SERVICE` | unit ACTIVE and health target healthy for the window | automatic |
| FC2 (F3) | Dependency down | health target unhealthy, service ACTIVE, an upstream not ACTIVE | deepest failing upstream | `START_SERVICE` on the dependency; **refuse** restart of the dependent | dependency ACTIVE, dependent's health healthy for the window | automatic |
| FC3 (F2) | Hang | health target unhealthy, service ACTIVE, all upstream ACTIVE, disk fine | the service itself (application-level fault) | `RESTART_SERVICE` | health target healthy for the window | per profile: `auto`, `approval` or `never` |
| FC4 (F9) | Disk pressure | disk usage on the service's mount at or above its threshold, and the health target failing or the threshold exceeded | the disk | `CLEAN_PATH` for that service (fixed directory configured on the agent) | usage below threshold and health healthy | `approval` by default |
| FC5 (F4) | Memory leak (stretch) | per-unit memory trend above limit | the service itself | `RESTART_SERVICE` in the profile's policy | memory back under limit, health healthy | per profile |

IDs in brackets map to the scenarios in `PROJECT_OVERVIEW.md` section 10 (F9 is new). FC5 is cut first if time runs out.

Not supported in v1 (listed as future work): bad configuration rollback, port conflicts, certificate expiry, CPU starvation, Kubernetes, containers, cross-host orchestration, ML-based prediction.

## 4. Action catalog (typed, pre-registered)

| Action | Executed by agent as | Reversible | Notes |
|---|---|---|---|
| `START_SERVICE` | `systemctl start <unit>` | yes | auto-approved by default |
| `RESTART_SERVICE` | `systemctl restart <unit>` | no | gated by the profile's `restart` mode |
| `CLEAN_PATH` | deletes regular files older than N minutes matching a pattern inside **one directory configured on the agent** for that service | no | the controller sends only the service name; the **path never travels over the API**; never follows symlinks, never leaves the directory, refuses `/` and empty paths |
| `WAIT`, `DEEP_HEALTH_CHECK` | no OS command / re-run health check | yes | observation only |

New action types are added only by PR, with an executor, tests and a reversibility flag. **No API accepts a command string or a script.**

## 5. Service profiles

Profiles extend the existing dependency file. Every new field is optional, and files without them must behave exactly as before.

```yaml
services:
  demo-web:
    unit: demo-web.service          # optional, default: <name>.service
    dependsOn: [racpr-mariadb]
    importance: high                 # LOW | MEDIUM | HIGH | CRITICAL
    healthTarget: website
    allowedActions: [START_SERVICE, RESTART_SERVICE, CLEAN_PATH]
    restart: approval                # auto | approval | never   (default: approval)
    diskMount: /var/lib/racpr-demo   # optional; enables the disk rule
    diskThresholdPercent: 90         # required with diskMount, 1-100
  racpr-mariadb:
    dependsOn: []
    importance: critical
    allowedActions: [START_SERVICE]
    restart: never
healthTargets:
  website:
    url: http://localhost:8088/
    timeoutMs: 2000
```

Validation: unknown action names, unknown `restart` values, `diskMount` without a threshold, `CLEAN_PATH` without `diskMount`, cycles and undefined dependencies all fail at startup with a clear message. The global policy whitelist remains a second, independent gate.

## 6. Safety model (unchanged and extended)

1. Prediction is not permission. Only the Policy Guard authorises actions.
2. Gates run before ranking; a good score never overrides a failed gate.
3. Whitelist per host **and** per profile; agent re-checks before executing.
4. Agents authenticate with `X-Agent-Token`; administrators with `X-Admin-Token`. Tokens come from environment variables or untracked config, never from the repository.
5. Approval-required actions wait in `PENDING_APPROVAL` and expire after `policy.approval.timeoutMinutes` into `ESCALATED`.
6. Every decision, approval, rejection, action and verification result is written to the audit log.
7. A single switch (`policy.enabled=false`) puts the controller in observe-only mode.

## 7. Interfaces

**Existing:** `POST /api/v1/telemetry`, `GET /api/v1/agents/{hostId}/actions/pending`, `POST /api/v1/actions/{actionId}/result`, `GET /api/v1/incidents`, `GET /api/v1/incidents/{id}`.

**New in v1:**

| Method | Path | Auth | Purpose |
|---|---|---|---|
| GET | `/api/v1/hosts` | admin | known hosts and last-seen time |
| GET | `/api/v1/hosts/{hostId}/state` | admin | latest snapshot and per-service state |
| GET | `/api/v1/profiles` | admin | loaded profiles and dependency graph (read-only) |
| POST | `/api/v1/incidents/{id}/approve` | admin | approve the pending action |
| POST | `/api/v1/incidents/{id}/reject` | admin | reject it; incident becomes `ESCALATED` |
| GET | `/api/v1/audit?limit=N` | admin | most recent audit entries |
| GET | `/` | none (static) | dashboard; it calls the API with the admin token the user enters |

**Shared contract additions (`common`):** `ActionType.CLEAN_PATH`, `DiskUsage(mountPoint, totalBytes, usedBytes)`, `TelemetrySnapshot.disks` (list), `ServiceStatus.memoryBytes` (nullable). Old JSON and old constructors must keep working.

## 8. Dashboard (one static page served by the controller)

- Hosts and services with state colours, and the dependency graph.
- Incident list with status; incident detail shows symptoms, root cause and confidence, candidate actions, **every gate result with its reason**, action result and verification outcome.
- Approve and Reject buttons for `PENDING_APPROVAL` incidents.
- Counter: restarts refused by the Policy Guard.
- No framework and no build step; plain HTML, CSS and JavaScript.

## 9. Audit log

Append-only JSON Lines file, one object per line: `ts`, `incidentId`, `hostId`, `type`, `detail`, `actor` (`system` or `admin`). Path set by `racpr.audit.path`. v1 does **not** reload incidents after a restart; full database persistence is future work and must be stated as a limitation.

## 10. Packaging and demo

- `install.sh` and `uninstall.sh` for the controller and the agent: create the systemd units, the config files with generated tokens, and a polkit rule limited to the units listed in the agent config.
- `README.md` quickstart: from a clean Arch or Ubuntu VM to a running demo in under 15 minutes.
- Demo kit: demo web app, isolated demo database unit, one fault injector per failure class, and a `demo.sh` that walks through all of them.

## 11. Evaluation (frozen)

| Item | Value |
|---|---|
| Scenarios | F1 crash, F2 hang, F3 database down, F9 disk pressure |
| Approaches | B2 systemd, B3 alert-triggered restart, B4 RACPR |
| Trials per cell | 5 (report medians and ranges; no significance claims) |
| Metrics | recovery rate, time to recovery from an independent probe, detection time, downtime, unnecessary restarts, final incident status, resolved time |
| Harness | `experiments/` (raw probe files kept, one tested recovery metric) |
| Rules | same harness version for every cell; no code or config change between cells of one comparison; failed or aborted trials are kept and reported |

Known threats to validity, to be stated in the report: one demo application, one host, a naive B3, B2 without a watchdog for hangs, intervals of the agent (collect and poll) affect B4's timing.

## 12. Definition of done (per failure class)

1. Profile fields and diagnosis rule implemented with unit tests, including negative cases.
2. Agent executor (if new) with tests that prove nothing runs for non-whitelisted input.
3. Fault injector script under `experiments/`.
4. An integration test that drives the class end to end without real systemd.
5. Five measured trials for each approach, kept in `experiments/results/`.
6. The dashboard shows the incident with its gate decisions.

## 13. Cut order if time runs short

1. FC5 memory leak
2. Dashboard dependency graph (keep the tables)
3. Audit-log reload and anything marked stretch
4. Never cut: tests, the evaluation, the safety rules in section 6.

## 14. Ownership

| Area | Owner |
|---|---|
| `agent/`, `experiments/` injectors, `install.sh` | Madhan |
| `controller/` (profiles, rules, approval, auth, audit, dashboard endpoints) | Hafil |
| `common/`, `docs/`, root poms, CI, dashboard page | both, reviewed by the other |

## 15. Timeline (Sat 12 Dec to Fri 18 Dec, buffer Sat 19 Dec)

| Day | Milestone |
|---|---|
| Sat | This document merged; `common` contract PR; profile loader |
| Sun | Disk and memory collectors, `CLEAN_PATH` executor; hang rule and candidate generation |
| Mon | Injectors and harness scenarios; approval endpoints, auth, audit log |
| Tue | Dashboard; state endpoints and per-class integration tests |
| Wed | Installers and demo script; full integration run; **feature freeze** |
| Thu | Experiments run unattended; report written in parallel |
| Fri | Analysis, report, README, demo rehearsal |