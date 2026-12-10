<p align="center">
  <a href="https://www.kestra.io">
    <img src="https://kestra.io/banner.png"  alt="Kestra workflow orchestrator" />
  </a>
</p>

<h1 align="center" style="border-bottom: none">
    Event-Driven Declarative Orchestrator
</h1>

<div align="center">
 <a href="https://github.com/kestra-io/kestra/releases"><img src="https://img.shields.io/github/tag-pre/kestra-io/kestra.svg?color=blueviolet" alt="Last Version" /></a>
  <a href="https://github.com/kestra-io/kestra/blob/develop/LICENSE"><img src="https://img.shields.io/github/license/kestra-io/kestra?color=blueviolet" alt="License" /></a>
  <a href="https://github.com/kestra-io/kestra/stargazers"><img src="https://img.shields.io/github/stars/kestra-io/kestra?color=blueviolet&logo=github" alt="Github star" /></a> <br>
<a href="https://kestra.io"><img src="https://img.shields.io/badge/Website-kestra.io-192A4E?color=blueviolet" alt="Kestra infinitely scalable orchestration and scheduling platform"></a>
<a href="https://kestra.io/slack"><img src="https://img.shields.io/badge/Slack-Join%20Community-blueviolet?logo=slack" alt="Slack"></a>
</div>

<br />

<p align="center">
  <a href="https://twitter.com/kestra_io" style="margin: 0 10px;">
        <img src="https://kestra.io/twitter.svg" alt="twitter" width="35" height="25" /></a>
  <a href="https://www.linkedin.com/company/kestra/" style="margin: 0 10px;">
        <img src="https://kestra.io/linkedin.svg" alt="linkedin" width="35" height="25" /></a>
  <a href="https://www.youtube.com/@kestra-io" style="margin: 0 10px;">
        <img src="https://kestra.io/youtube.svg" alt="youtube" width="35" height="25" /></a>
</p>

<br />
<p align="center">
    <a href="https://go.kestra.io/video/product-overview" target="_blank">
        <img src="https://kestra.io/startvideo.png" alt="Get started in 3 minutes with Kestra" width="640px" />
    </a>
</p>
<p align="center" style="color:grey;"><i>Get started with Kestra in 3 minutes.</i></p>

# Kestra RunPod Plugin

## Why

