# Kestra RunPod plugin

## What and why

This single module provides Kestra components in `io.kestra.plugin.runpod`. Flows can manage RunPod GPU Pods, persistent network volumes, and serverless endpoints, submit jobs to existing queue based endpoints, and inspect or react to GPU capacity. It lets a workflow coordinate provisioning, workload submission, and cleanup of billable resources.

## Architecture

- `pods`: `Create`, `Get`, `List`, `Start`, `Stop`, `Delete`. `Create` can wait for `RUNNING`; a running Pod still needs a separate workload step.
- `volumes`: `Create`, `List`, `Delete` for network volumes. Volumes remain billable until deleted and have an API enforced deletion delay after creation.
- `endpoints`: `List`, `Get`, `Delete`, `Run`. `Run` uses RunPod's workload host and can submit without waiting or poll for a terminal result.
- `gpu`: `List` and `CapacityTrigger`. The trigger persists confirmed availability state in Kestra namespace KV storage so continued availability does not fire repeatedly.
- `models`: typed Pod, volume, endpoint, job, pagination, and GPU catalog responses.
- `AbstractRunPodTask`: task connection properties, HTTP client ownership, and nonblocking kill/stop cleanup handles for billable waits. `RunPodHttp` shares URL validation, bearer authentication, rendering, and HTTP error handling between tasks and the trigger. `RunPodPagination` handles cursor traversal and fetch modes; `RunPodWait` handles bounded waits and read-only GET retries. `ResourceId` validates and encodes path identifiers.

Resource management and catalog requests target `https://api.runpod.io/v2`; serverless job execution targets `https://api.runpod.ai/v2`. API keys are passed as bearer credentials and marked secret in plugin properties. Explicit JSON serialization uses `io.kestra.core.serializers.JacksonMapper`; list `STORE` outputs use Kestra's `FileSerde` and internal storage. Task configuration uses `Property<T>` and runtime rendering. `CapacityTrigger.interval` is a `Duration` because Kestra's `PollingTriggerInterface` requires `Duration getInterval()` in the supported versions.

## Repository map

| Path | Purpose |
| --- | --- |
| `src/main/java/io/kestra/plugin/runpod/` | Tasks, trigger, shared HTTP code, models, and package annotations. |
| `src/test/java/io/kestra/plugin/runpod/` | JUnit, Kestra context, and WireMock tests. |
| `src/main/resources/metadata/` | Plugin and subgroup metadata. |
| `src/main/resources/icons/` | Plugin and subgroup SVG icons. |
| `build.gradle`, `gradle.properties`, `settings.gradle` | Java 21 build, Kestra dependency baseline, and Gradle settings. |
| `.github/workflows/` | CI, release, and security workflows. |
| `Dockerfile`, `docker-compose.yml` | Development Kestra container mounting `build/libs/` as plugins. |
| `README.md` | User facing components, YAML flows, and local development instructions. |

## Local development rules

- The target baseline is Kestra 1.3.x (`gradle.properties` currently uses 1.3.39); check compatibility with 2.0.x without raising the minimum version by default.
- Verify RunPod paths, fields, statuses, scopes, and failure behavior against the [API v2 specification](https://docs.runpod.io/api-reference-v2/openapi.json) and the [assigned issue](https://github.com/kestra-io/plugin-runpod/issues/2). Do not infer live capacity from the existence of a GPU catalog entry.
- Use Kestra's HTTP client, `Property<T>` for task settings, runtime rendering, secret annotations for credentials, Kestra serializers, and `runContext.logger()`. Keep complete examples and schemas aligned with the implemented code.
- Do not make live RunPod resource or workload API calls during development. Tests use WireMock HTTPS with a test-only localhost certificate and JVM truststore; they require no paid account. Distinguish fixture verified behavior from live provider behavior.
- Do not blindly retry resource creation or job submission after an uncertain response; a remote billable resource may already exist. Preserve resource IDs in errors when cleanup cannot be confirmed.
- List tasks fetch cursor pages internally. `limit` is page size; `fetchType` selects `FETCH`, `FETCH_ONE`, `STORE`, or `NONE` with `rows`, `row`, `size`, and `uri` outputs as applicable.
- CapacityTrigger fires on the first confirmed available check and again after a confirmed `NONE` to available transition. API failures leave state unchanged. The KV state write and scheduler execution are not atomic, so do not claim exactly once delivery.
- Run `./gradlew build --offline` for the baseline build, tests, and plugin documentation lint. The Dockerfile uses `kestra/kestra:latest`; local Compose inspection alone does not establish 1.3.x or 2.0.x compatibility.

## References

- [Kestra plugin developer guide](https://kestra.io/docs/plugin-developer-guide)
- [Kestra contribution guidelines](https://kestra.io/docs/plugin-developer-guide/contribution-guidelines)
- [RunPod API v2](https://docs.runpod.io/api-reference-v2)
- [RunPod plugin issue](https://github.com/kestra-io/plugin-runpod/issues/2)
