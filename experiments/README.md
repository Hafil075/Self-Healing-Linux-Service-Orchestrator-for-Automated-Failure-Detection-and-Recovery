# RACPR Fault-Injection Experiment Harness

Independent evaluation harness for measuring failure detection, recovery time, downtime, and unnecessary restarts on the Arch Linux test machine across baseline approaches (`B2_systemd`, `B3_threshold`) and `B4_racpr`.

## Safety Rules

1. **Test VMs only.** Scripts refuse to run unless `RACPR_EXPERIMENT_OK=yes` is exported in the environment.
2. **Non-interactive sudo required.** Live trials require `sudo -n true` to succeed for `systemctl` and drop-in management.
3. **Unit whitelist.** Every script validates unit names against `UNITS_DB` and `UNIT_WEB` in `experiments/config.env` and rejects any other unit.
4. **Always restore baseline.** `run_trial.sh` registers a `trap` on `EXIT INT TERM` that stops background helpers (`probe.sh`, `threshold_restart.sh`), removes any temporary `B2_systemd` drop-in, reloads systemd, and restores both DB and web units.
5. **Dry-print support.** Pass `--dry-print` to `run_trial.sh` to print the exact planned commands without executing anything or requiring `sudo`.
6. **Real measurements only.** Raw probe samples are preserved in `experiments/results/raw/` for auditability, and any metric that cannot be directly measured from the probe log, `journalctl`, or controller API is written as `NA`.

## Setup

```bash
cp experiments/config.env.example experiments/config.env
# Edit experiments/config.env if your HOST_ID, units, or URLs differ.
```

## Running Experiments

Preview commands without touching the system:

```bash
./experiments/run_trial.sh F3_db_down B4_racpr 1 --dry-print
```

Run the synthetic metric self-test:

```bash
./experiments/tests/test_metrics.sh
```

Run a single live trial (for `B4_racpr`, start the controller and agent first):

```bash
export RACPR_EXPERIMENT_OK=yes
./experiments/run_trial.sh F3_db_down B4_racpr 1
```

Run a batch of `N` trials (with a 10 s cool-down between trials):

```bash
export RACPR_EXPERIMENT_OK=yes
./experiments/run_batch.sh F3_db_down B4_racpr 10
```

Supported scenarios:
- `F1_web_crash`: `sudo systemctl kill -s SIGKILL "$UNIT_WEB"`
- `F3_db_down`: `sudo systemctl stop "$UNITS_DB"`

Supported approaches:
- `B2_systemd`: temporary `Restart=on-failure` / `RestartSec=2` drop-in on `$UNIT_WEB` (removed after trial)
- `B3_threshold`: runs `experiments/baselines/threshold_restart.sh` (restarts `$UNIT_WEB` after 2 consecutive non-200 responses)
- `B4_racpr`: verifies controller reachability via `GET /api/v1/incidents` before fault injection and lets RACPR recover the system

## Output Artifacts & Reading the CSV

- Raw ground-truth probe traces (`epoch_ms,http_code`): `experiments/results/raw/<scenario>_<approach>_<trial>.csv`
- Batch metadata (date, commit hash, `config.env`, unit enablement/paths): `experiments/results/meta/<scenario>_<approach>.txt`
- Trial summary CSV: `experiments/results/<scenario>_<approach>.csv` with columns:

| Column | Meaning |
|---|---|
| `trial` | 1-based trial number |
| `scenario` | Fault scenario (`F1_web_crash` or `F3_db_down`) |
| `approach` | Recovery approach (`B2_systemd`, `B3_threshold`, or `B4_racpr`) |
| `t_inject_ms` | Epoch milliseconds when the fault was injected |
| `recovered` | `true` if there is a `T >= t_inject_ms` with `200` for every probe sample in `[T, T + STABLE_SECONDS]`, else `false` |
| `ttr_ms` | Milliseconds from `t_inject_ms` to `T` (`NA` if `recovered=false`) |
| `downtime_ms` | Total milliseconds between `t_inject_ms` and `T` (or trial end) where samples were non-`200` (`NA` if unmeasurable) |
| `detect_ms` | (`B4_racpr` only) Milliseconds from `t_inject_ms` to controller incident `openedAt` (`NA` otherwise) |
| `resolved_ms` | (`B4_racpr` only) Milliseconds from `t_inject_ms` to controller incident `closedAt` (`NA` if not closed or non-B4) |
| `unnecessary_restarts` | Count of restarts/stops on the unit that was **not** the injected fault, measured from `journalctl` (and threshold log for `B3_threshold`; `NA` if unmeasurable) |
| `final_incident_status` | (`B4_racpr` only) `RESOLVED` or `ESCALATED` after polling up to 60 s, `VERIFYING_AT_TIMEOUT` if it never reaches either, or `NA` |
| `notes` | Diagnostic notes (e.g. `no stable window; last non-200 at t+Xms`, `no_controller_incident`, or empty when nominal) |
