# ChronoPulse

Distributed workflow scheduler with AI-assisted failure analysis.

Services register workflows (a set of steps and the order they run in). ChronoPulse runs them on a schedule, on demand or at a booked time. It calls each step over HTTP with a signed request, retries failures with backoff and recovers steps from crashed workers. Every event goes to Kafka, where a stream processor keeps per-step metrics and raises alerts, and an AI engine groups the alerts into incidents and writes a root-cause report.

## Projects

Each folder is a standalone project with its own build; there is no parent project.

| Folder | What it is |
| :--- | :--- |
| **libs/** | **Libraries that other projects use** |
| `libs/chronopulse-api` | Shared jar: the wire contract (DTOs, enums). No dependencies. |
| `libs/chronopulse-spring-boot-starter` | Client SDK jar for Spring Boot services: `@ChronoTask`, auto-registration, signed execute endpoint. |
| `libs/chronopulse-python` | Python client package (`chronopulse-client`, imported as `chronopulse_client`): `@chrono.task` steps, auto-registration and a signed execute endpoint for FastAPI. The Python counterpart of the starter. |
| **services/** | **What runs on the ChronoPulse server; each has a Dockerfile** |
| `services/chronopulse-server` | Control plane and execution engine (Spring Boot, port 8080). |
| `services/telemetry-stream-processor` | Consumes the event stream, keeps per-step metrics, raises alerts (Spring Boot, port 8082). |
| `services/ai-rca-engine` | Groups alerts into incidents and writes a root-cause report with Claude (Python, FastAPI, port 8000). |
| `services/chronopulse-ui` | Web UI over the three backends: workflows and schedules, live run graphs, alerts and incidents, step metrics (React, Vite, port 5173 in development). |

## What you need

- Java 21 (the Maven wrapper in each Java project downloads Maven itself)
- [uv](https://docs.astral.sh/uv/) for the Python projects
- Node 22 or newer for the UI (`services/chronopulse-ui/.nvmrc` pins 24)
- Docker, for Postgres and Kafka and for the tests (they use Testcontainers)

## Build and test

Install the shared jar and the starter into `~/.m2` first, because the Java services compile against them:

```bash
(cd libs/chronopulse-api && ./mvnw install)
(cd libs/chronopulse-spring-boot-starter && ./mvnw install)
(cd services/chronopulse-server && ./mvnw verify)
(cd services/telemetry-stream-processor && ./mvnw verify)
(cd libs/chronopulse-python && uv run pytest)
(cd services/ai-rca-engine && uv run pytest)
(cd services/chronopulse-ui && npm ci && npx vitest run && npm run build)
```

After changing anything in `libs/chronopulse-api`, run `./mvnw install` there again before building a service, or the service compiles against the old jar in `~/.m2`.

## Run it locally

Start Postgres on port 5433 and Kafka on port 9092, which are the addresses the services use by default:

```bash
docker run -d --name chronopulse-postgres -p 5433:5432 \
  -e POSTGRES_DB=chronopulse -e POSTGRES_USER=chronopulse -e POSTGRES_PASSWORD=chronopulse \
  postgres:16-alpine
docker run -d --name chronopulse-kafka -p 9092:9092 apache/kafka:4.2.2

# Once Postgres is up (a few seconds), create the stream processor's database:
docker exec chronopulse-postgres psql -U chronopulse -c 'CREATE DATABASE chronopulse_telemetry'
```

Then start the services, each in its own terminal:

```bash
(cd services/chronopulse-server && ./mvnw spring-boot:run)            # applies its database migrations on startup
(cd services/telemetry-stream-processor && ./mvnw spring-boot:run)
(cd services/ai-rca-engine && uv run uvicorn app.main:app --port 8000)
(cd services/chronopulse-ui && npm run dev)                           # open http://localhost:5173
```

Check that they are up:

```bash
curl -s localhost:8080/actuator/health
curl -s localhost:8082/actuator/health
curl -s localhost:8000/healthz
```

The UI shows any backend that is not running as unreachable.

Settings come from environment variables; the defaults suit the local setup above. The ones you are most likely to change:

| Service | Variable | Default |
| :--- | :--- | :--- |
| server | `CHRONOPULSE_DB_URL`, `CHRONOPULSE_DB_USER`, `CHRONOPULSE_DB_PASSWORD` | `jdbc:postgresql://localhost:5433/chronopulse`, `chronopulse`, `chronopulse` |
| server | `CHRONOPULSE_HMAC_SECRET`, the secret steps are signed with | `local-dev-secret`; set your own anywhere but your laptop |
| stream processor | `TELEMETRY_DB_URL`, `TELEMETRY_DB_USER`, `TELEMETRY_DB_PASSWORD` | `jdbc:postgresql://localhost:5433/chronopulse_telemetry`, `chronopulse`, `chronopulse` |
| both Java services | `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` |
| RCA engine | `RCA_` followed by a setting name, for example `RCA_KAFKA_BOOTSTRAP_SERVERS` | see `services/ai-rca-engine/app/config.py` |

## Use it from your own service

No workflows exist until a service registers some.

- **Java (Spring Boot):** add `chronopulse-spring-boot-starter` as a dependency and put `@ChronoTask` on your step methods. The starter registers the workflows when your service starts and serves the signed endpoint the server calls.
- **Python (FastAPI):** add `chronopulse-client` and put `@chrono.task` on your step functions; the client does the same.

Both clients need the server's address, an address the server can call your service back on, and the same HMAC secret as the server.

Once a workflow is registered, you can run it and check on it:

```bash
curl -s -X POST localhost:8080/api/v1/workflows/<workflow>/trigger -H 'content-type: application/json' -d '{"input":{}}'
curl -s -X POST localhost:8080/api/v1/workflows/<workflow>/trigger -H 'content-type: application/json' -d '{"delay":"PT10M"}'   # book a run for later
curl -s localhost:8080/api/v1/runs/<runId>
curl -s -X POST localhost:8080/api/v1/runs/<runId>/cancel
```

## Root-cause analysis

The RCA engine needs an Anthropic API key to write reports. Without one, it still groups alerts into incidents and marks the analysis SKIPPED.

```bash
export ANTHROPIC_API_KEY=...                          # never commit it
curl -s localhost:8000/incidents
curl -s localhost:8000/incidents/<id>/prompt          # exactly what would be sent to Claude
curl -s -X POST localhost:8000/incidents/<id>/rca     # (re)run the analysis
```
