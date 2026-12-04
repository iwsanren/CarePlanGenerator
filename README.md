# Care Plan Generator

[![CI](https://github.com/iwsanren/CarePlanGenerator/actions/workflows/ci.yml/badge.svg)](https://github.com/iwsanren/CarePlanGenerator/actions/workflows/ci.yml)

A full-stack web application for specialty pharmacies to automatically generate care plans using LLM technology.

The Docker/Spring MVC application now uses **Keycloak + Spring Security JWT authentication** with assistant/pharmacist permissions. 

## Background

**Customer:** A specialty pharmacy

**Problem:** Pharmacists spend 20-40 minutes per patient manually creating care plans. These are required for compliance and Medicare/pharma reimbursement. The pharmacy is short-staffed and backlogged.

**Solution:** A web application that allows medical assistants to input patient/order information and automatically generate care plans using an LLM.

## Architecture

```mermaid
flowchart TD
  U["Pharmacy staff"] --> FE["React and TypeScript"];
  KC["Keycloak"] -.->|"issues tokens"| FE;
  FE -->|"JWT"| API["Spring Boot REST API"];
  EXT["External sources: JSON, XML, CSV"] --> AD["Intake adapters"];
  AD --> API;
  API --> PG[("PostgreSQL")];
  API -->|"enqueue (default)"| R[("Redis queue")];
  R --> W["Scheduled worker"];
  W -->|"retry x3"| LLM["LLM provider"];
  W --> PG;
  API -.->|"kafka mode: outbox row"| PG;
  PG -.-> RL["Outbox relay"];
  RL -.-> K[("Kafka")];
  K -.-> C["Kafka consumer"];
  C -.->|"retry x3"| LLM;
  C -.-> PG;
  API --> M["Actuator, Prometheus, Grafana"];
```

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
- ✅ Bulk order import from a CSV file with Spring Batch: a result per row, restartable without creating an order twice (API only, pharmacist; see [Bulk order import](#bulk-order-import))
- ✅ CSV export/reporting endpoints and standalone Patient/Provider CRUD APIs
- ✅ Keycloak login (Authorization Code + PKCE S256), JWT validation and role-based authorization (assistant / pharmacist)
- ✅ Operator audit records for creation, regeneration, uploads, downloads, exports and restricted deletes
- ✅ Prometheus and Grafana monitoring through an authenticated root Compose overlay
- ✅ OpenAPI 3 / Swagger UI for the REST API
- ✅ Unit and integration tests, with GitHub Actions CI on every pull request
- ✅ AWS Lambda / SQS intake handler and Terraform stacks (API Gateway, Lambda, SQS, RDS), deployed and verified in a personal AWS account 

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
| Infrastructure | Docker, Docker Compose, Terraform (AWS Lambda, API Gateway, SQS, RDS) |

## Quick Start

### Prerequisites

- Docker & Docker Compose 2.24+ (Linux containers)

### Setup

```bash
# 1. Clone repository
git clone <repo-url>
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

Root `.env` configures the public Keycloak URL, demo/admin/Keycloak DB credentials, pharmacy DB password, CORS and monitoring credentials. `backend/.env` configures optional LLM settings. Changing the public URL also requires updating the SPA redirect/logout URIs and web origins in Keycloak. The guide explains the separate public issuer and internal Docker JWKS URL. PostgreSQL initialization passwords also apply only to a new database; rotate existing DB credentials deliberately.

</details>

### Reproduce authentication verification

Use Java 17+ and Node.js 18+ for host tests:

```powershell
cd backend
.\mvnw.cmd '-Dspring.profiles.active=test' clean test
cd ..\frontend
npm.cmd ci
npm.cmd run build
npm.cmd run test:e2e
```

The browser tests require the running root Compose stack and Microsoft Edge (default). For Chrome set `$env:PLAYWRIGHT_CHANNEL='chrome'`; alternatively install Playwright Chromium and set `chromium`. For custom demo/admin passwords export the corresponding variables in the test shell as well; Playwright does not automatically load the root `.env`. The E2E suite creates synthetic orders and a temporary roleless Keycloak account, deletes only that temporary account, and preserves orders for inspection.

## Input Fields

Field names are camelCase, matching `CreateOrderRequest`.

### Patient Information

| Field | Type | Validation |
|-------|------|------------|
| patientFirstName | string | Required |
| patientLastName | string | Required |
| patientMrn | string | Required, exactly 6 digits |
| patientDateOfBirth | date | Optional |
| patientSex | string | Optional |
| patientWeightKg | number | Optional; if given, > 0 and ≤ 500 |
| patientAllergies | string | Optional |

### Provider Information

| Field | Type | Validation |
|-------|------|------------|
| providerName | string | Required |
| providerNpi | string | Required, exactly 10 digits |

### Order Information

| Field | Type | Validation |
|-------|------|------------|
| medicationName | string | Required |
| primaryDiagnosis | string | Required, ICD-10 format (e.g., G70.00) |
| additionalDiagnoses | list of strings | Optional; each entry must be ICD-10 format |
| medicationHistory | list of strings | Optional; each entry up to 500 characters |
| patientRecords | string | Optional free text (clinical notes) |

## Duplicate Detection Logic

### Patient Duplicates

| Scenario | Condition | Result |
|----------|-----------|--------|
| Exact match | MRN matches an existing patient, and name + date of birth also match (or no DOB was submitted) | ✅ Reuse existing patient |
| MRN conflict | MRN matches an existing patient, but name or date of birth differs | ⚠️ WARNING (must resubmit with `confirm=true`) |
| Possible duplicate | MRN is new, but name + date of birth match an existing patient | ⚠️ WARNING (must resubmit with `confirm=true`) |
| Similar name | MRN is new, name matches an existing patient (DOB not given or not matched) | ⚠️ WARNING (informational, does not block) |
| No match | MRN and name are both new | ✅ Create new patient |

### Provider Duplicates

| Scenario | Condition | Result |
|----------|-----------|--------|
| Exact match | NPI same + provider name same | ✅ Reuse existing provider |
| NPI conflict | NPI same + provider name different | ❌ ERROR (blocked, must correct name) |
| Similar name | NPI is new, but an existing provider shares the same surname | ⚠️ WARNING (informational, does not block) |
| No match | NPI is new, no name overlap | ✅ Create new provider |

### Order Duplicates

| Scenario | Condition | Result |
|----------|-----------|--------|
| Exact duplicate | Same patient + same medication + same day | ❌ ERROR (blocked, cannot proceed) |
| Possible duplicate | Same patient + same medication + different day | ⚠️ WARNING (must resubmit with `confirm=true`) |

### Allergies

A new patient gets the allergies entered on the order. For an existing patient the record is **never overwritten**:

| Scenario | Result |
|----------|--------|
| Nothing entered, or the same entries as the record | Nothing happens |
| Record empty, name matches **and** the submitted date of birth equals the patient's | Written to the record (`PATIENT_ALLERGY_SAVED`, informational) |
| Record empty, identity not confirmed | Kept on the order (`PATIENT_ALLERGY_NOT_SAVED`, must resubmit with `confirm=true`) |
| Entry differs from the record | Kept on the order (`PATIENT_ALLERGY_MISMATCH`, must resubmit with `confirm=true`) |

The care plan prompt reads the record together with the values kept on **all** orders of that patient. "No known allergies" never takes away a named allergy, and only the record can establish it. The warning messages never repeat the allergies.

Limits: a value kept on an order cannot be edited or removed through the API, so a typing mistake stays in every later prompt; a mistyped MRN adds another person's allergies to this patient; the web UI does not display allergies yet; and when a record is filled on a successful order, the UI does not show that notice (the API returns it).

## Care Plan Generation

### Input to LLM

The order is rendered into a Markdown-style prompt with these sections:
- `PATIENT DEMOGRAPHICS` — name, MRN, date of birth, sex, weight, allergies (see [Allergies](#allergies))
- `REFERRING PROVIDER` — name, NPI
- `MEDICATION ORDER` — medication name
- `DIAGNOSES` — primary + secondary (additional) ICD-10 codes
- `MEDICATION HISTORY`
- `CLINICAL NOTES` — free-text patient records

### Output Required Headers

The generated care plan must include these sections:
1. Problem list / Drug therapy problems (DTPs)
2. Goals
3. Pharmacist interventions / plan
4. Monitoring plan

LLM calls are retried up to 3 times with exponential backoff in both queue modes (`CarePlanGenerationService` for Redis, `CarePlanLlmCaller` for Kafka); after all retries fail, the care plan is marked `FAILED` with a generic, PHI-free error message.

## API Endpoints

### Orders

```bash
# Create order (triggers care plan generation)
POST /api/v1/orders

# List orders: filter, sort, paginate (see "Listing and searching orders" below)
GET /api/v1/orders
GET /api/v1/orders?status=completed&created_from=2026-11-01&sort=created_at,desc&page_size=50

# Get order details
GET /api/v1/orders/{id}

# Get care plan generation status (for polling)
GET /api/v1/orders/{id}/status

# DEPRECATED, use GET /api/v1/orders with patient_name or mrn (this one is not paginated)
GET /api/v1/orders/search?patient_name=John
GET /api/v1/orders/search?mrn=123456

# Regenerate a completed/failed care plan
POST /api/v1/orders/{id}/regenerate

# Manually supply care plan content instead of generating it
POST /api/v1/orders/{id}/careplan/upload

# Download a completed care plan as a text file
GET /api/v1/orders/{id}/careplan/download

# Version history: the list (no content), then one version with its content
GET /api/v1/orders/{id}/careplan/versions
GET /api/v1/orders/{id}/careplan/versions/{versionNo}

# A pharmacist approves a version, or returns it with a reason (see "Approving and returning a version")
POST /api/v1/orders/{id}/careplan/versions/{versionNo}/approve
POST /api/v1/orders/{id}/careplan/versions/{versionNo}/return

# The allergies the rule checks read: the patient record, what orders reported, and the two together
GET /api/v1/orders/{id}/careplan/allergies
```

`regenerate` and `careplan/upload` return a business error while a generation is already `PROCESSING` for that order. `careplan/download` returns a business error unless the care plan is `COMPLETED`.

#### Care plan versions

Every successful generation and every upload adds a version: number (1, 2, 3, … per care plan), `source` (`GENERATED` or `UPLOADED`), `createdAt`, `createdBy` (the uploader's account id, or `system` for generated content) and the content. The version is written in the same transaction as the content; a failed generation, or a Kafka result whose claim is no longer current, adds none. Regenerating clears the current content and keeps the earlier versions. Assistants and pharmacists can read them, as they can read the care plan. Versions are deleted together with their care plan (when a patient is deleted).

When an existing database is upgraded, the content each care plan holds at that moment becomes version 1; earlier contents were overwritten and cannot be recovered. Comparing two versions is not implemented yet.

#### Rule checks on a version

Every version also carries the result of two rule checks, written in the same row when the version is written. They are **reminders for the pharmacist, not a decision**: nothing is blocked or approved by them, there is no "passed" or "safe", and no LLM is called. The statuses are `REVIEW_NEEDED`, `NO_ISSUE_FOUND` (these rules found nothing, which says nothing more), `PARTIALLY_CHECKED`, `NOT_CHECKED` (with a reason) and `ERROR`.

- **Sections** (`sectionStatus`): the four sections the prompts ask for are looked for as headings (Problem list / DTPs, Goals, Pharmacist interventions, Monitoring plan, with the usual variants). Each is reported as found, empty (nothing under the heading) or missing. Text after the colon on the heading line counts as content. A heading in another language is reported missing.
- **Allergies** (`allergyStatus`): the allergies of the patient (the record together with what orders reported that was never written to it, see [Allergies](#allergies)) are compared with the medication of the order and with the plan text. A drug of the record, or of its group in a small built-in table, that the plan gives or uses is a `CONFLICT`. A plan that only names the allergy ("allergic to penicillin", "avoid ...") is a `MENTION` and needs no review. A plan that denies the allergy, or says "no known drug allergies" against a record with a drug of the table, is `CONTRADICTS_RECORD`. Entries that cannot be read are counted, never guessed: all of them unreadable is `NOT_CHECKED` (`UNREADABLE_RECORD`), some of them `PARTIALLY_CHECKED`. No record, or "no known allergies", is `NOT_CHECKED` (`NO_ALLERGY_RECORD`, `NO_KNOWN_ALLERGIES`). At most 100 findings are kept, those that need review first; the status is worked out from all of them.

Limits: the drug table is a small demo table and **has not been checked clinically**. Cross-reactions (penicillin and cephalosporins), misspelled names, brand names and excipients that are not in it are not found. A plan that says a drug was stopped is still reported, and "Avoid ibuprofen, naproxen" reports naproxen: when in doubt the check reports. A result is not recalculated when the patient's allergies change; the detail of a version says `allergyRecordChanged` instead. Versions written before the checks existed (migration V8) have no result and are `NOT_CHECKED` with the reason `CHECK_NOT_RUN`; they are never filled in afterwards. If a check itself fails, the version is still written, with the status `ERROR`; a failing database query fails the write like any other.

The version list has `sectionStatus` and `allergyStatus` for each entry. One version returns, besides the content, `ruleCheck` (rules version, the result per section, the allergy text the check ran against, and the findings with the allergy entry, the drug word, where it was found and the line) and `allergyRecordChanged`. The result holds the allergy text and is patient data like the plan; it holds no piece of the plan, and nothing in it is logged.

#### Approving and returning a version

A pharmacist can approve a version of a care plan, or return it with a reason. Assistants can read the decisions but not make them (pharmacist role, checked at the URL and on the service method). Every decision is a row in `care_plan_version_reviews` (migration V9) with who decided and when; rows are only added, and the state of a version is its latest row. No row means `UNREVIEWED`. The person who uploaded a version may approve it themselves; the account id is recorded.

| Question | Rule |
|---|---|
| Which version can be decided on? | Only the **current** one: the latest version, while the care plan is `COMPLETED`. Older versions are read only and keep the decision they had. While a regeneration runs there is nothing to decide on. Otherwise 409 `CAREPLAN_VERSION_NOT_CURRENT`. |
| What can follow what? | An undecided version can be approved or returned. An approved one can still be returned (the way back, with a reason). A returned one is final: the way on is a new version (regenerate or upload). Anything else is 409 `CAREPLAN_VERSION_STATE_INVALID`. |
| A new version appears | It starts as `UNREVIEWED`. An approval never carries over to the next version, and the approval of an older version does not mean that the current plan is approved. |
| An approval and a regeneration, upload or second reviewer at the same time | The decision first locks the care plan row (the lock the writers of versions take), then reads what it depends on, so each pair is decided before or after the other, never in between. |
| Does a check result block an approval? | No. The check results are reminders. The page asks the reviewer to confirm that they have seen them when a check needs review or the allergy record changed, and sends `checksAcknowledged` with the approval. The server only records it. |

`return` needs `{"reason": "..."}`: required, at most 1000 characters (400 `RETURN_REASON_REQUIRED` / `RETURN_REASON_TOO_LONG`). The reason can contain patient data. It is stored only in the decision row and returned only in the detail of that version. It is not written to the audit events (which hold who, when and which order, as for every other action), not to the application log, and not repeated in any error. Returning does not regenerate anything.

The version list has `review` (`state`, `reviewedBy`, `reviewedAt`) for each entry. The detail also has the reason and `checksAcknowledged`, and `canApprove` / `canReturn`, which say what the current state allows (the server checks the same rules). Downloads and exports are not changed by approvals: they give the current content whether or not it is approved.

#### Listing and searching orders

`GET /api/v1/orders` takes these optional query parameters. All given filters must match (AND).

| Parameter | Meaning |
|---|---|
| `page`, `page_size` | Page number from 1 (default 1); rows per page, 1 to 100 (default 20) |
| `status` | Care plan status: `pending`, `processing`, `completed`, `failed` |
| `created_from`, `created_to` | First and last day to include, `yyyy-MM-dd`, UTC calendar days; `created_from` must not be after `created_to` |
| `medication` | Part of the medication name (case-insensitive) |
| `provider_id`, `provider_name` | Provider id; part of the provider's name (case-insensitive) |
| `patient_id`, `patient_name`, `mrn` | Patient id; part of the first name, last name or "first last" (case-insensitive); exact MRN |
| `sort` | `field`, `field,asc` or `field,desc`. Repeat the parameter for more than one (the first has the highest priority). Fields: `id`, `created_at`, `medication`, `patient_name` (last name, then first name), `provider_name`, `status` (alphabetical). Each field at most once. |

- Without `sort`, the newest orders come first. Rows that tie on every sort key are ordered by id, newest first, so paging never repeats or skips a row.
- Text filters are at most 100 characters, and `%` and `_` in them are ordinary characters, not wildcards.
- A page past the last one returns an empty `results` and the real `count`.
- A bad parameter returns `400` in the usual error format, for example `INVALID_SORT`, `INVALID_DATE_RANGE`, `INVALID_PAGE_SIZE`. The message never repeats the value you sent, because filters can be a patient name or an MRN.
- Names and MRNs are sent in the URL query string, so they can appear in the access logs of a reverse proxy in front of the API. Keep those logs as protected as the data itself.

### Create Order Request Body

```json
{
    "patientFirstName": "John",
    "patientLastName": "Doe",
    "patientMrn": "123456",
    "patientDateOfBirth": "1980-01-01",
    "patientSex": "Female",
    "patientWeightKg": 72,
    "patientAllergies": "None known",
    "providerName": "Dr. Smith",
    "providerNpi": "1234567890",
    "medicationName": "IVIG",
    "primaryDiagnosis": "G70.00",
    "additionalDiagnoses": ["I10", "K21.9"],
    "medicationHistory": ["Pyridostigmine 60mg q6h PRN"],
    "patientRecords": "Progressive muscle weakness over 2 weeks."
}
```

### Multi-source intake APIs

These endpoints demonstrate the Adapter Pattern. External payloads may have different shapes, but each adapter converts its source format into the internal order request model, then reuses the same duplicate-detection logic as `POST /api/v1/orders`.

```bash
POST /api/v1/intake/clinic-b      # Content-Type: application/json
POST /api/v1/intake/pharma-corp   # Content-Type: application/xml
POST /api/v1/intake/hospital-d    # Content-Type: text/csv
```

If a duplicate triggers a warning, resubmit with `?confirm=true`, e.g. `POST /api/v1/intake/clinic-b?confirm=true`. The allergy warnings above work the same way.

Allergies per source:
- **clinic-b (JSON):** the entries of `allergies`, as sent. A missing or empty array means "not recorded".
- **pharma-corp (XML):** `AllergyInformation`. Entries are `<Allergy>Penicillin</Allergy>` or `<Allergy><AllergenName>…</AllergenName><Reaction>…</Reaction></Allergy>` (an assumed format; the partner sample only has an empty list). `HasKnownAllergies=false` with a completely empty `AllergyList` is stored as `No known allergies`; anything that cannot be read is stored as `Known allergies, not specified`.
- **hospital-d (CSV):** the format has no allergy column; this endpoint reads one data row and ignores other columns. The [bulk import](#bulk-order-import) accepts an optional `allergies` column.

### Bulk order import

A pharmacist uploads a CSV file; a Spring Batch job creates one order per row, in the background. Each row goes through the same validation, duplicate detection and queueing as the intake endpoints, and each created order starts one care plan generation. There is no page for it yet, and it is not part of the Lambda profile.

```bash
POST /api/v1/order-imports                 # multipart/form-data, part "file"; 202 {"importId": 1}
GET  /api/v1/order-imports/{id}            # status, counts and the result of every row
POST /api/v1/order-imports/{id}/restart    # run an import again that did not complete
```

```bash
curl -X POST http://localhost:8080/api/v1/order-imports -H "Authorization: Bearer $TOKEN" -F "file=@orders.csv"
```

#### The file

The Hospital D columns, with a **required header row** naming each of them once, in any order. `allergies` may be added; any other column refuses the file, so that nothing in it is dropped without notice.

```csv
source_system,request_id,created_at,pt_id,pt_given,pt_family,pt_dob_yyyymmdd,doc_npi,doc_full_name,drug_label,dx_primary,dx_extra,med_hist_blob,clinical_note_blob,allergies
EXAMPLE,REQ-1,2026-01-15T10:00:00Z,000001,Test,Patient,20000101,0000000001,Dr. Demo Provider,IVIG,G70.00,I10|K21.9,Example medication 10mg daily,"Synthetic note, line one
line two",Penicillin
```

`pt_id` is the MRN, `dx_extra` is separated by `|`, `med_hist_blob` by `;`. UTF-8 (a byte order mark is fine). A quoted value may contain commas, line breaks and doubled quotes (`""`). Limits: 256 KB and 50 data rows (`careplan.import.max-file-size`, `careplan.import.max-rows`).

A file that is wrong as a whole is refused with `400` and nothing is stored: `IMPORT_FILE_EMPTY`, `IMPORT_FILE_TOO_LARGE`, `IMPORT_TOO_MANY_ROWS`, `IMPORT_HEADER_INVALID`, `IMPORT_FILE_NOT_UTF8`, `IMPORT_FILE_MALFORMED` (above 1 MB the server answers `413`).

#### Results

`status` is `QUEUED`, `RUNNING`, `COMPLETED`, `FAILED`, `INTERRUPTED` (the application stopped during the run) or `NOT_STARTED` (accepted, but never run). `COMPLETED` means that every row has a result, not that every row created an order. Each row has its `lineNumber` (the line of the file the row starts on), `outcome` (`CREATED` with `orderId`, or `FAILED`), and codes. No value from the file is kept in a result.

| `errorCode` of a row | Meaning |
|---|---|
| `VALIDATION_FAILED` | A field is missing or badly formatted; `errorFields` names it |
| `INVALID_DATE_OF_BIRTH` | Not a real `yyyyMMdd` date |
| `DUPLICATE_ORDER_SAME_DAY`, `DUPLICATE_NPI_NAME_MISMATCH` | Blocked, as on `POST /api/v1/orders` |
| `CONFIRMATION_REQUIRED` | A warning that needs a person (`warningCodes` says which): possible duplicate, MRN conflict, allergies that differ from the record or could not be saved |
| `ROW_COLUMN_COUNT` | The row has more or fewer values than the header |
| `ROW_REJECTED_BY_DATABASE` | The database refused a value, for example a text longer than its column |

**The import never confirms a warning.** A `CONFIRMATION_REQUIRED` row creates nothing and changes no patient record. Review it, then enter that order on the New Order page (or an intake endpoint) and confirm it there. Warnings that need no confirmation are listed on `CREATED` rows. Rows with a result are final: to try a refused row again, correct it and upload it in a new file.

#### Technical failures and restart

A failure that is not about the row (database or queue unavailable, a programming error) stops the job: `status` is `FAILED`, `stoppedAtLine` is the line it stopped at and `stoppedReason` the class name of the error (`stoppedAtLine` 0: the stored file could not be read). The rows before it keep their results and orders.

1. Repair the cause (see the application log) and call `restart`. Rows that have a result are skipped: an order and the result of its row are committed in one transaction, so a restart cannot create it twice. The remaining orders are created in the name of whoever restarted.
2. **If it stops at the same line again** and the cause is that row, restarting will not get past it. Remove that line from your file and **upload the whole file again**. The rows already imported are not created twice: the duplicate check refuses them (`DUPLICATE_ORDER_SAME_DAY` on the same day, `CONFIRMATION_REQUIRED` on a later day) and the rest is imported. This relies on MRN and medication being unchanged: if you edit those in a row that was already imported, it counts as a new order. Enter the removed order by hand once its cause is repaired.

`restart` also starts a `NOT_STARTED` or `INTERRUPTED` import. It answers `404 IMPORT_NOT_FOUND`, or `409` with `IMPORT_ALREADY_RUNNING` (queued or running), `IMPORT_ALREADY_COMPLETED`, `IMPORT_FILE_EXPIRED` (upload the file again) or `IMPORT_NOT_RESTARTABLE`.

#### The uploaded file, identity and privacy

- The file is patient data. It is stored in PostgreSQL (`order_imports.file_content`), not on disk, and the upload is not written to a temporary file. The file name is not stored.
- It is deleted when the job completes. For every other import that is not queued or running, it is deleted 24 hours after the upload (`careplan.import.file-retention`) by a clean-up that runs at start-up and every 10 minutes, so only while the application runs. This clears the column; it does not scrub database pages or backups.
- Job parameters hold the import id only. Names, MRNs and file contents do not go into the `BATCH_*` tables, the import results, the audit events or the log.
- A run happens in the name of the pharmacist who uploaded or restarted it (`created_by_subject` of the orders and the `ORDER_CREATED` audit events). Upload and restart are audited as `ORDER_IMPORT_SUBMITTED` and `ORDER_IMPORT_RESTARTED`. A role withdrawn during a run is not noticed until the next request.
- Imports run one at a time. This assumes **one application instance**: another instance would not know that an import is running.
- In Redis queue mode the known loss of a task when the worker dies applies to imported orders too (see [Care plan queue](#care-plan-queue-redis-and-kafka)).

### Reports & Export

```bash
# Export every order + care plan as CSV, unfiltered
GET /api/v1/export

# Export orders as CSV, with optional filters
GET /api/v1/reports/orders/export?format=csv&start_date=2026-01-01&end_date=2026-01-31&status=COMPLETED&provider_id=1
```

### Patients / Providers

Standalone CRUD APIs for patients and providers (not wired into the frontend UI, which manages them implicitly through order creation):

```bash
POST   /api/v1/patients
GET    /api/v1/patients
GET    /api/v1/patients/{id}
GET    /api/v1/patients/by-mrn/{mrn}
GET    /api/v1/patients/{id}/orders
GET    /api/v1/patients/{id}/history
PUT    /api/v1/patients/{id}
DELETE /api/v1/patients/{id}

POST   /api/v1/providers
GET    /api/v1/providers
GET    /api/v1/providers/by-id/{id}
GET    /api/v1/providers/by-npi/{npi}
PUT    /api/v1/providers/{id}
PATCH  /api/v1/providers/{id}
DELETE /api/v1/providers/{id}
```

### API documentation (OpenAPI / Swagger UI)

The REST API is described with OpenAPI 3 (springdoc-openapi) and browsable in Swagger UI. The docs are **off by default** (the app serves neither the spec nor the UI) and are meant for local development and demos:

- `docker compose up` turns them on for the backend container (`SPRINGDOC_API_DOCS_ENABLED` / `SPRINGDOC_SWAGGER_UI_ENABLED`, default `true` in `docker-compose.yml`; set them to `false` to disable).
- Running the backend directly: use the `docs` Spring profile, e.g. `./mvnw spring-boot:run -Dspring-boot.run.profiles=docs`.

| What | URL (backend on port 8080) |
|------|-----|
| Swagger UI | http://localhost:8080/swagger-ui/index.html |
| OpenAPI spec (JSON) | http://localhost:8080/v3/api-docs |

When enabled, only these documentation paths are public (they describe request/response shapes and contain no patient data). Every `/api/v1/**` endpoint still requires a valid employee token and keeps its role rules; calling it from Swagger UI without authorizing returns 401.

**Authorize with a token** (no Keycloak login is wired into Swagger UI):

1. Open the React app (http://localhost:3000) and sign in as `assistant` or `pharmacist`.
2. Open the browser DevTools → Network tab and click any request to `/api/v1/...`.
3. Copy the value after `Bearer ` in its `Authorization` request header (the access token, not the ID token).
4. In Swagger UI click **Authorize**, paste only the token into the `bearerAuth` field, and confirm.

Access tokens are short-lived; repeat the steps if requests start returning 401. Tokens are credentials: do not put them in URLs or commit them.

The three `/api/v1/intake/*` operations include small synthetic example payloads (JSON, XML, CSV) for the "Try it out" panel.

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
Most tests use an H2 in-memory database, mocked queue infrastructure and local LLM support, so they do not require a real LLM API or running Keycloak. PostgreSQL-specific behaviour and both queues are verified against real PostgreSQL, Redis and Kafka containers with Testcontainers (the `*PostgresTest` and `*RedisTest` classes); on a developer machine these tests are skipped automatically when Docker is not available (CI treats a missing Docker as a failure, see "Continuous Integration"). Security filters remain enabled. The API test profile disables the actual worker to avoid consuming mocked queue entries; asynchronous processing is exercised by those container tests (failure scenarios of the Kafka path: `CarePlanScenarioPostgresTest`) and by the Docker/Keycloak browser tests.

## Code Quality (Checkstyle and SpotBugs)

Two static analysis checks are bound to the Maven `verify` phase, so `./mvnw verify` (and therefore CI) fails when either reports a problem. They never run during `mvn package -DskipTests`, which is what the backend Dockerfile uses.

| Tool | What it reads | Configuration | Scope |
|---|---|---|---|
| Checkstyle 12.3.1 (Maven plugin 3.6.0) | Java source files | `backend/config/checkstyle/checkstyle.xml` | `src/main` only: 120-column lines, no wildcard imports, no unused imports, braces on every `if`, no tabs, final newline, naming rules |
| SpotBugs 4.10.5 (Maven plugin 4.10.5.0) | Compiled classes in `target/classes` | `backend/config/spotbugs/spotbugs-exclude.xml` | Only High-priority findings fail the build |

Checkstyle 13 and later need Java 21, while CI and the Dockerfile build with Java 17, so the engine is pinned to the 12.x line.

Run them on their own from `backend/`:

```bash
./mvnw checkstyle:check
./mvnw compile spotbugs:check
```

Each SpotBugs suppression must name the class and bug pattern and carry a comment explaining why it is safe; do not switch off whole bug categories. SpotBugs only logs a message (it does not fail) if the exclude file cannot be parsed, so look for `Unable to read filter` in the build log after editing it.

### IntelliJ IDEA setup

Point both IDE plugins at the same files Maven uses, so the editor shows what `verify` will enforce.

**Checkstyle** (plugin: *CheckStyle-IDEA*)

1. Install the plugin: *Settings | Plugins | Marketplace*, search for `CheckStyle-IDEA`, restart the IDE.
2. Open *Settings | Tools | Checkstyle*.
3. Set *Checkstyle version* to `12.3.1` (the same engine as Maven, otherwise results can differ).
4. Set *Scan Scope* to `Only Java sources (but not tests)` to match the Maven configuration.
5. Under *Configuration File* click `+`, choose *Use a local Checkstyle file*, select `backend/config/checkstyle/checkstyle.xml`, give it a description such as `CarePlan backend`, and finish the dialog.
6. Tick the *Active* box next to the new entry and click *Apply*.
7. Use the *Checkstyle* tool window (View | Tool Windows | Checkstyle) to scan the current file or the whole module.

**SpotBugs** (plugin: *SpotBugs*)

1. Install the plugin: *Settings | Plugins | Marketplace*, search for `SpotBugs`, restart the IDE.
2. Open *Settings | Tools | SpotBugs*.
3. On the *Detector* tab set the report threshold (minimum rank/priority) to `High`, matching `threshold=High` in `pom.xml`.
4. On the *Filter* tab, under *Exclude filter files*, click `+` and select `backend/config/spotbugs/spotbugs-exclude.xml`.
5. Build the module first (*Build | Build Project*), because SpotBugs analyses compiled classes, then run the analysis from the *SpotBugs* tool window or the editor context menu.

Menu and option names differ slightly between plugin versions; the settings that matter are the Checkstyle engine version, the config file path, and the SpotBugs threshold and exclude filter file.

## Continuous Integration

`.github/workflows/ci.yml` runs on every pull request, on every push to `main`, and on demand (`workflow_dispatch`). It has four checks, shown on a pull request under these exact names:

| Check name | What it runs | Fails when |
|---|---|---|
| `Backend verify` | Java 17 check against `pom.xml`, Docker check, `./mvnw -B -ntp verify` in `backend/`, Testcontainers-not-skipped check | a test fails, JaCoCo line or branch coverage is below the `pom.xml` thresholds, Checkstyle or SpotBugs reports a problem, `JAVA_VERSION` in `ci.yml` differs from `java.version` in `pom.xml`, or a `*PostgresTest` was skipped |
| `Frontend lint, test, build` | Node 22: `npm ci`, `npm run lint`, `npm run test:coverage`, `npm run build` in `frontend/` | an ESLint warning or error, a failing test, coverage below `COVERAGE_THRESHOLDS` in `vitest.config.ts`, or a TypeScript or Vite build error |
| `Docker build (backend)` | `docker build ./backend` (build only, nothing is pushed) | the Dockerfile cannot build from a clean checkout |
| `Docker build (frontend)` | `docker build ./frontend` (build only, nothing is pushed) | the Dockerfile cannot build from a clean checkout |

Playwright end-to-end tests (`frontend/e2e/`) are not part of CI: they need the whole Docker Compose stack and Keycloak.

**Artifacts** (Actions run page, "Artifacts" section, kept 14 days): `jacoco-report` and `frontend-coverage` (always uploaded, open `index.html` inside); `surefire-reports` (only when the backend job fails: test reports plus `checkstyle-result.xml` and `spotbugsXml.xml`).

**Testcontainers on GitHub:** `ubuntu-latest` runners have Docker installed and running, so the container tests pull `postgres:16-alpine`, `redis:7-alpine` and `apache/kafka:4.1.1` and run normally. The skip check looks at the `*PostgresTest` reports. Because `@Testcontainers(disabledWithoutDocker = true)` would turn a missing Docker into a silent skip, the backend job fails if Docker is missing or if any `*PostgresTest` report shows zero tests or skipped tests. An occasional `toomanyrequests` error while pulling the image is Docker Hub's anonymous rate limit; re-run the job.

**Run the same checks locally** (from the repository root):

```bash
cd backend && ./mvnw -B -ntp verify
cd frontend && npm ci && npm run lint && npm run test:coverage && npm run build
docker build ./backend && docker build ./frontend
```

**Branch protection for `main`** (Settings, Branches, Add branch protection rule, branch name pattern `main`):

1. Tick *Require a pull request before merging*. While there is a single maintainer keep *Required approvals* at 0 (GitHub does not let you approve your own pull request); raise it to 1 when a second contributor joins. Also tick *Dismiss stale pull request approvals when new commits are pushed* and *Require conversation resolution before merging*.
2. Tick *Require status checks to pass before merging* and *Require branches to be up to date before merging*, then add all four checks by name: `Backend verify`, `Frontend lint, test, build`, `Docker build (backend)`, `Docker build (frontend)`. A check only appears in the search box after it has run at least once in the last 7 days, so open a pull request and let CI finish first.
3. Tick *Do not allow bypassing the above settings* so that nobody, administrators included, can push straight to `main`.
4. Leave *Allow force pushes* and *Allow deletions* unticked. Optionally tick *Require linear history* and merge with squash.

Renaming a job's `name:` in `ci.yml` or adding `paths:` filters to the workflow breaks these required checks (they stay "Expected" forever), so change the rule together with the workflow. Branch protection needs a public repository or a paid plan.

## Common Commands

### Stop Services

```bash
# Stop all containers (keeps data)
docker compose down

# Stop all containers and remove volumes (full cleanup, deletes database data)
docker compose down -v
```

### View Running Containers

```bash
# List running containers
docker ps

# List all containers (including stopped)
docker ps -a
```

### Port Conflicts

This project uses ports 3000 (frontend), 8080 (backend), 8081 (Keycloak), 5432 (Postgres), 6379 (Redis), and 29092 (Kafka, this computer only). Optional monitoring uses 9090 and 3001. If you get a "port already in use" error:

Mac/Linux:

```bash
# Check what's using a port, e.g. 5432
lsof -i :5432

# Kill the process using the port
lsof -ti :5432 | xargs kill -9
```

Windows PowerShell:

```powershell
# Check what's using a port, e.g. 5432
netstat -ano | findstr :5432

# Kill the process using the port (PID from the previous command)
taskkill /PID <pid> /F
```

### Database Management

```bash
# Access PostgreSQL shell
docker exec -it careplan-postgres psql -U careplan_user -d careplan

# View logs
docker compose logs -f postgres   # Database logs
docker compose logs -f backend    # Backend logs
docker compose logs -f frontend   # Frontend logs
docker compose logs -f kafka      # Kafka logs

# Restart a specific service
docker compose restart backend
```

Neither the database log (`log_error_verbosity=terse` on the `postgres` service) nor the backend log (`logServerErrorDetail=false`) contains PostgreSQL's error `DETAIL`, which repeats the values of a rejected row; the error message and the constraint name remain. The database log still records the text of a failed statement, so do not type real patient values into SQL by hand.

## Environment Variables

See the root `.env.example` for authentication, database and monitoring overrides, and `backend/.env.example` for optional LLM/host-run settings. Root Compose sets the internal datasource, Redis, Kafka and JWKS addresses explicitly; the browser-facing issuer remains the public Keycloak URL.

| Variable | Description |
|----------|-------------|
| LLM_MOCK_ENABLED | `true` (default) uses a local mock instead of calling a real LLM |
| LLM_PROVIDER | `openai` or `claude`; ignored while mocked |
| LLM_API_KEY | OpenAI API key |
| LLM_OPENAI_MODEL | OpenAI model name (default `gpt-3.5-turbo`) |
| CLAUDE_API_KEY | Anthropic API key (only needed when `LLM_PROVIDER=claude`) |
| CLAUDE_API_URL | Claude API URL override |
| CLAUDE_MODEL | Claude model name (default `claude-3-5-sonnet-latest`) |
| DB_USERNAME / DB_PASSWORD | Postgres credentials for non-Docker local runs |
| SPRING_REDIS_HOST / SPRING_REDIS_PORT | Redis connection for non-Docker local runs |
| CAREPLAN_QUEUE_TYPE | `redis` (default) or `kafka`. With Compose set it in the shell or the root `.env`; a value in `backend/.env` is overridden |
| KAFKA_BOOTSTRAP_SERVERS | Kafka address for non-Docker local runs (default `localhost:29092`); Compose sets `kafka:9092` |
| CAREPLAN_KAFKA_PARTITIONS / CAREPLAN_KAFKA_REPLICATION_FACTOR | Topic layout (defaults 3 and 1); `backend/.env` |
| LLM_REQUEST_TIMEOUT | Timeout of one LLM request (default `60s`); `backend/.env`. Above about 90 s see "Known limits" below |

## Architecture

Redis mode (default):

```
┌─────────────┐     ┌─────────────┐     ┌─────────────┐
│   Frontend  │────▶│ Spring Boot │────▶│ PostgreSQL  │
│   (React)   │     │  REST API   │     │             │
└─────────────┘     └──────┬──────┘     └──────▲──────┘
                            │                   │
                            │ queue carePlanId  │ read order /
                            ▼                   │ write care plan
                     ┌─────────────┐     ┌──────┴──────┐     ┌─────────────┐
                     │    Redis    │────▶│  CarePlan   │◀───▶│     LLM     │
                     │   (Queue)   │     │   Worker    │     │  (OpenAI /  │
                     └─────────────┘     │ (scheduled) │     │ Claude/Mock)│
                                         └─────────────┘     └─────────────┘
```

Kafka mode (`CAREPLAN_QUEUE_TYPE=kafka`):

```
 REST API ──one transaction──▶ PostgreSQL: order + care plan + outbox_event row
                                     │  after commit
                                     ▼
                               OutboxRelay ──▶ Kafka: careplan.requested ──▶ Consumer ◀──▶ LLM
                                                       │                       │
                                          given up ────┘                       ▼
                                     careplan.requested.dlt       PostgreSQL: claim, then result
```

**Data flow in Redis mode:**
1. Spring Boot API saves the order and care plan and pushes the CarePlan's id onto Redis from inside the same transaction, that is **before** it commits
2. `CarePlanWorker` picks it up almost immediately via an event listener fired after the enqueueing transaction commits; a `@Scheduled(fixedDelay = 30000)` poll is a 30-second backstop in case an event is ever missed (e.g. app restart with leftover queued ids)
3. The worker reads the order from PostgreSQL
4. The worker calls the configured LLM provider, with retry + exponential backoff on failure
5. The worker writes the generated care plan back to PostgreSQL

**Data flow in Kafka mode:**
1. The API saves the order, the care plan (`PENDING`) and an `outbox_event` row in one transaction; the message carries ids only
2. `OutboxRelay` sends the row to `careplan.requested` right after the commit (a 1-second poll is the backstop) and marks it sent when Kafka acknowledges
3. The consumer claims the plan (`PROCESSING`), reads the order and calls the LLM
4. It writes the result with its claim number and only then commits the offset

## Care plan queue: Redis and Kafka

Care plans are generated asynchronously. `careplan.queue.type` (environment variable `CAREPLAN_QUEUE_TYPE`) chooses how; exactly one of the two is active in an application.

| | `redis` (default) | `kafka` |
|---|---|---|
| Path | order → Redis list → `CarePlanWorker` → LLM → database | order → outbox table → `OutboxRelay` → Kafka topic `careplan.requested` → consumer → LLM → database |
| When the message is created | pushed inside the order's transaction, before it commits | written to the outbox **in** the order's transaction, sent after the commit |
| If the process dies while generating | the task is lost and the plan stays `PROCESSING` or `PENDING` | the uncommitted message is delivered again and the plan is taken over |

The AWS Lambda profile always uses SQS, whatever this setting says.

**How the Kafka mode works**

- The consumer **claims** a plan with one conditional `UPDATE` before generating it and writes the result only with the current claim number, so a duplicate message or a slow, overtaken consumer cannot overwrite a newer result.
- The offset is committed only after a message has been handled.
- An LLM failure (3 attempts) ends as `FAILED` and the message is done. A technical failure is retried after 1, 2, 4, 8 and 16 seconds; then the message goes to the dead-letter topic `careplan.requested.dlt` and the plan is marked `FAILED`.
- A sweeper re-requests a `PROCESSING` plan whose lease has run out and that no message will bring back.

### Run it locally

`docker compose up --build -d` starts everything, including a single-node Kafka (KRaft), in the default Redis mode.

To use the Kafka mode, set the variable in the root `.env` file (it then stays set), or in the shell that runs Compose (it is lost in a new shell, and the next `up` goes back to Redis):

```text
CAREPLAN_QUEUE_TYPE=kafka
```

```bash
docker compose up -d backend
```

A value in `backend/.env` has no effect here: `docker-compose.yml` sets the variable itself.

### Switching from Redis to Kafka

Nothing moves tasks from Redis to Kafka, so drain the old queue first.

1. **Stop new orders and regeneration** (including the intake APIs). There is no maintenance mode; for a local stack, `docker compose stop frontend` and do not call the API.
2. The Redis queue must be empty (`0`):

   ```bash
   docker exec careplan-redis redis-cli LLEN careplan:queue
   ```

3. No plan may be in the middle of being generated (no rows):

   ```bash
   docker exec careplan-postgres psql -U careplan_user -d careplan -c "SELECT id, order_id, started_at, (now() AT TIME ZONE 'UTC')::timestamp(0) AS now_utc FROM care_plans WHERE status = 'PROCESSING' AND started_at > (now() AT TIME ZONE 'UTC') - INTERVAL '10 minutes' ORDER BY started_at;"
   ```

   `started_at` is written by the application, which runs in UTC in this Compose stack; the query compares in UTC. A `PROCESSING` plan that is older than that, or has no `started_at` (the demo data contains one), is not being generated by anyone and does not need waiting for. For a backend run directly on a computer in another time zone, replace both `now() AT TIME ZONE 'UTC'` with that zone's local time.
4. Set `CAREPLAN_QUEUE_TYPE=kafka` and run `docker compose up -d backend`. Wait until `docker compose ps` shows the backend as `healthy` before checking anything; until then the consumer group does not exist yet (`GroupIdNotFoundException`).
5. `docker compose start frontend`, create a test order and watch it reach `COMPLETED`.

What happens at the switch:

- Every `PROCESSING` plan without a lease is picked up by the sweeper and generated, including the demo data's example.
- **If the Redis queue was not empty**, those plans stay `PENDING`: nothing reads the list in Kafka mode. Regenerating is refused for a `PENDING` plan, and entering the same order again on the same day is blocked as a duplicate. Find them with:

  ```bash
  docker exec careplan-postgres psql -U careplan_user -d careplan -c "SELECT id, order_id, created_at FROM care_plans WHERE status = 'PENDING' ORDER BY created_at;"
  ```

  What works: **switch back to `redis`**, let the worker process the ids that are still in the list, then switch again. This works only while the list still exists: the Redis container has no volume, so `docker compose down` discards it. Otherwise a pharmacist can **upload** the care plan by hand (allowed for a `PENDING` plan).

### Rolling back to Redis

1. **Stop new orders and regeneration**, as above.
2. Nothing left to send (`0`):

   ```bash
   docker exec careplan-postgres psql -U careplan_user -d careplan -c "SELECT count(*) FROM outbox_event WHERE sent_at IS NULL;"
   ```

3. Nothing left to consume (`LAG` is `0` on every partition):

   ```bash
   docker exec careplan-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group careplan-generator
   ```

4. No plan in the middle of being generated (the query of step 3 above).
5. Remove `CAREPLAN_QUEUE_TYPE` (from `.env`, or `Remove-Item Env:CAREPLAN_QUEUE_TYPE` / `unset CAREPLAN_QUEUE_TYPE`), then `docker compose up -d backend` and `docker compose start frontend`.

If it was not drained, the remaining plans wait: the Redis worker knows nothing about the outbox or Kafka. Switch back to `kafka` to finish them (Kafka keeps messages for 7 days).

### Dead-letter topic

A message ends up in `careplan.requested.dlt` when it cannot be read, when a technical failure outlasts the retries, or when a plan was claimed 3 times without finishing. Look at it with:

```bash
docker exec careplan-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic careplan.requested.dlt --from-beginning --timeout-ms 5000 --property print.key=true --property print.headers=true
```

The command stops after 5 seconds without a new message and then prints an `ERROR ... TimeoutException` line; that is how it ends, not a fault. The key is the care plan id. The headers name the original topic, partition, offset and the exception class; exception messages and stack traces are deliberately left out. The backend logs `Message sent to the dead-letter topic` for each one.

The affected plan is `FAILED` with "Generation could not be completed; please regenerate". **To process it again, a pharmacist clicks Regenerate.** Do not publish the old message again: a `FAILED` plan is skipped. A message that could not be read has no plan to repair.

### Why Kafka, and what it does not give you

The Redis queue takes a task off the list before it is done, so a process that dies mid-generation loses it (tests in the repository demonstrate this), and it pushes before the database commit. The Kafka mode fixes both with a transactional outbox, acknowledgement after processing and a claim with a lease. To be plain about it: **a single pharmacy's volume does not need Kafka.** The reasons are reliability and learning, and most of the reliability comes from the **outbox and the claim**, not from Kafka itself; Redis Streams could also redeliver.

Known limits:

- **At least once.** The same plan can be sent to the LLM more than once (after a crash or a failed write): at most 3 claims per request, so up to about 9 LLM attempts. Only one result is stored.
- Local Kafka is **one broker with one replica**: no failover, no authentication, no TLS (the host port is bound to `127.0.0.1`).
- The **Redis mode, still the default, keeps its task-loss defect.**
- Consumer crashes are **simulated in tests** (an `Error` that stops the listener without committing); no process was killed. The recovery times that follow from the settings (about 45 seconds for a redelivery, about 7 minutes through the sweeper) were not measured.
- While the LLM is down, plans in a partition wait in line, each for up to about 186 seconds before `FAILED`.
- Raising `LLM_REQUEST_TIMEOUT` above about 90 seconds breaks the relation with the consumer's 5-minute poll interval; nothing checks this at startup.
- **Not built:** result events (completed/failed topics), Kafka metrics, Grafana panels for Kafka, and alerts on consumer lag or dead letters.

## Workflow

1. Medical assistant fills out the web form with patient/order data
   after signing in through Keycloak with Authorization Code + PKCE.
2. Frontend validates input (MRN 6 digits, NPI 10 digits, etc.)
3. API checks for duplicate patients, providers, and orders
   - If warning → user can acknowledge (`confirm=true`) and continue
   - If error → user must fix the issue
4. Order is saved to the database and a CarePlan is queued
5. The Redis worker (default) or the Kafka consumer picks up the job asynchronously
6. It calls the LLM to generate the care plan
7. Care plan is saved to the database
8. Frontend polls `GET /api/v1/orders/{id}/status` and renders the result once `COMPLETED`
9. Employees can download the care plan; pharmacists can additionally regenerate/replace it

## Project Structure

```text
backend/src/main/java/com/page24/backend
├── controller/      # REST controllers: HTTP request/response boundary
├── service/         # Business logic, queueing, workers, Kafka consumer, LLM calls
├── outbox/          # Transactional outbox: table access, sender, clean-up (Kafka mode)
├── repository/      # Spring Data JPA repositories
├── entity/          # JPA entities
├── dto/             # Request/response DTOs and mappers
├── exception/       # Unified API error handling
├── intake/          # Multi-source intake adapters
├── validation/      # Shared validators (NPI, MRN, ICD-10)
├── aws/lambda/      # AWS Lambda / SQS practice code
├── security/        # Spring Security config, Keycloak role mapping, audit trail
├── batch/           # Spring Batch: the bulk order import job, its restart and file clean-up
└── config/          # Web, Redis, Kafka and async configuration

backend/src/main/resources/db/migration/   # Flyway migrations (V2 Spring Batch, V4 outbox, V5 claim columns,
                                           # V6 care plan versions, V10 order imports)

frontend/src
├── components/      # Form, modal, and UI components
├── pages/           # Route-level pages (new order, order list, order detail)
├── hooks/           # React Query hooks and other shared hooks
├── services/        # API client
├── types/           # Shared TypeScript types
└── utils/           # Formatting/validation helpers

infra/               # Terraform practice stacks (Lambda + API Gateway, RDS, S3, SQS)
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

## Authenticated monitoring setup

Use the root stack and its monitoring overlay. The old `backend/docker-compose.yml` remains a legacy training file: it does not include Keycloak or the new monitoring credential mounts and is outside this delivery's supported startup path. Do not run both stacks together.

From the repository root:

```bash
docker compose -f docker-compose.yml -f docker-compose.monitoring.yml up --build -d
```

Available URLs:

- Backend API: http://localhost:8080/api/v1/orders
- Actuator health: http://localhost:8080/actuator/health
- Prometheus: http://localhost:9090
- Grafana: http://localhost:3001

Prometheus receives `METRICS_USER` and `METRICS_PASSWORD` as mounted configuration files generated from Compose environment values. These credentials grant access only to `/actuator/prometheus`, not to business APIs. Missing/wrong credentials return 401. Basic health is public and hides details; other management endpoints are denied. Grafana still uses its local image defaults on an empty volume; provision production credentials/dashboard access separately.

## Observability

### Services

| Service | URL | Purpose |
|---------|-----|---------|
| Prometheus | http://localhost:9090 | Metrics storage & queries |
| Grafana | http://localhost:3001 | Dashboards & visualization (local default admin/admin; no pre-built dashboard — add Prometheus as a data source and build panels) |

Spring Boot Actuator exposes Micrometer's default metrics at:

```text
http://localhost:8080/actuator/prometheus
```

There is no custom business-metric layer yet (e.g. per-order or per-care-plan counters) — only Spring Boot/Micrometer's default HTTP and JVM instrumentation. No Kafka metrics, Grafana panel or alert on consumer lag or dead letters has been set up.

### Prometheus Queries (PromQL)

```promql
# HTTP request rate by URI
sum(rate(http_server_requests_seconds_count[1m])) by (uri)

# p95 HTTP request latency
histogram_quantile(0.95, rate(http_server_requests_seconds_bucket[5m]))

# JVM heap memory used
jvm_memory_used_bytes{area="heap"}
```

Prometheus scrape configuration: `backend/src/main/resources/prometheus/prometheus.yml`

