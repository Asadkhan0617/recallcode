# Learn RecallCode and explain it in an interview

This guide is meant to help you understand the code, not memorize lines. Read the answer, then practise saying the same idea in your own words. Explain your actual role honestly; do not claim work or decisions you cannot explain.

## A short project introduction

> “RecallCode is a web app for building a steady data-structures-and-algorithms practice habit. A user saves problems and attempts. The backend stores that history in PostgreSQL and uses FSRS to schedule reviews. The frontend is React and TypeScript, the API is Java and Spring Boot, and Docker Compose runs the local app. It has account verification, private user data, analytics, and optional AI analysis that is off by default. I am currently preparing the deployment and adding automated coverage; the current local setup is not the same as a fully launched public service.”

Make the last sentence accurate for the version you are presenting. The source includes a production-shaped Compose example, but a public service still needs live hosting, email, secrets, monitoring, backups, testing, and security review.

## Understand the request path

If someone clicks **Add a problem**, this is the path:

1. React reads the form and sends JSON to an API route.
2. Nginx forwards `/api/...` to the Spring Boot API.
3. Spring Security checks that the request has a valid signed-in user.
4. The controller validates the fields and runs parameterized SQL.
5. PostgreSQL stores the problem and user-library relationship.
6. The API returns a status and JSON. React Query refreshes the visible list.

The browser never talks directly to the database. That is important because the API is where validation, authentication, and ownership rules are enforced.

## Concepts in simple language

### Frontend, backend, and API

- The **frontend** is what a person sees and clicks in the browser.
- The **backend** runs on the server. It checks rules and talks to the database.
- The **API** is the agreed set of URLs and request/response shapes that let the frontend talk to the backend.
- **JSON** is the text format the frontend and backend use to exchange fields and values.

### What is the database?

The database is the app's long-term memory. PostgreSQL stores information in related tables. A table has named columns and each row is one record. A user's attempts are still there after closing the browser or restarting the web server because the data is saved in PostgreSQL, not only in browser memory.

An **ID** identifies a row. A **foreign key** connects rows and helps prevent references to missing records. For example, each attempt points to the user problem it belongs to. Foreign keys also support removing related user data when an account is deleted.

**PostgreSQL** is a relational database: related information lives in tables with clear relationships and constraints. It suits this app because accounts, problems, attempts, cards, and review logs are strongly connected.

### Why Docker?

Docker packages a service and its runtime into a container. Docker Compose starts the web server, API, database, and local email catcher together with predictable names and ports. It reduces “works on my machine” setup differences. Docker does not automatically provide public hosting, backups, or secure secrets.

### What is a migration?

A database migration is a versioned change to the database structure. Flyway records which migration files ran. This lets a new environment create the schema in order and lets later versions add changes without manually rebuilding the database. Once a migration has been used on shared data, make a new migration instead of editing the old one.

### What is FSRS?

FSRS is a spaced-repetition scheduling algorithm. Instead of showing every problem every day, it estimates when a learner should review a card based on the review rating and history. A rating such as `AGAIN`, `HARD`, `GOOD`, or `EASY` changes the next due time. The app stores the scheduler state in `revision_cards` and completed reviews in `revision_logs`.

### What is React Query?

React Query (TanStack Query) keeps track of server data in the web app. It caches results, knows when a request is loading or failed, and can refetch data after a change. It is useful because the API, not the browser, owns the saved data.

## Interview questions and clear answers

### 1. What problem does RecallCode solve?

It helps someone keep a history of interview-practice problems and return to them at useful times. It combines a problem library, attempt notes, and a spaced-repetition review queue.

### 2. Why did you choose a modular monolith?

The app is one backend deployable, but its Java packages separate areas such as accounts, product data, reminders, and analysis. That is simpler to run than many microservices for an early product, while keeping responsibilities organized. If one area grows much larger later, it can be reconsidered with evidence.

### 3. How does the browser get data?

The React app sends HTTP requests to `/api/v1/...`. Nginx forwards API paths to the Spring Boot service. The API authenticates and validates the request, accesses PostgreSQL, and returns a JSON response.

### 4. How do you keep passwords safe?

The API uses BCrypt to store a password hash. A hash is not the original password and cannot simply be decoded back. Users sign in by checking a submitted password against the saved hash. Passwords should never be logged or stored as plain text.

### 5. Why verify email?

Verification confirms that the user controls the email address before allowing sign-in. The API generates a random token, stores its hash and expiry, and sends the raw token in a verification link. It stores the hash so a database read does not reveal a still-valid link.

### 6. What is a JWT and why have a refresh token too?

A JWT is a signed, short-lived access token. The API can validate its signature and expiry without looking up a server-side session for every request. When it expires, a longer-lived refresh token in an HTTP-only cookie can request a new access token. Refresh tokens rotate so a used token is replaced and can be revoked. The design needs secure secrets and HTTPS in production.

### 7. What is an HTTP-only cookie?

It is a browser cookie that ordinary page JavaScript cannot read. RecallCode uses an HTTP-only cookie for the refresh token. The secure production profile also marks it Secure, which means the browser sends it only over HTTPS.

