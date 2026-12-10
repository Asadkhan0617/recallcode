# Local development and making changes

This guide assumes you are using Visual Studio Code, but the same commands work in another editor.

## Open the project

1. Open VS Code.
2. Choose **File → Open Folder**.
3. Select the `bu` folder (the folder that contains `package.json` and `docker-compose.yml`).
4. Open **Terminal → New Terminal**. The terminal should start in the project folder.

No special VS Code extension is required to run the app. Extensions for Java, Spring Boot, Docker, and ESLint can make editing easier, but they are optional. Docker Desktop is required for the Docker setup.

## Start and stop

Start from the `bu` folder:

```sh
cp .env.example .env
docker compose up --build
```

Leave that terminal running while you use the app. Open `http://localhost:5173`. Stop the foreground services with `Ctrl+C`. To start them in the background, use `docker compose up --build -d`; later stop them with `docker compose down`.

Useful commands:

```sh
docker compose ps
docker compose logs -f backend
docker compose logs -f web
docker compose logs -f db
docker compose down
```

If a service does not become healthy, inspect its logs before rebuilding repeatedly. Do not delete the database volume unless you intentionally want to erase local data.

## How to make a change

Use this small software-development loop:

1. **Describe the behavior.** Example: “A user can change their daily review limit from Settings.”
2. **Find the correct layer.** The page is in `src/App.tsx`; the API route is in a backend controller; persistent data belongs in PostgreSQL.
3. **Make one small change at a time.** This makes it easier to see which change caused an error.
4. **Check the related logs and UI.** For a backend change, rebuild the API with `docker compose up --build -d backend`. For a frontend change, rebuild the web service with `docker compose up --build -d web`.
5. **Keep schema changes versioned.** Add a new Flyway file in `backend/src/main/resources/db/migration/`; do not change a migration that has already run on a shared database.
6. **Before sharing a change, run the relevant checks.** Frontend scripts are in `package.json`. The backend Maven project is in `backend/pom.xml`. Add automated tests as the product grows.
7. **Review `git diff` and `git status`** before committing.

### Where common changes go

| Change | Likely files |
|---|---|
| Web page or interaction | `src/App.tsx`, `src/AuthGate.tsx`, `src/styles.css` |
| API request behavior | `src/lib/api.ts` |
| Backend endpoint or business rules | `backend/src/main/java/com/recallcode/...` |
| Database table/index/constraint | New Flyway migration under `backend/src/main/resources/db/migration/` |
| Local services or variables | `docker-compose.yml`, `.env.example` |
| Public deployment | `docker-compose.prod.yml`, `docs/DEPLOYMENT.md` |

## Environment settings

`.env` contains local machine settings and is ignored by Git. `.env.example` is a safe template that can be committed. Never paste real passwords, API keys, JWT secrets, database URLs, or email verification links into source code, screenshots, issues, or public commits.

The app uses environment variables such as `DB_PASSWORD`, `JWT_SECRET`, `APP_ORIGIN`, SMTP settings, and optional AI settings. Their local and production purposes are explained in [DEPLOYMENT.md](DEPLOYMENT.md).

## Beginner terms

- **Frontend:** the part shown in the browser.
- **Backend/API:** the server that checks requests and applies rules.
- **Database:** the durable store for accounts and practice data.
- **Route/endpoint:** one API address, such as `/api/v1/problems`.
- **JSON:** a text format used to send structured data between browser and API.
- **Container:** an isolated running package for one part of the app.
- **Image:** the built template from which a container starts.
- **Environment variable:** a setting supplied when an app starts, often used for secrets.
- **Migration:** a numbered database change that can be applied consistently.
- **Health check:** a small check that reports whether a service is ready.
- **CORS:** a browser rule that controls which website origins may call an API.
- **JWT:** a signed token used to prove a request belongs to a signed-in user.

## Common local problems

### `zsh: command not found: docker`

Install and open Docker Desktop, wait for its engine to start, then open a new terminal. Confirm with `docker --version` and `docker compose version`.

### Docker says the engine is unavailable

Docker CLI may be installed while Docker Desktop is closed. Start Docker Desktop and wait until it reports that the engine is running.

### Port 5173 is already in use or the browser shows the wrong app

Another Vite process may still be running. In macOS Terminal, inspect the process with:

```sh
lsof -nP -iTCP:5173 -sTCP:LISTEN
```

Stop only the old development process that you recognize. Do not stop Docker's proxy process. Then reload the page.

### Signup email does not arrive

For local development, open Mailpit at `http://localhost:8025`; the email is usually there instead of your real inbox. For a public site, Mailpit is not an email provider; configure an SMTP service as described in [DEPLOYMENT.md](DEPLOYMENT.md).

### `Request failed` or a server error appears

Check the backend output:

```sh
docker compose logs --tail=100 backend
```

For public deployment, avoid posting logs publicly without reviewing them for private information first.

### A change does not appear

Rebuild the relevant image and reload the browser. For a code change in the API, run `docker compose up --build -d backend`. For a web change, run `docker compose up --build -d web`.
