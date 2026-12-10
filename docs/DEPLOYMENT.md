# Put RecallCode on GitHub and make it public

This guide separates **publishing the source code** from **running a public website**. GitHub stores the code; it does not automatically run this app or its database.

## Before you begin

The local version runs with Docker Compose, PostgreSQL, and Mailpit. A public service needs extra services and settings:

- A host that can run Docker containers, or a platform that can build these Dockerfiles and provide a private network between the web and API containers.
- A domain name and HTTPS/TLS.
- PostgreSQL 16 that is reachable from the backend. A managed database is recommended for backups and maintenance.
- An SMTP provider and a verified sender address. Mailpit is for local development only.
- Long, unique secrets stored in the hosting provider's secret manager or a private server-side env file.
- A backup and restore plan.

The included `docker-compose.prod.yml` is for a Docker host with a host-level HTTPS proxy such as Caddy and a managed PostgreSQL service. It keeps the API private to the Compose network and binds the web container only to the host's loopback interface.

## Part 1: Push the code to GitHub

1. Sign in to GitHub and choose **New repository**.
2. Give it a clear name, such as `recallcode`.
3. Choose Public or Private. A public repository lets anyone read the source. It does not make the running app public.
4. Since this folder already has files, leave “Add a README” unchecked to avoid a first-push merge conflict.
5. In VS Code, open the terminal in the project folder and run:

```sh
git init -b main
git add .
git status --short
```

Review the status. `.env`, `.env.prod`, local database volumes, and `outputs/` should not be committed. `.env.example` and `.env.production.example` are templates and are safe to commit because they contain placeholders.

If `git init -b main` is not supported by your Git version, use `git init`, then `git branch -M main`.

6. Create the first commit and connect your GitHub repository. Replace the URL with the URL GitHub shows for your repository:

```sh
git commit -m "Document and prepare RecallCode deployment"
git remote add origin https://github.com/YOUR-USERNAME/recallcode.git
git push -u origin main
```

If you already have a Git repository, do not run `git init` or overwrite its remote. Use `git status`, `git remote -v`, then commit and push normally.

### GitHub safety check

Before every push, run `git status --short` and inspect `git diff --cached`. Never commit `.env`, `.env.prod`, passwords, API keys, access/verification links, database backups, or real user data. If a secret is accidentally pushed, deleting it from the next commit is not enough; replace/rotate the secret immediately.

## Part 2: Prepare the public services

### 1. Choose the hosting layout

For the included production Compose file, choose a Linux VM or server where you can:

- Install Docker Engine and Docker Compose.
- Keep the app running with restart policies.
- Run an HTTPS reverse proxy on the same host.
- Allow inbound internet traffic only on ports 80 and 443.

Another hosting platform can work if it supports the same private routing: browser → web/Nginx → backend → database. Some platforms expect each container to be deployed separately or require a different port setup. In that case, adapt the networking rather than exposing PostgreSQL or the API publicly.

### 2. Connect a domain

Point your domain's DNS records to the server or hosting platform. Wait for DNS to resolve before asking the HTTPS proxy to obtain a certificate. Use an HTTPS origin such as `https://recallcode.example.com`; do not use a localhost URL in production settings.

### 3. Create PostgreSQL

Create a PostgreSQL 16 database with a strong password. Allow network access only from the backend host/platform if the provider supports that restriction. Use the provider's TLS/SSL connection requirement.

The app expects a JDBC-style URL, for example:

```text
jdbc:postgresql://DB_HOST:5432/DB_NAME?sslmode=require
```

Use the real host, database name, username, and password from your database provider. Protect database backups as carefully as the live database.

### 4. Configure real email

Create SMTP credentials with an email provider and verify the sender/domain. You need the SMTP hostname, port, username, password, and sender address. The production Spring profile enables SMTP authentication and STARTTLS. Do not point production at Mailpit.

### 5. Create the production env file

On the server, clone the GitHub repository, then:

```sh
cp .env.production.example .env.prod
chmod 600 .env.prod
```

Edit `.env.prod` on the server and replace every placeholder. Generate separate random secrets; for example, run `openssl rand -hex 48` twice and use one value for `JWT_SECRET` and another for `JOB_SECRET`. Never reuse the local defaults. Do not send these values in chat or commit `.env.prod`.

Set at least:

