# ChronoPulse

Distributed workflow scheduler with AI-assisted failure analysis.

- Spec: [chronopulse_system_design_document_hld_lld.md](chronopulse_system_design_document_hld_lld.md)
- Build plan and progress: [PLAN.md](PLAN.md), detail per phase in [plan/](plan/)
- Knowledge notes for newcomers, on the shared jar and the starter SDK: [docs/shared-jar-and-starter/](docs/shared-jar-and-starter/00-README.md)
- Knowledge notes for newcomers, on every service (server, demo and registration, stream processor, AI RCA engine, UI, Python client): [docs/services/](docs/services/00-README.md)

## Three ways in

| You want to | Start with |
| :--- | :--- |
| Run ChronoPulse on a server for other teams | [deploy/README.md](deploy/README.md): every service in Docker, one command |
| Use ChronoPulse from your own Java or Python service | [docs/services/13](docs/services/13-using-chronopulse-in-your-project.md) |
| Change ChronoPulse itself | "Develop" below, and [docs/services/09](docs/services/09-running-and-troubleshooting.md) |

## Projects

Grouped by role. Each folder is a standalone project with its own build; there is no parent project.

| Folder | What it is |
| :--- | :--- |
| **libs/** | **Libraries other projects use; published to JFrog Artifactory by `publish.sh`** |
| `libs/chronopulse-api` | Shared jar: the wire contract (DTOs, enums). No dependencies. |
| `libs/chronopulse-spring-boot-starter` | Client SDK jar: `@ChronoTask`, auto-registration, signed execute endpoint. |
| `libs/chronopulse-python` | Python client package (`chronopulse-client`, imported as `chronopulse_client`): `@chrono.task` steps, auto-registration and a signed execute endpoint for FastAPI. The Python counterpart of the starter. |
| **services/** | **What runs on the ChronoPulse server; each has a Dockerfile** |
| `services/chronopulse-server` | Control plane and execution engine (Spring Boot, port 8080). |
| `services/telemetry-stream-processor` | Consumes the event stream, keeps per-step metrics, raises alerts (Spring Boot, port 8082). |
| `services/ai-rca-engine` | Groups alerts into incidents and writes a root-cause report with Claude (Python, FastAPI, port 8000). |
| `services/chronopulse-ui` | Web UI over the three backends: workflows and schedules, live run graphs, alerts and incidents, step metrics (React, Vite, port 5173 in development). |
| **examples/** | **Sample client services, to learn from and to check a deployment end to end** |
| `examples/demo-service` | Built on the starter: `demo-etl`, `demo-failing`, `demo-slow`, `demo-kafka` (Spring Boot, port 8081). |
| `examples/demo-python-service` | Built on the Python client: the `py-report` workflow (FastAPI, port 8083). |
| **deploy/** | **Docker Compose setup for a server, with its operator guide** |
| **infra/**, `docker-compose.yml` | Postgres, Kafka, Prometheus and Grafana for development on your machine |
| `build.sh`, `publish.sh` | Build and test everything; publish the libraries |

## Develop

```bash
./build.sh                                            # install the api jar and starter, build and test everything
docker compose up -d                                  # Postgres :5433, Kafka :9092, Prometheus :9090, Grafana :3000
(cd services/chronopulse-server && ./mvnw spring-boot:run)     # applies Flyway migrations on startup
curl -s localhost:8080/actuator/health
(cd examples/demo-service && ./mvnw spring-boot:run)           # registers demo-etl, demo-failing, demo-slow, demo-kafka
(cd services/telemetry-stream-processor && ./mvnw spring-boot:run)
curl -s -X POST localhost:8080/api/v1/workflows/demo-etl/trigger -H 'content-type: application/json' -d '{"input":{"records":4}}'
curl -s localhost:8080/api/v1/runs/<runId>
docker exec -it chronopulse-postgres psql -U chronopulse -c 'select version, description, success from flyway_schema_history'
```

Book a run for later, cancel a run, and run the Python demo:

```bash
curl -s -X POST localhost:8080/api/v1/workflows/demo-etl/trigger -H 'content-type: application/json' -d '{"delay":"PT10M"}'
curl -s -X POST localhost:8080/api/v1/workflows/demo-etl/trigger -H 'content-type: application/json' -d '{"runAt":"2026-12-18T09:30:00Z"}'
curl -s -X POST localhost:8080/api/v1/runs/<runId>/cancel
(cd examples/demo-python-service && uv run uvicorn app.main:app --port 8083)   # registers py-report
```

More request samples are in [plan/samples/](plan/samples/).

Watch the event stream and the alerts:

```bash
docker exec chronopulse-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic job.telemetry.events --from-beginning --property print.key=true
curl -s 'localhost:8082/api/v1/metrics/demo-failing/fail_always?minutes=60'
curl -s 'localhost:8082/api/v1/alerts?limit=5'
```

Root-cause analysis (needs an Anthropic API key; without one, incidents are still grouped and the analysis is marked SKIPPED):

```bash
export ANTHROPIC_API_KEY=...                          # never commit it
(cd services/ai-rca-engine && uv run uvicorn app.main:app --port 8000)
curl -s localhost:8000/incidents
curl -s localhost:8000/incidents/<id>/prompt          # exactly what would be sent to Claude
curl -s -X POST localhost:8000/incidents/<id>/rca     # (re)run the analysis
```

Or in Docker: `docker compose --profile apps up -d --build ai-rca-engine`.

Web UI (needs Node 22+; `.nvmrc` pins 24). Start the backends first; any that are missing are shown as unreachable:

```bash
(cd services/chronopulse-ui && nvm use && npm ci && npm run dev)   # open http://localhost:5173
```

What each screen shows: [docs/services/11-the-ui.md](docs/services/11-the-ui.md). `./build.sh --skip-ui` leaves it out of the build.

If your Postgres volume predates the stream processor, create its database once:

```bash
docker exec chronopulse-postgres psql -U chronopulse -c 'CREATE DATABASE chronopulse_telemetry'
```

After changing anything in `chronopulse-api`, run `./build.sh` (or `./mvnw install` inside `libs/chronopulse-api`) before building the server, or the server compiles against the stale jar in `~/.m2`.

## Publish the libraries

```bash
export JFROG_MAVEN_URL=... JFROG_PYPI_URL=... JFROG_USER=... JFROG_TOKEN=...   # never write these into a file here
./publish.sh --check        # versions equal and not SNAPSHOT, settings present
./publish.sh                # tests, then upload the two jars and the Python package
```

Details: [docs/services/13, section 13.8](docs/services/13-using-chronopulse-in-your-project.md).

## Deploy

```bash
cd deploy && cp .env.example .env    # fill in the three required settings
docker compose up -d --build         # API on :8080, UI on :8088
```

Everything else (settings, backups, upgrades, two server instances, monitoring): [deploy/README.md](deploy/README.md).
