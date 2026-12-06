# RACPR – Project Overview, Flow and Rationale

**Project:** Self-Healing Linux Service Orchestrator for Automated Failure Detection and Recovery
**Short name:** RACPR (Risk-Aware Causal and Predictive Recovery)
**Status:** Skeleton merged. Phase 1 (monitoring and first experiment) is next.
**Audience:** both team members and every AI coding agent working in this repo.

> **Rule for everyone (humans and AI agents):** read this file and `AGENTS.md` before writing code. If a task conflicts with this document, stop and raise it. Change this document in a PR *first*, then change the code.

---

## 1. Why this project exists

### 1.1 The problem
Linux servers and cloud VMs run services that depend on each other (web server, application, database, cache). When something breaks, three things commonly go wrong:

1. **A running process is not a healthy application.** systemd may report a service as `active (running)` while the website returns errors.
2. **The visible symptom is rarely the root cause.** A website failing because its database is down is not fixed by restarting the web server.
3. **Blind recovery can make things worse.** Repeated restarts cause downtime, lose in-memory state, trigger restart loops and disrupt healthy dependent services.

### 1.2 What conventional tools do
- `systemd` with `Restart=on-failure` restarts a *single* service when its *process* exits. It has no view of dependency health or application correctness.
- Threshold-based monitoring (for example "memory > 90%, then restart") reacts to numbers without understanding cause or impact.
- Manual recovery depends on an administrator being available and correct under pressure.

### 1.3 The gap this project investigates
Can a recovery controller that:

- **diagnoses** using several evidence sources and a service dependency graph,
- **separates prediction from permission** (a warning never authorises an action),
- **chooses the least risky effective action** under explicit safety rules, and
- **verifies that the application really recovered**,

reduce *unnecessary restarts* and *collateral disruption* while keeping recovery effective, compared with systemd-only and threshold-based automation?

### 1.4 Research honesty rule
This is a **candidate** research gap, not a proven one. Self-healing, failure prediction, root-cause analysis and automated remediation all have prior work. We must **not** claim the idea is new or better than existing systems until a systematic literature and patent review is done. If close prior work exists, we narrow the contribution.

---

## 2. Core principles (non-negotiable)

1. **Prediction is not permission.** A predicted failure may increase monitoring or trigger deeper checks. Only the Policy Guard can authorise an action.
2. **Never restart blindly.** Diagnose first, using dependencies.
3. **Running is not healthy.** Recovery succeeds only when application-level health is verified.
4. **Safety gates are independent.** A low risk score can never compensate for a failed permission, precondition or rollback requirement.
5. **Whitelist only.** The system can only perform pre-approved actions. No arbitrary shell execution, ever.
6. **Rollback only what is reversible.** A restart cannot undo lost in-memory state. Never claim otherwise.
7. **Escalate when unsure.** Low confidence or no safe action means hand over to a human.
8. **Say "likely root cause".** Correlation is not proof of causation.
9. **Record everything.** Every incident, decision and outcome is stored for analysis and for the paper.
10. **Never fabricate results.** Only real, measured experiment data goes into reports.

---

## 3. System architecture

### 3.1 Big picture

```
        Monitored Linux VM(s)                         Central server
   ┌───────────────────────────────┐         ┌──────────────────────────────────┐
   │            AGENT              │         │           CONTROLLER             │
   │                               │         │                                  │
   │  SystemdStateCollector        │ ──────► │  Telemetry intake (REST)         │
   │  HttpHealthChecker            │ telemetry│  Failure Detector                │
   │  Metrics collector (later)    │         │  Dependency Analyzer             │
   │  Log reader (later)           │         │  Diagnosis engine                │
   │                               │         │  Prediction engine (rules first) │
   │  Action Executor              │ ◄────── │  Risk Evaluator                  │
   │  (whitelisted actions only)   │ approved│  Policy Guard (safety gates)     │
   │                               │ actions │  Verification manager            │
   └───────────────────────────────┘         │  Rollback / escalation           │
                                             │  Incident store (MySQL)          │
                  ▲                          └──────────────────────────────────┘
                  │                                          │
                  └────────── shared DTOs: COMMON ───────────┘
```

### 3.2 Modules and responsibilities

