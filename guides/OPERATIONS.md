# Operations guide

Back to the [README](../README.md).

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
| `Docker build (frontend)` | `docker build ./frontend`, then for the [production-style stack](DEPLOYMENT.md#production-style-deployment): `ci/check-prod-compose.sh`, the web image from `frontend/Dockerfile.prod`, the Keycloak image from `keycloak/Dockerfile.prod` and `caddy validate` (build and check only, nothing is started or pushed) | a Dockerfile cannot build from a clean checkout, the production compose file breaks one of its rules, or the Caddy configuration is invalid |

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

## Jenkins (local)

The `Jenkinsfile` runs the same checks as `.github/workflows/ci.yml` on a Jenkins that lives on your own computer. GitHub Actions stays the required check for pull requests; Jenkins is the self-hosted counterpart (and the place where a deployment stage can be added later). Everything under `jenkins/` is generic: it knows nothing about this project, so another project only needs its own `Jenkinsfile`.

| File | What it is |
|---|---|
| `jenkins/Dockerfile` | Jenkins LTS (Java 21) plus JDK 17, Node 22, the `docker` CLI with buildx and compose, copied from official images |
| `jenkins/plugins.txt` | The plugins, every one pinned to an exact version |
| `jenkins/docker-compose.yml` | Runs it: UI on `127.0.0.1:8090`, data in the `jenkins_home` volume, Docker socket mounted |
| `Jenkinsfile` | The pipeline (stages below) |
| `ci/check-java-version.sh`, `ci/check-testcontainers-ran.sh` | The two checks that GitHub Actions and the Jenkinsfile share; both call them with `bash` |
| `.gitattributes` | Forces LF in these files; with `core.autocrlf=true` on Windows a CRLF would break them inside Linux containers |

### Start it

From the repository root:

```bash
docker compose -f jenkins/docker-compose.yml up -d --build
```

Open <http://localhost:8090> (change the port with `JENKINS_PORT`). Nothing in the repository holds a password or a token; the first account is created in the browser.

First start:

1. Read the one-time unlock password **in your own terminal** and paste it into the browser only (never into a chat, an issue or a screenshot): `docker exec jenkins cat /var/jenkins_home/secrets/initialAdminPassword`
2. Choose *Select plugins to install* and untick everything: the image already contains what the pipeline needs. The suggested set would only add more plugins from the internet and may move pinned versions.
3. Create your admin account and keep the Jenkins URL `http://localhost:8090/`.

Stop it with `docker compose -f jenkins/docker-compose.yml stop`. `down` removes the container but keeps the `jenkins_home` volume; `down -v` deletes the volume too (your account, credentials and build history).

### Security: the Docker socket is a master key

The compose file mounts `/var/run/docker.sock`, so Testcontainers and `docker build` inside Jenkins use the Docker engine of this computer. Whoever can run a build in this Jenkins therefore controls that engine: every container and volume on it (including other projects' databases), privileged containers, and bind mounts of your drives. Consequences:

- The UI is published on `127.0.0.1` only, and the setup wizard (no anonymous access) stays on. Do not expose port 8090 to the network or through a tunnel.
- **This repository is public. Never let Jenkins build pull requests from forks.** A stranger's pull request would run their code with the power above. The branch source below discovers branches and pull requests from this repository only.
- Do not build repositories you do not trust. Stop Jenkins when you are not using it.
- Never run `docker system prune` to free space: the same engine holds your other projects. The pipeline removes only the two image tags it created.

### Connect it to GitHub

Jenkins on a laptop cannot receive GitHub webhooks, so it **polls**: a multibranch pipeline asks GitHub for branches and pull requests every few minutes and builds the ones that changed.

**1. Create a token (you do this, in GitHub; the token never goes into this repository or any chat).** Settings, Developer settings, Personal access tokens, *Fine-grained tokens*, Generate new token:

- Repository access: *Only select repositories*, this repository.
- Repository permissions: **Contents: Read-only**, **Pull requests: Read-only**, **Metadata: Read-only** (selected automatically). Nothing else.
- Set an expiry (for example 90 days) and revoke the token when you stop using Jenkins.
- Optional: *Commit statuses: Read and write* lets Jenkins show its result on a pull request. Do not make that status a required check: Jenkins is offline whenever the computer is.

If a scan fails with `403 Resource not accessible by personal access token`, the log names what is missing; add only that permission.

**2. Store it in Jenkins.** Manage Jenkins, Credentials, System, Global credentials, Add Credentials: kind *Username with password*, username = your GitHub user name, password = the token, **ID = `github-repo-read`**.

Credential IDs follow one pattern, `<service>-<purpose>` in lower case, and pipelines refer to a secret only by its ID:

| ID | Holds | Used by |
|---|---|---|
| `github-repo-read` | GitHub user name + fine-grained token with the read permissions above | the multibranch branch source below |

(Later credentials follow the same pattern, for example `aws-deploy`.) Jenkins stores the token encrypted in `jenkins_home` and masks credentials in build logs; the `Jenkinsfile` never prints one.

**3. Create the pipeline.** New Item, *Multibranch Pipeline*, then (labels vary slightly between plugin versions):

- Branch Sources, Add source, *GitHub*: Credentials `github-repo-read`, Repository HTTPS URL of this repository.
- Behaviours: *Discover branches* (all branches) and *Discover pull requests from origin* (merge with the target branch, which is what GitHub Actions builds). **Remove *Discover pull requests from forks* if it is listed.**
- Build Configuration: by Jenkinsfile, script path `Jenkinsfile`.
- Scan Multibranch Pipeline Triggers: *Periodically if not otherwise run*, interval 2 minutes. *Scan Now* starts a scan at once.

Branches without a `Jenkinsfile` are ignored, so old branches are not built.

**Why polling and not a tunnel.** A tunnel (ngrok, Cloudflare Tunnel, smee.io) gives instant builds, but it puts a Jenkins that controls your Docker engine on a public address (or sends GitHub payloads through a third party), needs a webhook secret, and the free tunnel URLs change. Polling needs only outbound requests, costs at most one scan interval of delay, and after a restart it simply builds the latest commit of every branch that changed meanwhile (intermediate commits are not built).

### What a build runs

Four groups, in this order, named like the GitHub checks. Each is wrapped in `catchError`: a failing group turns the build red but the next group still runs, like the four independent jobs in Actions.

| Stage | Steps |
|---|---|
| Checkout | clean workspace, `checkout scm` |
| Backend verify | JDK 17 matches `pom.xml`, Docker reachable, `./mvnw -B -ntp verify` (tests, JaCoCo thresholds, Checkstyle, SpotBugs), no `*PostgresTest` skipped |
| Frontend lint, test, build | `npm ci`, `npm run lint`, `npm run test:coverage` (thresholds from `vitest.config.ts`), `npm run build` |
| Docker build (backend), Docker build (frontend) | `docker build --pull`, nothing is pushed; the frontend group also checks the production compose file and builds the production web image. The tags are removed at the end |
| Deploy | only with the `DEPLOY` parameter ticked (default off, and only if everything above passed). It is not implemented yet and fails with a clear message instead of pretending |

Archived on every build: the JUnit results (backend and frontend), the JaCoCo report (`backend/target/site/jacoco/index.html`), the frontend coverage (`frontend/coverage/`) and `timings.txt` (seconds per step, also printed at the end of the log). When a build is not green, the surefire reports, `checkstyle-result.xml` and `spotbugsXml.xml` are archived too. The build page shows each stage's duration (Stage View).

Example timings (seconds), one run on one machine, so only an order of magnitude: the GitHub Actions run of commit `0580c52` (jobs in parallel, so the wall time is the longest job) against the first Jenkins build on a Windows 11 PC with an empty cache:

| Stage | GitHub Actions | Jenkins, cold |
|---|---|---|
| Backend verify | 436 (Maven alone 410) | 565 |
| Frontend lint, test, build | 90 | 87 |
| Docker build (backend) | 67 | 124 |
| Docker build (frontend) | 67 | 58 |
| Whole run | 436 (parallel) | 842 (sequential) |

Both runs were green with the same test counts: 1351 backend tests (none skipped) and 935 frontend tests.

Differences from GitHub Actions: the groups run one after the other (Actions runs four jobs in parallel), the build uses the Jenkins image's tools instead of `setup-java` and `setup-node`, and caches (`~/.m2`, `~/.npm`) live in the `jenkins_home` volume, so the first build downloads everything and later ones are faster.

### Testcontainers inside Jenkins

The tests run inside the Jenkins container but start their PostgreSQL, Kafka and Redis containers on the host's Docker engine, next to Jenkins:

- `/var/run/docker.sock` is mounted (see the security note). On Docker Desktop the socket belongs to group `root` (gid 0) inside the container, so the compose file adds `group_add: ["0"]`; without it `docker ps` fails with permission denied. On another setup, set `DOCKER_SOCK_GID` to `stat -c %g /var/run/docker.sock`.
- `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`: inside Jenkins `localhost` is Jenkins itself, while the published ports of the test containers are on the Docker host, which Docker Desktop calls `host.docker.internal`.
- The tests do not bind-mount local directories into containers, so the usual "path differs inside and outside" problem does not arise.
- The two tests with a fixed host port (`OutboxKafkaPostgresTest` for Kafka, `CarePlanConsumerPostgresTest` for PostgreSQL; they stop and restart a container and need it back at the same address) work: the port is picked by the test and published on the host. If one ever fails with "port is already allocated", the picked port was in use on the host; re-run the build.
- Ryuk (Testcontainers' cleanup container) stays enabled, so test containers do not outlive a build.
- `@Testcontainers(disabledWithoutDocker = true)` would turn a missing Docker into skipped tests and a green build. The pipeline checks `docker info` first and then runs `ci/check-testcontainers-ran.sh` on the surefire reports, the same safeguard as in Actions.

### Resources and what to close first

Measured on a Windows 11 computer with 32 GB RAM and Docker Desktop's default limit (15.4 GiB for its VM), one cold build with an empty cache:

| | Value |
|---|---|
| Jenkins container (Jenkins, Maven, surefire, SpotBugs, Vitest), peak | 3.7 to 3.9 GiB in two builds, during the backend `verify`; the container is limited to 8 GB (`JENKINS_MEM_LIMIT`) |
| Test containers (PostgreSQL, Kafka) on top | a few hundred MiB at a time |
| Docker Desktop VM (`vmmemWSL`) | grew from 8 GB to 12 GB, mostly file cache |
| Free memory on Windows | fell to about 30 MB (first build) and 140 MB (second) at the lowest point, when the backend tests start, with a browser and other applications open |

Nothing failed, but there is little headroom. Before a build: **stop the application's compose stack** (`docker compose stop`; its ports do not clash with Jenkins, but its memory and the timing-sensitive tests do matter) and close heavy applications. If Windows still runs short, cap Docker Desktop's VM in `%UserProfile%\.wslconfig` (`[wsl2]`, `memory=10GB`, then `wsl --shutdown`), or lower `FRONTEND_TEST_WORKERS` in the `Jenkinsfile` further (below). Disk: a clean cache needs a few GB for Maven, npm and images.

`FRONTEND_TEST_WORKERS` in the `environment` block of the `Jenkinsfile` is passed to Vitest as `--maxWorkers` and is set to `4`. Without the limit Vitest starts one worker per CPU (22 on the test machine): the Jenkins container then peaked at 3.4 GiB during the frontend tests, with 4 workers at 2.0 GiB, and the step took 24 s instead of 22 s (one run each). It changes only how this pipeline starts Vitest, not the test configuration in the repository; set it to an empty string to get Vitest's default back. It does not lower the peak of the backend phase, which is the higher one.

### Check that a failure turns the pipeline red

Do this on a throwaway branch and open a pull request (this makes GitHub Actions and Jenkins fail the same way):

1. Insert `import java.util.List;` as the second line of `backend/src/main/java/com/page24/backend/validation/Icd10Codes.java` (an unused import, which Checkstyle rejects), commit and push the branch.
2. Within a scan interval Jenkins builds it: *Backend verify* turns red at the Checkstyle step (about eight minutes in, after the 1351 tests passed), the frontend and Docker stages still run and stay green, and the build is red. GitHub's `Backend verify` check is red as well.
3. Download `checkstyle-result.xml` from the build's artifacts, or read the console, to see the violation. Then close the pull request and delete the branch.

### Screenshots without secrets

Good pages: the pipeline's *Stage View*, the build page, the *Artifacts* list, the console log (it contains no token; it names the credential only by its ID). Do not capture: the unlock password page, the credential's *Update* form, GitHub's token page right after the token is created (the only time it is shown), or a terminal that ran `docker exec ... initialAdminPassword`. If a token ever appears anywhere, revoke it in GitHub and create a new one.

### Troubleshooting

| Symptom | Likely cause and fix |
|---|---|
| `permission denied ... docker.sock` in a build | The jenkins user is not in the socket's group; see `group_add` / `DOCKER_SOCK_GID` above |
| `Backend verify` fails at "check Docker is available" or `No *PostgresTest reports found` | Docker is not reachable from the build; check the socket mount and `docker exec jenkins docker ps` |
| Tests cannot connect to a container's port | `TESTCONTAINERS_HOST_OVERRIDE` missing or wrong for your Docker setup |
| "port is already allocated" in a fixed-port test | The port picked by the test was busy on the host; re-run |
| Scan fails with 401 or 403 | Token expired, wrong user name in the credential, or a missing read permission (the log says which) |
| Build is killed or the machine becomes very slow | Too little memory; see "Resources" |
| UI not reachable | Port 8090 is taken; set `JENKINS_PORT` |
| Many old images | Remove only what you know is yours (`docker image ls`); never prune globally |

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
