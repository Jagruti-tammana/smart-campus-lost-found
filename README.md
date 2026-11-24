# Campus Loop
## Smart Campus Lost and Found Management System

Advanced Java Programming (CSE 213), SRM University–AP, academic year 2026–27.

This project implements the supplied lost-and-found proposal as a Java backend with two clients: a Swing desktop application for the course submission and a responsive browser interface. Both clients use the same HTTP API and database. Campus users can register, report lost or found items, search reviewed reports, and submit private claim evidence. Report owners and administrators can review claims; administrators moderate reports and manage account access.

Live demo (free-plan service may sleep when inactive): https://smart-campus-lost-found-3o05.onrender.com/

Source repository: https://github.com/Jagruti-tammana/smart-campus-lost-found

The baseline deployment is commit `da5c56cc9619acf0bde1c9152ea7074607632617`. The claimed/returned lifecycle enhancement is being validated on an isolated branch and has not been deployed.

## Architecture

```text
Web browser ── same-origin HTTPS + HttpOnly session cookie ─┐
                                                         ├─ Java 21 HTTP service ─ JDBC ─ MySQL
Swing client ─ HTTPS + in-memory Bearer session token ─────┘
```

The Java service serves the web assets too. There is no second web build pipeline, browser-only database, paid AI API, or database password in either client. Development/testing can explicitly use H2 in MySQL mode; H2 does not establish compatibility with a real MySQL server.

## Features

- Registration and login with salted PBKDF2 password hashes, expiring database-backed sessions, and an authentication rate limit.
- Lost/found report submission with category, location, date, description, and validation.
- Review-before-publication moderation with pending review, open, claimed (ownership approved; handover pending), returned/recovered, rejected, and explicitly legacy resolved states.
- Search and category/type filters, paginated browsing, personal reports, and report details.
- Deterministic possible-match suggestions across opposite lost/found reports. Suggestions are not proof of ownership and are not described as AI.
- Private ownership evidence and claim requests. Only the claimant, reporter, and administrators may view a claim.
- Owner/admin claim decisions. Approval marks the claim accepted and report CLAIMED; actual handover must then be confirmed separately as RETURNED. Competing pending claims are rejected transactionally.
- Administrator report review, account disabling, and an audit trail.
- Keyboard-accessible web forms, loading/error/empty states, and a responsive layout.
- Swing client using the same server API instead of exposing database credentials to desktop users.

## Requirements

- JDK 21 and Maven 3.9+ to build; Java 21 to run the packaged application.
- MySQL 8 for the course/production database, or an explicitly selected compatible managed service for a free cloud demo.
- Docker is optional for deployment. It is not necessary for the local demo.

No purchases are required for the software. Hosting availability, quotas, and terms are controlled by the selected providers, not this code.

## Build and local demo (Windows PowerShell)

```powershell
# In the project directory. Uses portable tools under .tools if present,
# otherwise Java and Maven must already be on PATH.
.\build.cmd

# Explicit local, persistent H2 demo, with an initial admin you choose:
.\run.cmd demo --admin
```

The `.cmd` launchers work from Command Prompt or PowerShell without changing PowerShell execution policy. The demo launcher prompts for the administrator email and password. Use a unique password of 10–128 characters. Do not enter an important reused password. Open `http://localhost:8080` after the server starts.

In another PowerShell window:

```powershell
.\desktop.cmd http://localhost:8080
```

Stop the local server with Ctrl+C. The demo database persists locally; do not delete its files without a backup. The `.tools` folder, Maven cache, database files, and secrets are excluded from version control and the source bundle.

## Standard Maven/Java commands

```sh
mvn -B verify
java --add-modules jdk.httpserver -jar target/campus-lost-found.jar
java -cp target/campus-lost-found.jar campus.DesktopApp http://localhost:8080
```

The server command above requires the environment configuration below. Production must not silently fall back to an ephemeral demo database.

## Configuration

| Variable | Purpose |
|---|---|
| `PORT` | HTTP port; default 8080. A host may supply its own value. |
| `APP_URL` | Exact public base origin, such as the actual HTTPS deployment address; used for origin checks and secure cookies. |
| `APP_MODE` | Use `demo` only for explicit local H2 mode; otherwise configure MySQL. |
| `JDBC_URL` | JDBC MySQL connection URL. Use verified TLS for a remote database. |
| `JDBC_USER` | Database application username, held only on the server. |
| `JDBC_PASSWORD` | Database password, held only on the server. |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | Trusted server-side initial administrator bootstrap. Never commit real values. |

`.env.example` illustrates variable names but is not automatically executed. Set real values in your terminal or hosting provider’s secret settings. Do not paste secrets into GitHub, screenshots, presentation slides, or chat messages.

For a new MySQL installation, create a dedicated database and a scoped application user. The application creates its tables at startup. The SQL schema is also included in `sql/schema.sql`. Use a JDBC URL appropriate to your environment; do not disable certificate verification for a remote database.

## Demonstration path

1. Sign in as the bootstrap administrator and confirm the moderation queue opens.
2. Create two separate ordinary campus accounts.
3. Account A reports a found item with general details. Keep one distinctive detail private.
4. The administrator checks the report and publishes it.
5. Account B finds it by name, category, or location, then submits private verification evidence.
6. Account A reviews the claim and verifies ownership. Approval changes the claim to APPROVED and report to CLAIMED (awaiting handover).
7. After the item is actually handed over, the owner/admin or approved claimant confirms RETURNED. New claims are closed after approval.
8. Refresh the web app or open Swing using the same backend URL to see the shared state.

Use synthetic demonstration data, not real student ID numbers or private belongings. A successful UI click is not evidence that an action saved: confirm the resulting report/claim state.

## Testing and known boundaries

`mvn verify` runs the automated tests. See `docs/TEST-REPORT.md` for the actual test execution results, environment, browser checks, and deployment status once verification is complete. Do not assume that an unrun test or an untested MySQL/TiDB connection passed.

The application does not verify university membership or email ownership, deliver email notifications, perform AI image recognition, or guarantee a claimant’s identity. Private evidence supports a human ownership decision; it cannot replace it. Before real campus-wide rollout, add institution-approved identity verification, privacy/retention procedures, backup/restore drills, operational monitoring, and an authorized campus administrator. This is not represented as an official SRM University service.

See `docs/SECURITY.md`, `docs/API-CONTRACT.md`, and `docs/DESKTOP.md` for implementation details. The proposal specifies MySQL; any MySQL-compatible cloud-demo substitution must be identified explicitly. Free-tier demo hosting is not an always-on production service or a permanent-free guarantee.