| Module | Runs where | Responsibility | Must NOT |
|---|---|---|---|
| `common` | library | Shared DTOs/models and enums used by both sides | Contain Spring, business logic or I/O |
| `agent` | each monitored VM | Collect telemetry; execute only whitelisted actions approved by the controller | Decide recovery, expose arbitrary command execution, depend on `controller` |
| `controller` | central server | Diagnose, predict, decide, verify, record | Depend on `agent`, run commands directly on VMs |

**Dependency direction:** `agent → common` and `controller → common`. The agent and controller **never** depend on each other. They communicate only through DTOs defined in `common`.

### 3.3 Planned controller package layout
```
com.racpr.controller
 ├── api            REST endpoints
 ├── telemetry      intake, normalisation, storage
 ├── dependency     service dependency graph
 ├── diagnosis      likely-root-cause analysis and confidence
 ├── prediction     failure-risk estimation (rules first, ML optional later)
 ├── risk           candidate action scoring
 ├── policy         Policy Guard: permissions, preconditions, reversibility, impact
 ├── recovery       action planning and dispatch to agents
 ├── verification   application-level health verification
 └── incident       incident records and outcomes
```
These are target names. Do not create packages or modules outside this list without agreement.

---

## 4. End-to-end flow

The flow below is the contract for how every incident is handled. **Do not reorder or skip steps.**

```
 1 Collect ─► 2 Detect ─► 3 Estimate risk ─► 4 Dependency view ─► 5 Diagnose
                                                                     │
 11 Learn ◄─ 10 Record ◄─ 9 Rollback/Escalate ◄─ 8 Verify ◄─ 7 Execute ◄─ 6 Choose + gate
```

| # | Step | What happens | Where |
|---|---|---|---|
| 1 | **Collect** | Agent reads systemd state (active/sub-state, restart count), runs application health checks (HTTP status, latency), later metrics and journal logs | agent |
| 2 | **Detect** | Controller flags abnormal states and repeated patterns (for example repeated restarts) | controller |
| 3 | **Estimate risk** | Trend rules estimate short-term failure likelihood. If elevated: raise monitoring frequency, run extra checks. **No recovery action from prediction alone.** | controller |
| 4 | **Dependency view** | Build the relevant slice of the dependency graph (upstream and downstream of the affected service) | controller |
| 5 | **Diagnose** | Combine evidence to name the **likely root cause** and a **confidence** value | controller |
| 6 | **Choose and gate** | Generate candidate actions, score each, then apply the Policy Guard gates. If nothing is safe: escalate | controller |
| 7 | **Execute** | Controller sends the approved, whitelisted action; the agent executes it with a timeout | controller → agent |
| 8 | **Verify** | Check service state, application endpoint, dependency availability, error rate/latency, and stability over an observation window | controller + agent |
| 9 | **Rollback or escalate** | If verification fails: roll back if the action was reversible, otherwise stop automatic actions and escalate | controller |
| 10 | **Record** | Store symptoms, diagnosis, candidate actions, gate decisions, action, verification result, final state | controller |
| 11 | **Learn** | Use verified history to tune thresholds and (later) train optional ML. Policy changes need human approval | controller |

### 4.1 Candidate recovery actions (in rough order of preference)
1. Wait and observe again
2. Run a deeper health check
3. Recover an unhealthy **dependency** (for example the database)
4. Restart the **affected** service
5. Apply an approved, reversible configuration correction
6. Escalate to an administrator

### 4.2 Risk scoring (transparent and tunable)
```
R(a) = w1·B(a) + w2·D(a) + w3·U(a) + w4·I(a)
```
- `B` blast-radius risk (how many dependents are affected)
- `D` disruption risk (expected downtime)
- `U` diagnosis uncertainty
- `I` irreversibility risk
- `w1..w4` weights chosen and evaluated through experiments (not guessed)

The score only **ranks** actions that have already **passed** every safety gate. Gates are independent checks: permission, preconditions, reversibility requirement, impact limit, rate limit.

---

## 5. Worked examples

### 5.1 Database dependency failure (the Phase 1 milestone)
Setup: Apache serves a website that needs MySQL. MySQL is stopped.

| Approach | What it does | Outcome |
|---|---|---|
| systemd `Restart=` | Apache process is still running, so it does nothing | Website stays broken |
| Threshold automation | Sees HTTP errors, restarts Apache repeatedly | Still broken, extra downtime, restart loop |
| **RACPR** | Detects site errors, sees Apache is up, finds MySQL is down via the dependency graph, names MySQL as the likely root cause, **refuses the Apache restart**, recovers MySQL through a whitelisted action, verifies website and database | Website restored, no needless restart |

