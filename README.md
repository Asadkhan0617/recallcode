# RecallCode

RecallCode is a private workspace for practising data structures and algorithms (DSA). It helps a learner save problems and attempts, then revisit them using a spaced repetition schedule.

This repository contains the web app, a Java API, database migrations, and a local Docker setup. The local version can run on your computer. It is **not yet a public production service**: public hosting still needs a domain, HTTPS, managed database, real email service, production secrets, backups, and operational monitoring.

## What it can do

- Create an account, verify the email, sign in, reset a password, and sign out.
- Keep a private library of DSA problems and personal notes.
- Save attempts, outcomes, time spent, confidence, hints, approach notes, and optional code.
- Schedule later reviews with FSRS (a spaced repetition scheduling algorithm).
- Show a daily review queue and basic practice analytics.
- Set timezone, daily review limit, retention target, reminder preferences, and AI consent.
- Export account data or delete the account.
- Offer optional AI mistake analysis through a backend API. AI is off by default; the current web interface does not provide the full analysis flow.
- Send reminder emails through a protected API endpoint. A scheduled caller still needs to be configured by the operator.

The starter catalogue contains problem titles and topic/difficulty labels. It does not contain copied problem statements or solutions.

## Run it on your computer

### Requirements

- Docker Desktop, running.
- A terminal opened in this project folder.

For local use, Docker provides the web app, API, PostgreSQL database, and Mailpit (a local inbox that catches verification emails).

```sh
cp .env.example .env
docker compose up --build
```

Open these addresses:

| Service | Address | Purpose |
|---|---|---|
| RecallCode | http://localhost:5173 | Web app |
| Mailpit | http://localhost:8025 | Local verification and password-reset emails |
| API health | http://localhost:8080/actuator/health | Checks whether the API is running |

Create an account in RecallCode, open its verification email in Mailpit, and follow the link. You can also open the app at `http://127.0.0.1:5173`; local CORS settings allow both loopback addresses.

Stop the services with `Ctrl+C` if they are running in the foreground, or run:

```sh
docker compose down
```

The database is kept in a named Docker volume. `docker compose down` preserves it. **`docker compose down -v` deletes the local database and its data.**

### If Docker says it cannot connect

Open Docker Desktop and wait until it says the engine is running. Then retry `docker compose up --build` from the project folder. Do not add a trailing `\` to a command unless you are intentionally continuing that command on the next line.

## Technology used

- **Web:** React, TypeScript, Vite, TanStack Query, and Nginx.
- **API:** Java 21, Spring Boot, Spring Security, and JDBC.
- **Database:** PostgreSQL 16, with Flyway managing schema changes.
- **Scheduling:** FSRS.
- **Local services:** Docker Compose and Mailpit.
- **Optional AI:** Spring AI with Google GenAI, disabled until configured and consented to.

## How a request travels through the app

```text
Browser (React)
   | same-origin HTTP request, such as /api/v1/problems
   v
Nginx web container
   | forwards /api requests on the private Docker network
   v
Spring Boot API  <----> PostgreSQL
   |
   +----> SMTP email provider (Mailpit locally; real provider in production)
```

The web server serves the built frontend and proxies `/api/` requests to the API. The API checks authentication and permissions, reads or updates PostgreSQL, and returns JSON. More detail is in [the architecture guide](docs/ARCHITECTURE.md).

## Repository map

```text
src/                       React application
src/lib/api.ts             Shared HTTP and authentication-token handling
backend/src/main/java/     Spring API, security, accounts, product, reminders, AI
backend/src/main/resources/db/migration/
                           Versioned database schema and starter catalogue
Dockerfile                 Builds the web image
backend/Dockerfile         Builds and runs the API image
docker-compose.yml         Local development stack
docker-compose.prod.yml    Public deployment stack; uses managed PostgreSQL
nginx.conf                 Serves the web app and forwards API calls
docs/                      Learning, architecture, and deployment guides
```

## Useful commands

```sh
docker compose up --build       # start local services and build images
docker compose ps               # show service status
docker compose logs -f backend  # follow API logs
docker compose logs -f web      # follow web-server logs
docker compose down             # stop local services; keep database volume
docker compose down -v          # stop services and DELETE the local database volume
```

For frontend-only development, install Node.js and pnpm, then run `pnpm install` and `pnpm dev`. This starts the UI but does not start the API or database, so sign-in and saved data need the Docker services.

## Publish this repository on GitHub

The GitHub steps and safety checks are in [GitHub and deployment guide](docs/DEPLOYMENT.md). The `.env` file is ignored by Git; check `git status` before pushing and never commit real passwords, API keys, database URLs, email links, or JWT secrets.

## Learn the project

- [Architecture and database explained](docs/ARCHITECTURE.md)
- [Local development and changing the app](docs/DEVELOPMENT.md)
- [Public deployment and GitHub](docs/DEPLOYMENT.md)
- [Interview preparation and learning plan](docs/INTERVIEW_GUIDE.md)

## Current limits to understand

- Local Mailpit catches emails; it does not send email to real inboxes.
- The catalogue contains metadata, not third-party problem statements or solutions.
- AI analysis is an optional backend capability. It is disabled by default and is not fully connected to the ordinary web workflow.
- Reminder settings are present, but an operator must arrange a scheduled caller for the reminder API.
- The local Docker Compose file uses development defaults. Use the separate production file and the deployment checklist before putting the site on the public internet.
- A successful container build and a manual account/dashboard check do not replace automated tests, a security review, backup/restore rehearsal, or production monitoring.