GPU Pods, network volumes, and serverless jobs can keep incurring charges after a workflow step finishes. This plugin lets [Kestra](https://kestra.io) coordinate RunPod resource management, workload submission, and cleanup in a flow.

## What

The plugin targets the [RunPod API v2](https://docs.runpod.io/api-reference-v2). Creating or starting a Pod prepares infrastructure for a separate workload step; it does not start training inside the Pod.

| Package | Components | Purpose |
| --- | --- | --- |
| `pods` | `Create`, `Get`, `List`, `Start`, `Stop`, `Delete` | Manage GPU Pod infrastructure. |
| `volumes` | `Create`, `List`, `Delete` | Manage persistent network volumes. |
| `endpoints` | `List`, `Get`, `Delete`, `Run` | Manage serverless endpoints and submit queue based jobs. |
| `gpu` | `List`, `CapacityTrigger` | Inspect the GPU catalog and react to available capacity. |

Resource management and catalog requests use `https://api.runpod.io`. `endpoints.Run` submits and polls workloads through `https://api.runpod.ai`. Configure an API key as a Kestra secret and reference it with `{{ secret('RUNPOD_API_KEY') }}`. For management operations, grant only the scopes a flow needs: `pods:read` or `pods:write`, `volumes:read` or `volumes:write`, `serverless:read` or `serverless:write`, and `catalog:read` for GPU checks. Check the workload API's key permissions separately when using `endpoints.Run`. Waiting for a new Pod to reach `RUNNING` needs both `pods:write` and `pods:read`.

### Pod lifecycle and cleanup

Optional `networkVolumeId` mounts an existing volume at `networkVolumeMountPath` (default `/workspace`); the volume must be in the Pod's data center. `env` passes container environment variables and `ports` exposes ports using values such as `8888/http`. The Pod output includes `ssh` and `runtime.ports` connection details when RunPod supplies them. Avoid putting secrets directly into `env` literals or logging the connection output.

`pods.Create` returns the initial Pod unless `waitForStatus: RUNNING` is set. With that option, it polls within `waitTimeout` and attempts to terminate the Pod if the wait fails. A `RUNNING` Pod is ready for a subsequent workload step; training has not necessarily started. A flow should also delete a successfully created Pod when its work is finished:

```yaml
id: runpod_pod_lifecycle
namespace: company.team

tasks:
  - id: create_pod
    type: io.kestra.plugin.runpod.pods.Create
    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
    name: "training-{{ execution.id }}"
    image: "runpod/pytorch:1.0.2-cu1281-torch280-ubuntu2404"
    gpuType: "NVIDIA GeForce RTX 4090"
    gpuCount: 1
    waitForStatus: RUNNING
    waitTimeout: PT10M

  - id: log_pod
    type: io.kestra.plugin.core.log.Log
    message: "Pod {{ outputs.create_pod.id }} has status {{ outputs.create_pod.status }}"

finally:
  - id: delete_pod
    type: io.kestra.plugin.runpod.pods.Delete
    runIf: "{{ outputs.create_pod is defined }}"
    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
    podId: "{{ outputs.create_pod.id }}"
```

This flow creates billable infrastructure if run with a real account. Replace the log task with a task that submits an actual workload to the Pod. If creation succeeds but its response is lost, the flow may have no Pod ID; inspect the RunPod account before retrying a create request. `pods.Stop` releases compute but retains the Pod's volume disk. `pods.Delete` terminates the Pod and destroys its local storage; an attached network volume is separate and must be managed independently.

Network volumes remain billable until deleted. RunPod rejects network volume deletion during the first five minutes after creation, so do not create one and expect an immediate `finally` step to remove it. Use `volumes.List` to inspect existing volumes:

```yaml
id: runpod_list_network_volumes
namespace: company.team

tasks:
  - id: list_volumes
    type: io.kestra.plugin.runpod.volumes.List
    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
    fetchType: STORE
    limit: 100

  - id: log_results
    type: io.kestra.plugin.core.log.Log
    message: "Stored {{ outputs.list_volumes.size }} volumes at {{ outputs.list_volumes.uri }}"
```

### List tasks

`pods.List`, `volumes.List`, and `endpoints.List` follow cursor pages inside one task. Their `limit` property is the **page size** (default 100), not a total result limit. Use `fetchType` to control the output:

| `fetchType` | Output |
| --- | --- |
| `FETCH` (default) | All fetched items in `rows` and their count in `size`. |
| `FETCH_ONE` | First item in `row` and `size`. |
| `STORE` | Items in an Ion file in Kestra internal storage, with its `uri` and item count in `size`. |
| `NONE` | Count in `size`, without returning the items. |

For large accounts, `STORE` keeps the complete list out of the task output. `FETCH_ONE` stops when it finds the first item. `NONE` still visits every page to count the items.

### Serverless jobs

Results larger than 1 MiB of JSON are written to Kestra internal storage. In that case, `outputUri` points to the JSON file and `output` is empty; smaller results remain inline. The `workloadBaseUrl` connection property defaults to `https://api.runpod.ai` and accepts an HTTPS origin for local mock testing.

`endpoints.Run` submits JSON input to an **existing queue based endpoint**. By default, it returns the submitted job ID without waiting. Set `waitForCompletion: true` to poll for the result within `waitTimeout`:

```yaml
id: runpod_serverless_job
namespace: company.team

inputs:
  - id: endpointId
    type: STRING
  - id: prompt
    type: STRING

tasks:
  - id: run_job
    type: io.kestra.plugin.runpod.endpoints.Run
    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
    endpointId: "{{ inputs.endpointId }}"
    input:
      prompt: "{{ inputs.prompt }}"
    waitForCompletion: true
    waitTimeout: PT10M

  - id: log_status
    type: io.kestra.plugin.core.log.Log
    message: "Job {{ outputs.run_job.id }} finished with status {{ outputs.run_job.status }}"
```

A failed wait attempts to cancel the job. An abrupt worker shutdown may prevent cancellation. If a submission response is lost, the remote job may still exist; do not submit it again blindly.

### GPU capacity trigger

`gpu.List` returns GPU types, list prices, and availability for a specified product, GPU count, and cloud. `gpu.CapacityTrigger` checks one GPU type on a schedule. It fires on the **first confirmed available check** (`LOW`, `MEDIUM`, or `HIGH`), stays quiet while availability remains present, and fires again only after a confirmed `NONE` followed by availability. Errors do not count as `NONE`.

```yaml
id: runpod_gpu_capacity
namespace: company.team

triggers:
  - id: on_capacity
    type: io.kestra.plugin.runpod.gpu.CapacityTrigger
    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
    gpuType: "NVIDIA H100 80GB HBM3"
    product: POD
    count: 1
    cloud: SECURE
    interval: PT5M

tasks:
  - id: log_capacity
    type: io.kestra.plugin.core.log.Log
    message: "{{ trigger.gpuType }} availability: {{ trigger.availability }}"
```

The minimum polling interval is 30 seconds. Availability is a snapshot, not a reservation: another customer can take capacity before a later Pod creation request.

## Development and verification

This repository is a single Java 21 Gradle module. `gradle.properties` sets the Kestra baseline to 1.3.39. Run the build and documentation checks with:

```bash
./gradlew build --offline
```

Tests use JUnit, Kestra test contexts, and WireMock HTTPS fixtures. They do not require a paid RunPod account or make live RunPod resource or workload requests. A passing mocked test verifies request construction, response handling, and task or trigger behavior against fixtures; it does not prove how a live RunPod account responds.

### Running Kestra locally with this plugin

1. Build the shadow JAR: `./gradlew shadowJar`. The output lands in `build/libs/`.
2. Run `docker compose up`. `docker-compose.yml` builds `kestra/kestra:latest` and mounts `build/libs/` to `/app/plugins/`, so Kestra picks up the JAR on startup.
3. Kestra UI is available at [localhost:8080](http://localhost:8080).

The Compose image uses `kestra/kestra:latest`, so local inspection does not establish compatibility with the pinned Kestra 1.3.x baseline. Running the example flows with real credentials can create billable resources; use the WireMock tests for zero cost verification.

#### Plugins folder gotcha

Mounting a host folder onto `/app/plugins/` replaces the container's plugins directory rather than adding to it. Core plugins (the ones logged as `Registered N core plugins`) are compiled into Kestra itself and aren't affected, but any additional plugin normally bundled in the base image under `/app/plugins/` (e.g. the Python script plugin) gets hidden once the mount is in place. If a flow you're testing depends on another plugin, copy its JAR into `build/libs/` too before starting the container.

#### JFR startup error

On some hosts, `command: server local` fails with:

```
Unable to create JFR repository directory using base location (/tmp)
```

`docker-compose.yml` works around this by mounting `/tmp` as `tmpfs`. If you build your own Compose file or run Kestra via `docker run`, add the same workaround, e.g. `-v /tmp:/tmp` or `--tmpfs /tmp:exec` (a plain tmpfs is `noexec`, so tasks that run binaries or native libraries from `/tmp` fail). Tracked upstream in [kestra-io/kestra#17405](https://github.com/kestra-io/kestra/issues/17405).

Task properties, outputs, and runnable examples are declared with Java annotations under `src/main/java/io/kestra/plugin/runpod/`. Plugin metadata is in `src/main/resources/metadata/`, and icons are in `src/main/resources/icons/`.

## Documentation

- Full documentation can be found under [kestra.io/docs](https://kestra.io/docs).
- [Kestra plugin developer guide](https://kestra.io/docs/plugin-developer-guide)
- [RunPod API v2 documentation](https://docs.runpod.io/api-reference-v2)
- [RunPod API v2 OpenAPI specification](https://docs.runpod.io/api-reference-v2/openapi.json)
- [Plugin implementation issue](https://github.com/kestra-io/plugin-runpod/issues/2)

## License

Apache 2.0 © [Kestra Technologies](https://kestra.io)

## Stay up to date

We release new versions every month. Give the [main repository](https://github.com/kestra-io/kestra) a star to stay up to date with the latest releases and get notified about future updates.

![Star the repo](https://kestra.io/star.gif)