**Phase 1 success criteria**
1. Detect the database dependency failure.
2. Identify MySQL as the likely root cause of the website issue.
3. Refuse an unnecessary Apache restart.
4. Verify website recovery after MySQL is restored.

### 5.2 Gradual memory pressure (later phase)
1. Memory rises over several windows.
2. Controller checks whether it is one service or the whole host.
3. Prediction raises failure likelihood, which **only** increases monitoring and checks.
4. Policy Guard checks service importance, dependencies, capacity and recovery policy.
5. Allowed outcomes: alert, observe, or restart an **approved** service in a safe window. Never kill arbitrary processes.
6. Verify the memory trend and application health, and record whether the fix solved the problem or only hid the symptom.

---

## 6. Data contracts (shared in `common`)

Agent and controller talk only through these. **Changing a field needs both teammates' approval.**

| DTO | Purpose | Key fields |
|---|---|---|
| `ServiceStatus` | One service's systemd state | service name, active state, sub-state, restart count, timestamp |
| `HealthCheckResult` | One application health probe | target name, URL, HTTP status, latency (ms), healthy flag, error message |
| `TelemetrySnapshot` | One agent report | host id, timestamp, list of `ServiceStatus`, list of `HealthCheckResult` |
| *(later)* `ActionCommand` | Approved action sent to an agent | action id, whitelisted action type, target, timeout |
| *(later)* `ActionResult` | Agent's report of an executed action | action id, success, output summary, duration |

Direction of travel: the agent **pulls** pending approved actions from the controller rather than exposing an inbound command endpoint.

---

## 7. Security rules
- Agents use authenticated HTTPS (mutual TLS or signed tokens).
- Least-privilege service accounts. The controller never gets unrestricted root.
- **No REST endpoint may run arbitrary shell commands.**
- Build OS commands as argument lists, never concatenated shell strings.
- Service names and actions must come from a configured whitelist.
- Every action has a timeout, rate limit and audit log entry.
- High-risk actions need administrator approval.
- A manual stop/disable switch must exist.
- Secrets live in `.env` (git-ignored). Only `.env.example` is committed.

---

## 8. Technology choices and why

| Area | Choice | Reason |
|---|---|---|
| Language/framework | Java 21 + Spring Boot, Maven multi-module | Team strength; good for REST, scheduling and persistence |
| Core logic | Rule-based first | Explainable, testable, safe; required for research credibility |
| Database | MySQL | Incident and telemetry records; simple at this scale |
| System state | `systemctl`, `/proc`, OSHI | Reliable per-service and host data on Linux |
| Transport | REST over HTTPS | Simple and testable |
| Dependency graph | Config file + plain Java structures; JGraphT only if justified | Keep it simple and explainable |
| Optional ML | Offline experiments first, then Random Forest / Isolation Forest if data justifies | ML must never be required for the system to work |
| Test environment | Ubuntu VMs (WSL2/Multipass first, cloud later) | Real systemd is needed; `systemctl` does not exist on Windows |
| CI | GitHub Actions running `mvn clean verify` | Guardrail against broken merges |

**Scope boundary:** first prototype targets Linux VMs. Kubernetes support is future work.

---

## 9. Roadmap

| Phase | Goal | Done when |
|---|---|---|
| 0 | Repo skeleton, CI, AGENTS.md | **Done** |
| 1 | Telemetry: agent collects systemd state and HTTP health; controller receives and stores it | Snapshots flow agent → controller → MySQL |
| 2 | Rule-based diagnosis and dependency graph | DB-down case diagnosed with MySQL as likely root cause |
| 3 | Policy Guard, risk ranking, whitelisted recovery, audit log | Apache restart refused, MySQL recovered through the whitelist |
| 4 | Verification, observation window, rollback and escalation | Recovery proven by application-level checks |
| 5 | Prediction (rules first, optional ML later) | Early warnings measured on real telemetry |
| 6 | Multi-VM and cloud deployment | Agents on several VMs; communication-failure handling |
| 7 | Full evaluation and paper | Baselines, ablations, statistics, IEEE draft |

Complete the **Phase 1–4 milestone** (database dependency experiment) before expanding. If the core idea does not work there, adding features will not rescue it.