| Setting | What to enter |
|---|---|
| `DATABASE_URL` | Managed PostgreSQL JDBC URL, including the provider's SSL setting |
| `DB_USER`, `DB_PASSWORD` | Database account credentials |
| `APP_ORIGIN` | Public HTTPS website address, such as `https://recallcode.example.com` |
| `JWT_SECRET` | Long random signing secret; keep it private and stable across restarts |
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` | Your SMTP provider settings |
| `MAIL_FROM` | A verified sender address for the domain |
| `JOB_SECRET` | A different long random secret for the reminder job caller |
| `AI_ENABLED` | Keep `false` until provider use, consent text, and cost limits are understood |

### 6. Start the production containers

From the repository folder on the server:

```sh
docker compose --env-file .env.prod -f docker-compose.prod.yml up --build -d
docker compose --env-file .env.prod -f docker-compose.prod.yml ps
docker compose --env-file .env.prod -f docker-compose.prod.yml logs --tail=100 backend
```

Flyway applies database migrations when the API starts. The web container listens on host loopback port 5173 by default. The backend is only exposed inside the Compose network; it has no public host port.

### 7. Add HTTPS in front of the web container

Install and configure a host-level reverse proxy such as Caddy. Example Caddyfile:

```caddyfile
recallcode.example.com {
    reverse_proxy 127.0.0.1:5173
}
```

Replace the example domain with your actual domain. Caddy can obtain and renew TLS certificates when DNS is correct and ports 80/443 reach the server. Configure the server firewall so only the HTTPS proxy's ports 80 and 443 are reachable from the internet. Do not publish PostgreSQL or backend port 8080.

If your hosting platform already provides HTTPS and routes traffic to containers, use its TLS feature and configure the web container as the public entry point. Keep the API private and reachable only by the web container.

## Part 3: Check the live site

Before inviting users:

1. Open the public HTTPS URL and confirm the page loads.
2. Register a test account with an address you control.
3. Confirm the email arrives in the real inbox, follow the verification link, and sign in.
4. Add a problem and an attempt, then confirm the data is still there after signing out and back in.
5. Check password reset, export, and account deletion using a test account.
6. Confirm `https://your-domain/actuator/health` does not reveal internal details. The endpoint reports only basic health in this app; if you prefer not to expose it, block it at the reverse proxy.
7. Confirm the database is backed up and practise restoring a backup into a separate test database.
8. Review SMTP, hosting, and AI costs and service quotas.

This project has had a successful local container build and manual signup/verification/sign-in/dashboard checks. It has not yet had a full automated test suite, production penetration test, or live provider deployment. Do not treat a local build as proof that a public deployment is production-ready.

## Reminders and AI in public deployment

### Reminders

The app has an opt-in reminder preference and a protected endpoint at `POST /api/v1/internal/jobs/reminders`. No scheduler is included. To send reminders, configure a trusted scheduler to call the HTTPS endpoint at an appropriate interval and attach the `X-Job-Secret` header using a secret stored in that scheduler. Do not expose the secret in source code, browser JavaScript, logs, or a public URL. Test reminder timing/timezones and unsubscribe behavior with a test account first.

### AI analysis

AI analysis is disabled by default. To enable it, an operator must configure the provider key and model, set usage caps, review provider data handling, and make consent clear to users. The current UI includes a consent preference but not the complete analysis workflow; enabling the API alone does not complete the user experience.

## Updating the public app

1. Back up PostgreSQL and make sure the restore process is known.
2. Push reviewed changes to GitHub.
3. On the server, fetch the intended release (`git pull` for a simple single-server setup, or check out a tagged commit for a controlled release).
4. Rebuild and restart:

```sh
docker compose --env-file .env.prod -f docker-compose.prod.yml up --build -d
```

5. Check container health, backend logs, and the signup/login/practice flows.
6. If the release fails, roll back the source/image to the previous known version. Database schema changes may need a tested forward-fix or restore plan; do not assume an application rollback reverses a migration.

## Public launch checklist

- [ ] HTTPS works and renews automatically.
- [ ] `APP_ORIGIN` exactly matches the public HTTPS origin.
- [ ] Production profile and secure cookies are active.
- [ ] Database has restricted network access, backups, and tested restore.
- [ ] SMTP sends and verification/reset links point to the public domain.
- [ ] Strong unique secrets are outside Git and outside browser code.
- [ ] Only the web entry point is public; database and API are private.
- [ ] Logs and health checks are monitored without leaking credentials.
- [ ] Privacy notice, contact/support path, and account deletion behavior are reviewed.
- [ ] Reminder scheduler and AI are either deliberately configured or left disabled.
- [ ] Automated tests and a security review are added before broad public use.
