# RACPR Fault-Injection Experiment Harness

Independent evaluation harness for measuring failure detection, recovery time, downtime, and unnecessary restarts on the Arch Linux test machine across baseline approaches (`B2_systemd`, `B3_threshold`) and `B4_racpr`.

## Safety Rules

1. **Test VMs only.** Scripts refuse to run unless `RACPR_EXPERIMENT_OK=yes` is exported in the environment.
2. **Non-interactive sudo required.** Live trials require `sudo -n true` to succeed for `systemctl` and drop-in management.
3. **Unit and path whitelist.** Every script validates unit names against `UNITS_DB` and `UNIT_WEB` in `experiments/config.env`, and `disk_fill.sh` refuses to run unless `DEMO_LOG_DIR` is strictly inside mounted `DEMO_MOUNT`.
4. **Always restore baseline.** `run_trial.sh` registers a `trap` on `EXIT INT TERM` that stops background helpers (`probe.sh`, `threshold_restart.sh`), removes any temporary `B2_systemd` drop-in, reloads systemd, and calls the scenario injector's `restore` action.
5. **Dry-print support.** Pass `--dry-print` to `run_trial.sh`, `run_batch.sh`, `demo-app/setup.sh`, or any script under `experiments/injectors/` to print planned commands without executing anything or requiring `sudo`.
6. **Real measurements only.** Raw probe samples are preserved in `experiments/results/raw/` for auditability, and any metric that cannot be directly measured from the probe log, `journalctl`, or controller API is written as `NA`.

## Setup

Install the demo application (`experiments/demo-app/setup.sh`) and configure `experiments/config.env`:

```bash
./experiments/demo-app/setup.sh --dry-print
sudo ./experiments/demo-app/setup.sh

cp experiments/config.env.example experiments/config.env
# Edit experiments/config.env (set HOST_ID, ADMIN_TOKEN if controller auth is enabled, and PROFILE_NOTE).
```

If `ADMIN_TOKEN` is non-empty in `experiments/config.env`, controller API calls send `-H "X-Admin-Token: $ADMIN_TOKEN"`; otherwise the header is omitted.

## Running Experiments

Preview commands without touching the system:

```bash
./experiments/run_trial.sh F3_db_down B4_racpr 1 --dry-print
```

Run the self-tests (metric computation and demo web server):

```bash
./experiments/tests/test_metrics.sh
./experiments/tests/test_demo_app.sh
```

Run a single live trial (for `B4_racpr`, start the controller and agent first):

```bash
export RACPR_EXPERIMENT_OK=yes
./experiments/run_trial.sh F3_db_down B4_racpr 1
```

Run a batch of `N` trials (with a 10 s cool-down between trials):

```bash
export RACPR_EXPERIMENT_OK=yes
./experiments/run_batch.sh F3_db_down B4_racpr 5
```

### Supported Scenarios & Injectors

| Scenario | Injector (`experiments/injectors/`) | Inject action | Restore action |
|---|---|---|---|
| `F1_web_crash` | `crash.sh` | `sudo systemctl kill -s SIGKILL "$UNIT_WEB"` | Start `$UNITS_DB` & `$UNIT_WEB`, wait stable 200 |
| `F2_hang` | `hang.sh` | `sudo systemctl kill -s SIGUSR1 "$UNIT_WEB"` | Start `$UNITS_DB`, restart `$UNIT_WEB`, wait stable 200 |
| `F3_db_down` | `db_down.sh` | `sudo systemctl stop "$UNITS_DB"` | Start `$UNITS_DB` & `$UNIT_WEB`, wait stable 200 |
| `F9_disk` | `disk_fill.sh` | Fill `$DEMO_LOG_DIR/fill-<n>.log` (`fallocate`) to `>= 95%` on mounted `$DEMO_MOUNT`, mtime `-3h` | Remove `$DEMO_LOG_DIR/fill-*.log`, start units, wait stable 200 |

### Supported Approaches

- `B2_systemd`: temporary `Restart=on-failure` / `RestartSec=2` drop-in on `$UNIT_WEB` (removed after trial)
- `B3_threshold`: runs `experiments/baselines/threshold_restart.sh` (restarts `$UNIT_WEB` after 2 consecutive non-200 responses)
- `B4_racpr`: verifies controller reachability via `GET /api/v1/incidents` before fault injection and lets RACPR recover the system

## Definition of `unnecessary_restarts` per Scenario

Measured between `t_inject` and final baseline restore using systemd `journalctl` (`Started` entries for `$UNIT_WEB`) and, for `B3_threshold`, the threshold script's restart log (unmeasurable stays `NA`):

- **`F1_web_crash` and `F2_hang`**: restarts/starts of `$UNIT_WEB` **after the first one that restored it** (`max(0, web_restarts - 1)`). Zero means at most one recovery start/restart occurred; any additional restart of `$UNIT_WEB` is unnecessary.
- **`F3_db_down` and `F9_disk`**: **every** restart of `$UNIT_WEB` (`web_restarts`). Because the root cause is the database unit (`F3_db_down`) or full disk (`F9_disk`), restarting `$UNIT_WEB` does not fix the fault and every web restart is unnecessary.

## Output Artifacts & Reading the CSV

- Raw ground-truth probe traces (`epoch_ms,http_code`): `experiments/results/raw/<scenario>_<approach>_<trial>.csv`
- Batch metadata (date, commit hash, `PROFILE_NOTE`, `config.env` without secrets, unit enablement/paths): `experiments/results/meta/<scenario>_<approach>.txt`
- Trial summary CSV: `experiments/results/<scenario>_<approach>.csv` with columns:

| Column | Meaning |
|---|---|
| `trial` | 1-based trial number |
| `scenario` | Fault scenario (`F1_web_crash`, `F2_hang`, `F3_db_down`, or `F9_disk`) |
| `approach` | Recovery approach (`B2_systemd`, `B3_threshold`, or `B4_racpr`) |
| `t_inject_ms` | Epoch milliseconds when the fault was injected |
| `recovered` | `true` if there is a `T >= t_inject_ms` with `200` for every probe sample in `[T, T + STABLE_SECONDS]`, else `false` |
| `ttr_ms` | Milliseconds from `t_inject_ms` to `T` (`NA` if `recovered=false`) |
| `downtime_ms` | Total milliseconds between `t_inject_ms` and `T` (or trial end) where samples were non-`200` (`NA` if unmeasurable) |
| `detect_ms` | (`B4_racpr` only) Milliseconds from `t_inject_ms` to controller incident `openedAt` (`NA` otherwise) |
| `resolved_ms` | (`B4_racpr` only) Milliseconds from `t_inject_ms` to controller incident `closedAt` (`NA` if not closed or non-B4) |
| `unnecessary_restarts` | Scenario-specific count of unneeded `$UNIT_WEB` restarts (see definition above; `NA` if unmeasurable) |
| `final_incident_status` | (`B4_racpr` only) `RESOLVED` or `ESCALATED` after polling up to 60 s, `VERIFYING_AT_TIMEOUT` if it never reaches either, or `NA` |
| `notes` | Diagnostic notes (e.g. `no stable window; last non-200 at t+Xms`, `no_controller_incident`, or empty when nominal) |
| `failure_class` | (`B4_racpr` only) Failure class parsed from the incident's `DIAGNOSIS_RECORDED` event (`NA` if unavailable or non-B4) |
| `approvals_needed` | (`B4_racpr` only) `1` if the incident required administrator approval, `0` if not (`NA` if unavailable or non-B4) |