---

## 10. Evaluation plan (summary)

**Fault scenarios:** F1 service crash, F2 application hang, F3 database dependency down, F4 gradual memory pressure, F5 CPU starvation, F6 repeated crashes (start with these); F7 bad configuration and F8 agent–controller network loss (later).

**Approaches compared:** B1 manual recovery, B2 systemd auto-restart/watchdog, B3 threshold-based automation, B4 RACPR.

**Ablations:** remove dependency diagnosis, risk gates, prediction, verification/rollback, or ML one at a time. If removing a component changes nothing measurable, do not claim it as a contribution.

**Metrics:** MTTD, MTTR, recovery success rate, diagnosis accuracy, prediction precision/recall/F1/false-positive rate, warning lead time, unnecessary restart rate, collateral disruption, rollback success rate, resource overhead.

**Trial target:** 8 scenarios × 4 approaches × 10 trials = 320, after a pilot to estimate variability. Use consistent starting conditions, randomised order where practical, and report mean, median, standard deviation and confidence intervals. **Store real measurements only.**

**Hypotheses (to test, not assume):**
- H1 dependency-aware diagnosis beats state-only detection at finding root cause.
- H2 risk-gated recovery cuts unnecessary restarts and collateral disruption.
- H3 predictive monitoring gives useful warning time for some resource failures.
- H4 verification plus rollback reduces failed or repeated recovery attempts.
- H5 optional ML beats the rule-based warning on held-out data.

---

## 11. Team workflow and ownership

**Proposed ownership (confirm together):**

| Area | Owner |
|---|---|
| `agent/` | Madhan |
| `controller/` | Hafil |
| `common/`, `AGENTS.md`, `docs/`, root `pom.xml`, CI | Shared, both must approve |

**Workflow**
- One task, one branch (`feature/...`, `fix/...`, `chore/...`), one small PR.
- `main` is protected: PR plus one approval plus passing CI.
- Run `mvn clean verify` before every push. Pull `main` before starting a task.
- Review each other's diffs against this document, not just "does it run".
- Never commit `target/`, `.env` or IDE folders.

**Prompt template for AI agents (both of us use it)**
```
Task: <one small task>
Read first: AGENTS.md, docs/PROJECT_OVERVIEW.md
Scope: only the <agent|controller> module (+ common only if the task says so)
Do not: add dependencies, rename existing classes, change DTOs, touch other modules
Done when: tests are added and `mvn clean verify` passes
```

---

## 12. Frozen decisions (change only by PR plus agreement)

1. Java 21, Spring Boot, Maven multi-module (`common`, `controller`, `agent`).
2. `agent` and `controller` never depend on each other; both depend on `common`.
3. Prediction never authorises action; the Policy Guard does.
4. Whitelisted actions only; no arbitrary command execution anywhere.
5. Recovery success means verified application health.
6. Rule-based core first; ML is optional and must not be required.
7. Agents pull approved actions from the controller.
8. Experiments run in test environments, never production, and results are never fabricated.

---

## 13. Open items

- [ ] Systematic literature and patent review before any novelty claim (IEEE Xplore, ACM DL, SpringerLink, ScienceDirect, Google Scholar, USENIX, Google Patents).
- [ ] Verify every reference (authors, title, venue, year, DOI) before citing.
- [ ] Choose the Linux test environment (WSL2 with systemd or Multipass/VirtualBox).
- [ ] Agree and merge the shared telemetry DTOs.
- [ ] Add CODEOWNERS, a PR template and ArchUnit rules to enforce module boundaries.
- [ ] Make the CI `build` check required on `main`.
- [ ] Give the agent and controller different default ports (for example 8081 and 8080).

---

## 14. Glossary

- **Likely root cause:** the most probable origin of a failure given the evidence. Not proof of causation.
- **Blast radius:** the set of services affected if an action goes wrong.
- **Policy Guard:** the component that enforces permissions, preconditions, reversibility and impact limits.
- **Whitelist:** the fixed list of services and actions the system is allowed to touch.
- **Verification window:** the period after an action during which health must stay good before recovery counts as successful.
- **MTTD / MTTR:** mean time to detect / to verified recovery.
- **Fault injection:** deliberately causing a failure in a test environment to measure system behaviour.
- **Ablation:** disabling one component to measure its contribution.
