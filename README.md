# Care Plan Generator

[![CI](https://github.com/iwsanren/CarePlanGenerator/actions/workflows/ci.yml/badge.svg)](https://github.com/iwsanren/CarePlanGenerator/actions/workflows/ci.yml)

A full-stack web application for specialty pharmacies to automatically generate care plans using LLM technology.

Staff sign in through **Keycloak** (Spring Security, JWT) as an assistant or a pharmacist. It runs on a laptop with Docker Compose, or on a single AWS instance for a demo. All data is synthetic and the language model is a local mock unless you configure one.

## Background

**Customer:** A specialty pharmacy

**Problem:** Pharmacists spend 20-40 minutes per patient manually creating care plans. These are required for compliance and Medicare/pharma reimbursement. The pharmacy is short-staffed and backlogged.

**Solution:** A web application that allows medical assistants to input patient/order information and automatically generate care plans using an LLM.

## Architecture

```mermaid
flowchart TD
  staff["Pharmacy staff in the browser"] --> web["React application"]
  kc["Keycloak"] -.->|"sign-in, tokens"| web
  web -->|"REST with JWT"| api["Spring Boot API"]
  partner["Partner orders: JSON, XML, CSV"] -->|"intake adapters"| api
  file["CSV file uploaded by a pharmacist"] --> batch["Spring Batch import: one transaction per row"]
  batch --> api
  api --> db[("PostgreSQL: orders, care plans, versions, reviews")]

  api -->|"Redis mode, default"| redis[("Redis list")]
  redis --> worker["Scheduled worker"]
  db -->|"Kafka mode: outbox rows"| relay["Outbox relay"]
  relay --> topic[("Kafka: careplan.requested")]
  topic --> consumer["Consumer: claims the plan first"]
  consumer -.->|"technical failure after retries"| dlt[("Dead-letter topic")]

  worker --> llm["Language model, local mock by default"]
  consumer --> llm
  llm --> record["New version plus rule checks, reminders only"]
  record --> db
```

Every generated or uploaded care plan becomes a version. A pharmacist approves a version or returns it with a reason. Monitoring is Actuator with Prometheus and Grafana. The deployment has its own diagram in [Deploy to AWS](guides/DEPLOYMENT.md#deploy-to-aws-one-ec2-instance).

## Screenshots

### Employee sign-in

**Application sign-in gate** — employees sign in before accessing orders and patient data:

![Application sign-in gate](docs/screenshots/auth-sign-in.png)

**Keycloak login** — the `careplan` realm provides the login page for the Authorization Code + PKCE flow. Employee accounts are created by an administrator; public registration is disabled:

![Keycloak employee login](docs/screenshots/auth-keycloak-login.png)

<details>
<summary>View assistant and pharmacist permissions</summary>

**Assistant view** — a completed care plan can be downloaded; regeneration and replacement controls are hidden:

![Assistant care plan view](docs/screenshots/auth-assistant.png)

**Pharmacist view** — the same shared order also offers **Regenerate** and **Upload New**:

![Pharmacist care plan view](docs/screenshots/auth-pharmacist.png)

These screenshots show role-based UI controls. Spring Security independently enforces the corresponding API permissions. The displayed patient and provider records are synthetic demo data.

</details>

### Order workflow

**Orders list** — patients, providers, medications, and care plan status at a glance, including every state (`completed`, `pending`, `processing`, `failed`):

![Orders list](docs/screenshots/orders-list.png)

**New order form** — patient, provider, and order details in one submission:

![New order form](docs/screenshots/new-order-form.png)

**Order detail** — the generated care plan alongside patient/provider info and download/regenerate/upload actions:

![Order detail](docs/screenshots/order-detail.png)

**Version history** — every generation and upload is kept; a pharmacist approves a version or returns it with a reason:

![An approved care plan version](docs/screenshots/versions-approved.png)

**Comparing two versions** — line by line, calculated in the browser:

![Comparison of two care plan versions](docs/screenshots/versions-compare.png)

**Dashboard** (pharmacist only) — orders per day, statuses, generation time and failure rate:

![Dashboard](docs/screenshots/dashboard.png)

## Features

- ✅ Web form for patient/provider/order data entry (React + TypeScript)
- ✅ Real-time input validation (NPI, MRN, ICD-10, etc.) and unified error responses
- ✅ Duplicate detection for patients, providers, and orders, with warning handling
- ✅ LLM-powered care plan generation (OpenAI / Anthropic Claude / local mock)
- ✅ Async processing through a Redis queue (default) or Kafka with a transactional outbox, plus a polling API for generation status
- ✅ Care plan download, regenerate, and manual upload
- ✅ Care plan version history: every successful generation and upload is kept and can be read through the API
- ✅ Version page (`/orders/{id}/versions`, linked from the order as "Version history"): the versions, their content, a line-by-line comparison of two versions (calculated in the browser), the rule check reminders, the patient's allergies, and for pharmacists approve / return with a reason. Assistants can read everything but not decide. The Download button on the order shows, but does not depend on, whether the current version is approved.
- ✅ Adapter Pattern for ingesting orders from different external sources (JSON, XML, CSV)
- ✅ Bulk order import from a CSV file with Spring Batch: a result per row, restartable without creating an order twice (API only, pharmacist; see [Bulk order import](guides/API.md#bulk-order-import))
- ✅ CSV export/reporting endpoints and standalone Patient/Provider CRUD APIs
- ✅ Keycloak login (Authorization Code + PKCE S256), JWT validation and role-based authorization (assistant / pharmacist)
- ✅ Operator audit records for creation, regeneration, uploads, downloads, exports and restricted deletes
- ✅ Prometheus and Grafana monitoring through an authenticated root Compose overlay
- ✅ OpenAPI 3 / Swagger UI for the REST API
- ✅ Unit and integration tests, with GitHub Actions CI on every pull request
- ✅ AWS Lambda / SQS intake handler and Terraform stacks (API Gateway, Lambda, SQS, RDS), deployed and verified in a personal AWS account
- ✅ Production-style stack behind HTTPS and a single-instance AWS deployment with Terraform: only ports 80 and 443 open, shell through SSM Session Manager, secrets in Parameter Store (see [Deployment](guides/DEPLOYMENT.md))
- ✅ A local Jenkins pipeline with the same checks as GitHub Actions

## Not built

- Monitoring of the Kafka path: no Kafka metrics, Grafana panels or alerts on consumer lag or the dead-letter topic.
- Result events: nothing is published when a care plan finishes; the page polls for the status.
- The bulk import has no page (API only) and assumes a single application instance.
- The `Deploy` stage in Jenkins is a placeholder; deploying to AWS is done by hand.
- The allergy check uses a small demonstration table of drug names that is not clinically validated.

## Tech Stack

| Component | Technology |
|-----------|------------|
| Backend | Spring Boot 4.0, Spring Web MVC, Spring Data JPA |
| Authentication | Keycloak 26.4.0, Spring Security OAuth2 Resource Server, JWT |
| Database | PostgreSQL 15 |
| Task Queue | Redis 7 + Spring `@Scheduled` worker (default), or Apache Kafka 4.1 (KRaft) with a transactional outbox and a consumer |
| LLM | OpenAI / Anthropic Claude / local mock (configurable) |
| Frontend | React 18 + TypeScript, Vite, React Router, TanStack Query, React Hook Form + Zod, Tailwind CSS |
| Testing | JUnit 5, Mockito, H2, Testcontainers (PostgreSQL, Redis, Kafka), JaCoCo, Playwright (e2e) |
| CI | GitHub Actions (backend `verify` with Checkstyle, SpotBugs and JaCoCo threshold; frontend lint, tests with coverage threshold and build; Docker image builds) |
| Observability | Spring Boot Actuator, Micrometer, Prometheus, Grafana |
| API docs | OpenAPI 3 / Swagger UI (springdoc-openapi) |
| Infrastructure | Docker, Docker Compose, Caddy, Terraform (AWS EC2; practice stacks for Lambda, API Gateway, SQS, RDS), Jenkins |

## Quick Start

### Prerequisites

- Docker & Docker Compose 2.24+ (Linux containers), with about 4 GB of memory for Docker
- Git. Nothing else is needed to run the application; the first start builds the images and takes several minutes

### Setup

```bash
# 1. Clone repository
git clone https://github.com/iwsanren/CarePlanGenerator.git
cd CarePlanGenerator

# 2. Optional: override local demo settings and LLM configuration
cp .env.example .env
cp backend/.env.example backend/.env
# Edit backend/.env with your LLM_API_KEY (OpenAI) or CLAUDE_API_KEY
# Not required for local development: LLM_MOCK_ENABLED=true is the default,
# so the app runs end-to-end with a local mock LLM out of the box.

# 3. Start PostgreSQL, Redis, Kafka, Keycloak + its database, Spring Boot and React
docker compose up --build -d
docker compose ps
```

All services will be running via Docker. On first startup, the backend inserts mock data automatically (skipped if the database already has data — there is no separate seed command to run).

In PowerShell use `Copy-Item .env.example .env` and `Copy-Item backend/.env.example backend/.env`. Both env files are optional for the default local mock demo. Use `localhost` consistently; `127.0.0.1` is a different origin. Compose starts the backend only after Keycloak, PostgreSQL, Redis and Kafka report healthy (Kafka runs in the default Redis mode too), and React after the backend is healthy.

### Access the App

| Service | URL |
|---------|-----|
| Frontend | http://localhost:3000 |
| API | http://localhost:8080/api/v1/ |
| Actuator health | http://localhost:8080/actuator/health |
| Keycloak admin | http://localhost:8081/admin/ |
| Kafka (tools on this computer) | `localhost:29092`, bound to this computer only, no authentication |

### Local demo accounts and authentication

These defaults are **local development only**. Supply independent credentials through environment variables for another environment.

| Account | Password | Purpose |
|---|---|---|
| `assistant` | `AssistantDemo123!` | `careplan-api` client role `ASSISTANT` |
| `pharmacist` | `PharmacistDemo123!` | `careplan-api` client role `PHARMACIST` |
| `admin` | `local-admin-only` | Keycloak administration in the master realm; no application staff role |

All `/api/v1/**` endpoints require a valid employee access token. Assistants can view/create/update basic records and download completed plans. Pharmacists additionally regenerate/upload plans, import orders from a CSV file, use both export endpoints and delete patients/providers (subject to existing business constraints). Frontend visibility is supplemented by independent backend URL and service checks. A verified account with no staff role receives 403.

<details>
<summary>Authentication details (login flow, realm import, tokens, environment)</summary>

Click **Sign in** and use Keycloak's login page. Public registration and the frontend password grant are disabled. Administrators create employees in realm `careplan` and assign a **client role from `careplan-api`**. The public SPA client is `careplan-web`; it contains no client secret. Both employee roles share the pharmacy's existing records.

Realm import is versioned in `keycloak/careplan-realm.json`; passwords are environment placeholders. Import runs only when the realm is absent. Updating `.env` does **not** reset users/passwords in an existing Keycloak database: change them through the admin console. Existing pharmacy data is preserved and legacy orders are labeled `legacy` in the audit subject columns. Do not remove database volumes to apply authentication changes.

For direct API tools, send `Authorization: Bearer <access_token>` with an access token from the browser's Authorization Code login. Do not put tokens in URLs or use the ID token for API calls. Downloads/exports in React use authenticated Axios blob requests.

Root `.env` configures the public Keycloak URL, demo/admin/Keycloak DB credentials, pharmacy DB password, CORS and monitoring credentials. `backend/.env` configures optional LLM settings. The SPA redirect/logout URIs and web origin come from `CAREPLAN_APP_URL` (default `http://localhost:3000`) when the realm is first imported; on an existing database change them in the admin console. A newly imported realm also has brute force protection: ten wrong passwords, or two within one second, lock that account for 1 to 5 minutes (never permanently). An existing Keycloak database keeps its old setting. The guide explains the separate public issuer and internal Docker JWKS URL. PostgreSQL initialization passwords also apply only to a new database; rotate existing DB credentials deliberately.

</details>

### Reproduce authentication verification

Use Java 17 and Node.js 22 for host tests (the backend's container tests need Docker):

```powershell
cd backend
.\mvnw.cmd clean test
cd ..\frontend
npm.cmd ci
npm.cmd run build
npm.cmd run test:e2e
```

The browser tests require the running root Compose stack and Microsoft Edge (default). For Chrome set `$env:PLAYWRIGHT_CHANNEL='chrome'`; alternatively install Playwright Chromium and set `chromium`. For custom demo/admin passwords export the corresponding variables in the test shell as well; Playwright does not automatically load the root `.env`. The E2E suite creates synthetic orders and a temporary roleless Keycloak account, deletes only that temporary account, and preserves orders for inspection.

## Running Tests

From the `backend/` directory:

```bash
# Run all tests
./mvnw test
```

Windows PowerShell:

```powershell
.\mvnw.cmd test
```
Most tests use an H2 in-memory database, mocked queue infrastructure and local LLM support, so they do not require a real LLM API or running Keycloak. PostgreSQL-specific behaviour and both queues are verified against real PostgreSQL, Redis and Kafka containers with Testcontainers (the `*PostgresTest` and `*RedisTest` classes); on a developer machine these tests are skipped automatically when Docker is not available (CI treats a missing Docker as a failure, see [Continuous Integration](guides/OPERATIONS.md#continuous-integration)). Security filters remain enabled. The API test profile disables the actual worker to avoid consuming mocked queue entries; asynchronous processing is exercised by those container tests (failure scenarios of the Kafka path: `CarePlanScenarioPostgresTest`) and by the Docker/Keycloak browser tests.

## Project Structure

```text
backend/src/main/java/com/page24/backend
├── controller/      # REST controllers: HTTP request/response boundary
├── service/         # Business logic, versions and reviews, queues, workers, Kafka consumer, LLM calls
├── rules/           # Checks run on every care plan version (required sections, allergy conflicts)
├── allergy/         # Combining the allergy information of a patient
├── outbox/          # Transactional outbox: table access, sender, clean-up (Kafka mode)
├── batch/           # Spring Batch: the bulk order import job, its restart and file clean-up
├── intake/          # Multi-source intake adapters
├── repository/      # Spring Data JPA repositories
├── entity/          # JPA entities
├── dto/             # Request/response DTOs and mappers
├── validation/      # Shared validators (NPI, MRN, ICD-10)
├── exception/       # Unified API error handling
├── security/        # Spring Security config, Keycloak role mapping, audit trail
├── config/          # Web, Redis, Kafka and async configuration
└── aws/lambda/      # AWS Lambda / SQS practice code

backend/src/main/resources/db/migration/   # Flyway V1 to V10: audit, batch tables, generation timing, outbox,
                                           # claim columns, versions, reported allergies, rule checks,
                                           # reviews, order imports

frontend/src
├── components/      # Form, version and review, modal and UI components
├── pages/           # New order, order list, order detail, version history, dashboard
├── auth/            # Keycloak sign-in and route guards
├── hooks/           # React Query hooks and other shared hooks
├── services/        # API client
├── types/           # Shared TypeScript types
└── utils/           # Formatting, comparison and validation helpers

guides/              # API, deployment and operations guides
docker-compose.yml   # Local development stack; docker-compose.monitoring.yml adds Prometheus and Grafana
docker-compose.prod.yml, deploy/, infra/ec2/   # Production-style stack and the AWS deployment
ci/, jenkins/, Jenkinsfile, .github/           # Checks shared by GitHub Actions and Jenkins
keycloak/            # Realm import and the production Keycloak image
infra/lambda, rds-test, s3-test, sqs-test      # Earlier Terraform practice stacks
```

Important entry points:

- Backend application entry: `backend/src/main/java/com/page24/backend/BackendApplication.java`
- Main order API: `backend/src/main/java/com/page24/backend/controller/OrderController.java`
- Intake API: `backend/src/main/java/com/page24/backend/controller/IntakeController.java`
- Order business logic (validation + duplicate detection): `backend/src/main/java/com/page24/backend/service/OrderService.java`
- Background worker: `backend/src/main/java/com/page24/backend/service/CarePlanWorker.java`
- Care plan generation: `backend/src/main/java/com/page24/backend/service/CarePlanGenerationService.java`
- Kafka queue (writes the outbox): `backend/src/main/java/com/page24/backend/service/KafkaCarePlanQueue.java`
- Outbox sender: `backend/src/main/java/com/page24/backend/outbox/OutboxRelay.java`
- Kafka consumer and its processing steps: `backend/src/main/java/com/page24/backend/service/CarePlanKafkaConsumer.java`, `CarePlanProcessor.java`
- Frontend entry: `frontend/src/main.tsx`

## Documentation

| Guide | What is in it |
|---|---|
| [API](guides/API.md) | Input fields, duplicate detection, care plan generation, endpoints, bulk import |
| [Deployment](guides/DEPLOYMENT.md) | The production-style stack on your computer; deploying to AWS, operating and destroying it |
| [Operations](guides/OPERATIONS.md) | Code quality, CI, Jenkins, commands, environment variables, queue design, monitoring |