### 8. What is CORS?

CORS is a browser security rule about which website origin can call an API. `localhost` and `127.0.0.1` look similar to a person but are different origins to a browser. That mismatch caused the original local signup 403. The local configuration now accepts both; a public deployment should set only its real HTTPS site origin.

### 9. How do you prevent SQL injection?

The backend uses Spring JDBC with parameterized queries. User values are bound as parameters instead of being concatenated into SQL text. The app also validates fields and constrains values in the database. All new database code should keep this pattern.

### 10. What is a foreign key?

A foreign key is a database rule that links one row to a row in another table. An attempt references a user-owned problem. This prevents attempts from pointing at a nonexistent problem and supports cleanup when a user deletes an account.

### 11. Why use PostgreSQL instead of keeping data in the browser?

Browser-only data is tied to one browser and can disappear when local storage is cleared. PostgreSQL lets the server persist data, apply relationships and constraints, and support the user's data across sessions and devices. The server can also enforce ownership rules.

### 12. How does an attempt create a review schedule?

The API checks that the user owns the problem, saves the attempt, and, when starting a schedule, asks the FSRS library for a card state and due time based on the rating. It stores the card so later reviews can update it. The review history is stored separately for analytics and auditing.

### 13. What is idempotency?

Idempotency means retrying the same request does not create the same record twice. The attempt route uses a client-provided idempotency key with a database uniqueness rule. This helps when a network response is lost and the browser retries.

### 14. Why use Flyway?

Flyway makes database changes repeatable and ordered. Instead of asking every developer or server operator to create tables manually, the API applies numbered migration files and tracks which versions ran.

### 15. What was the hardest bug you fixed?

“Local signup first returned 403 because the browser was on `127.0.0.1` while the backend allowed only `localhost`. After correcting local CORS, signup reached the API and exposed a second bug: PostgreSQL could not infer SQL types for Java `Instant` query parameters. Converting those parameters to JDBC timestamps fixed the registration path. A dashboard query also used nullable filters with an untyped `? IS NULL`; explicit casts fixed that. I added server-side exception logging to make generic API failures diagnosable.”

### 16. What is the difference between 401, 403, and 500?

- **401 Unauthorized:** the request is missing valid authentication.
- **403 Forbidden:** the request is authenticated or understood, but it is not allowed. A CORS rejection can also appear as 403.
- **500 Internal Server Error:** the server encountered an unexpected failure while processing the request.

The exact response body and server log are needed to know which code path failed.

### 17. How is AI handled?

AI analysis is optional and disabled by default. The API checks consent, input presence, and per-user/global quotas, then queues work for a background worker. A provider key is needed. The web UI does not yet include the full AI analysis experience, so it should not be presented as a finished user-facing feature.

### 18. Is the reminder system fully automatic?

No. The project includes reminder preferences and a protected API endpoint, but a trusted scheduler still needs to call that endpoint. Local Mailpit is not a public email provider. Both the scheduler and SMTP provider need to be set up for public reminders.

### 19. Is it production-ready now?

The app has a production-shaped container setup and a separate Compose example for managed PostgreSQL and real SMTP. The current deployment still needs real hosting, domain/HTTPS, real credentials, backups, monitoring, automated tests, a restore rehearsal, and security review. A successful local signup is a useful manual check, not proof of production readiness.

### 20. What would you improve next?

Add automated tests for account flows, ownership boundaries, scheduling, and API routes; add CI to build and run checks on every pull request; complete the user-facing AI workflow or remove its UI setting until ready; automate reminder scheduling; add backup/restore procedures and monitoring; and run accessibility and security reviews.

## A practical learning plan

### Session 1: Run and observe

Start the app locally. Create a test account, verify it in Mailpit, sign in, and inspect the Today, Problems, Analytics, and Settings pages. Learn how to view Docker service logs.

### Session 2: Follow one feature

Trace **Add a problem** from its React form, through `src/lib/api.ts`, into the Spring controller and PostgreSQL tables. Draw the route and note what each layer validates.

### Session 3: Learn the database

Read `V1__initial_schema.sql`. Identify primary keys, foreign keys, unique constraints, and the account-deletion cascade. Explain how an `attempts` row is connected to a user.

### Session 4: Follow spaced repetition

Trace an attempt into the FSRS card and a review into the review log. Explain why the current card and historical log are separate records.

### Session 5: Change one small thing

For example, adjust a label or add a field validation. Follow the local-development loop in [DEVELOPMENT.md](DEVELOPMENT.md). Observe the error, inspect logs, and describe the fix before changing more code.

### Session 6: Prepare to explain it

Practise the introduction and questions above without reading. Be ready to explain one design choice, one bug, one limitation, and the next three improvements.

## What to say about development assistance

If an interviewer asks how the work was done, give a truthful account of your own contribution and tools. A strong explanation shows that you can trace the code, explain trade-offs, reproduce a bug, and improve the result. Do not claim independent work that you did not do; understanding and maintaining the code is stronger than memorizing a story.
