# RACPR – Self-Healing Linux Service Orchestrator

## Goal
Risk-aware, dependency-aware recovery for Linux services (servers and cloud VMs).
Research prototype for an IEEE paper plus a working Java implementation.

## Core rules
- Prediction is NOT permission to recover. Prediction may only raise monitoring; the Policy Guard decides actions.
- Never restart blindly. Diagnose using service dependencies first.
- Recovery success = verified application health, not just a successful systemctl command.
- Only whitelisted recovery actions. NEVER expose arbitrary shell execution via any API.
- Roll back only genuinely reversible actions; otherwise escalate.
- Never fabricate experiment results. Never claim novelty without a literature check.

## Stack
Java 21, Spring Boot, Maven multi-module (common, controller, agent), MySQL, JUnit 5.
Rule-based core first. ML is optional and comes later.

## Build and test
- Build and test: `mvn clean verify`
- Database: `docker compose up -d`

## Conventions
-Before any task, read docs/PRODUCT_SCOPE.md. Anything not listed there as in scope is out of scope.
- Plan first, then implement one small piece at a time.
- Add JUnit tests for every diagnosis and policy rule.
- Keep changes small; one concern per PR.
- Comment non-obvious logic and explain new concepts simply.

## Phase 1 milestone
Database down -> detect Apache->MySQL dependency -> refuse unnecessary Apache restart
-> recover MySQL via a whitelisted action -> verify the website works.