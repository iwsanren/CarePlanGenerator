# API guide

Back to the [README](../README.md).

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

When an existing database is upgraded, the content each care plan holds at that moment becomes version 1; earlier contents were overwritten and cannot be recovered.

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
- In Redis queue mode the known loss of a task when the worker dies applies to imported orders too (see [Care plan queue](OPERATIONS.md#care-plan-queue-redis-and-kafka)).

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
