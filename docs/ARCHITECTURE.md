# RecallCode architecture, in simple words

## The big picture

RecallCode is built as a **modular monolith**. That means there is one backend application, split into clear areas of responsibility, instead of many small services that all need to be deployed and managed separately.

```mermaid
flowchart LR
  U[Person using a browser] --> W[React and TypeScript web app]
  W -->|HTTP and JSON| N[Nginx web server]
  N -->|/api requests on private network| A[Spring Boot API]
  A --> D[(PostgreSQL database)]
  A --> M[SMTP email service]
  A -. optional, consent required .-> AI[Google GenAI provider]
```

In local development, Docker Compose runs the services. Mailpit stands in for an email provider and catches messages so you can open the verification link without sending a real email.

## What the main pieces do

### Web app

The browser app is in `src/`.

- `src/main.tsx` starts the React app and sets up shared providers.
- `src/App.tsx` contains the workspace pages: Today, Problems, Analytics, and Settings.
- `src/AuthGate.tsx` handles sign-in, registration, email verification, and the signed-in workspace gate.
- `src/lib/api.ts` sends requests to `/api/v1`, attaches the short-lived access token, includes cookies, and turns API errors into readable messages.
- TanStack Query caches data and refreshes pages after changes.

The browser does not connect directly to PostgreSQL. It sends an HTTP request to the API instead.

### API

The API is in `backend/src/main/java/com/recallcode/`.

| Area | Main responsibility |
|---|---|
| `auth` | Register, verify email, sign in, refresh sessions, sign out, reset password |
| `security` | Password encoding, JWT validation, route access rules, CORS |
| `product` | Problem library, attempts, review schedule, analytics |
| `user` | Profile, preferences, export, account deletion |
| `notification` | Reminder preferences, unsubscribe, protected reminder delivery endpoint |
| `analysis` | Optional AI analysis queue, worker, feedback, quotas |
| `common` | Shared API error responses |

An API endpoint is also called a route. For example, `POST /api/v1/auth/register` receives registration details, checks them, creates a database record, and asks the email service to send a verification message.

### Database

A database is an organized, durable place to keep information. PostgreSQL stores RecallCode data in tables. A table is like a spreadsheet with defined columns and rules, but it can safely support many simultaneous users and relationships between records.

Examples:

- `users` stores account identity and password hashes.
- `user_preferences` stores timezone, daily limit, retention goal, and AI consent.
- `problems` stores catalogue items and user-created problems.
- `user_problems` connects a particular user's library to a problem.
- `attempts` stores a user's practice history.
- `revision_cards` stores the current spaced-repetition state for a problem.
- `revision_logs` stores completed review history.
- `email_tokens` stores hashed, expiring verification and reset tokens.

The tables are linked using **IDs**. For example, an attempt stores a user ID and a user-problem ID. A foreign key makes sure the linked record exists and allows account deletion to remove related private data.

`backend/src/main/resources/db/migration/V1__initial_schema.sql` is a Flyway migration. Flyway runs the migration when the API starts and records which migrations have already run. Later schema changes should be added as a new migration such as `V2__add_some_field.sql`; do not edit an already-used migration on a deployed database.

Locally, Docker stores PostgreSQL data in the `recallcode-db` named volume. That volume survives container restarts, but it is not a backup. Deleting it deletes the local database.

### Docker and Nginx

Docker builds each app part into a container image. Docker Compose starts the containers and gives them private network names such as `web`, `backend`, and `db`.

- The web image builds the React files, then Nginx serves them.
- Nginx sends `/api/` traffic to the backend container.
- The backend connects to PostgreSQL using the internal Docker network in local development.
- Health checks help Compose wait for PostgreSQL and the API to be ready.

## Important user flows

### Registration and sign-in

1. The browser sends the registration form to the API.
2. The API validates the fields and hashes the password with BCrypt. It never stores the original password.
3. The API stores the user and a hashed, expiring verification token.
4. The email service sends a link. Locally, Mailpit catches this email.
5. Following the link verifies the account.
6. Sign-in checks the password and verification status. The API returns a short-lived access token and an HTTP-only refresh cookie.
7. The browser keeps the access token in memory. When it expires, the browser asks the API to refresh the session using the cookie.

The API also uses rate limits for sensitive account actions. The refresh cookie is marked `Secure` in the production Spring profile, so production must use HTTPS.

### Practice and spaced repetition

1. A person adds a catalogue problem or creates a personal problem.
2. They record an attempt and select an initial rating.
3. The API creates an FSRS card and calculates when the next review should be due.
4. The Today page loads the due queue.
5. After a review rating, the API updates the card and appends a review-log row.
6. Analytics are calculated from saved attempts and review logs.

Idempotency keys help prevent duplicate attempt/review records when the browser retries a request. A card version helps detect stale review actions.

## Security ideas used here

- Passwords are hashed using BCrypt, not stored as plain text.
- Access tokens expire; refresh tokens rotate and are stored in an HTTP-only cookie.
- API routes require authentication unless they are explicitly public account routes.
- Database queries are parameterized through Spring JDBC instead of concatenating user input into SQL.
- User-owned queries include the authenticated user's ID so one account cannot read another account's workspace.
- Email tokens are stored as hashes and have expiry times.
- AI analysis is off by default and checks the user's consent and daily limits.
- `APP_ORIGIN` is used to restrict browser origins. The app allows both loopback hostnames only for local development; a production domain must be configured explicitly.

These are implemented protections, not a substitute for an independent security review before a public launch.

## What happened while debugging local signup

These are real development lessons from making the local app work:

1. **The wrong web server answered on port 5173.** An old Vite development process was using the same port as the Docker web container. We identified the process by checking the listening port and stopped that stale process so the browser reached the current app.
2. **Signup returned 403.** The browser was opened at `127.0.0.1`, while the backend allowed only `localhost`. Browsers treat these as different origins. The CORS configuration now allows both loopback names in local development, while production stays restricted to its configured origin.
3. **Signup then returned 500.** PostgreSQL's JDBC driver could not infer a SQL type for Java `Instant` values passed directly as query parameters. Those values are now converted to JDBC `Timestamp` values where they are written or used in timestamp filters.
4. **The dashboard's problem query failed.** Optional search filters were written with `? IS NULL`; PostgreSQL could not determine the type of a null parameter. The query now explicitly casts those optional values to text.
5. **The API did not show generic server errors in logs.** The shared error handler now records unhandled exceptions on the server while still returning a safe generic response to the browser.

The images rebuilt successfully, the local signup and email verification flow completed, and the signed-in dashboard loaded without its request-error banner. This is a manual local check, not a comprehensive automated test suite.

## Current boundaries

- AI diagnosis exists on the backend but is not fully surfaced as a user-facing analysis workflow in the current web app.
- The reminder endpoint exists, but a scheduler or external job caller must invoke it.
- The starter problem catalogue contains metadata only.
- Local Compose settings are for local development. Public deployment has separate requirements described in [DEPLOYMENT.md](DEPLOYMENT.md).
