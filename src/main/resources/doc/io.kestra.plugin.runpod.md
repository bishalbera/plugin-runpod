# How to use the RunPod plugin

The RunPod plugin lets Kestra flows manage GPU Pods, persistent network volumes, and serverless endpoints. It also lists GPU capacity and can start a flow when a requested GPU type becomes available. Resource creation and serverless jobs can incur charges, so plan cleanup alongside provisioning.

## Authentication

Store a RunPod API key in a Kestra secret and pass it as `apiKey: "{{ secret('RUNPOD_API_KEY') }}"`. Give the key only the scopes used by the flow: `pods:read` or `pods:write` for Pods, `volumes:read` or `volumes:write` for network volumes, `serverless:read` or `serverless:write` for endpoint management, and `catalog:read` for GPU catalog checks. Waiting for Pod readiness needs both `pods:write` and `pods:read`. Check the workload API's key permissions separately for `endpoints.Run`.

Management and catalog tasks use the RunPod v2 origin `https://api.runpod.io`. Their `apiBaseUrl` property accepts an alternate HTTPS origin for testing. `endpoints.Run` sends workload requests to `https://api.runpod.ai`; its `workloadBaseUrl` property accepts an alternate HTTPS origin for local mock testing.

## Tasks

### Pods

`pods.Create` creates a GPU Pod and can wait for `RUNNING` with a bounded timeout. It can mount an existing network volume with `networkVolumeId`, pass `env` variables, and expose `ports`. Its output includes SSH and runtime port details when returned by RunPod. `pods.Get` retrieves one Pod. `pods.List` traverses cursor pages internally. `pods.Start` and `pods.Stop` request state transitions; they do not start or stop a training process inside the container. `pods.Delete` terminates the Pod and its local storage. Use a flow's `finally` section to delete a Pod after successful creation and workload execution.

If `pods.Create` receives a Pod ID but its optional readiness wait fails, it attempts cleanup and reports the ID if cleanup cannot be confirmed. If the create response is lost, a Pod may exist without an ID in the flow; inspect the account before retrying. Attached network volumes have a separate lifecycle.

### Network volumes

`volumes.Create` provisions persistent storage, `volumes.List` lists it, and `volumes.Delete` permanently removes it. A network volume remains billable until deleted. RunPod rejects deletion during the first five minutes after creation, so schedule deletion accordingly.

### Serverless endpoints

`endpoints.List`, `endpoints.Get`, and `endpoints.Delete` manage endpoints. `endpoints.Run` submits JSON input to an existing queue based endpoint and returns a job ID. Set `waitForCompletion: true` to poll for completion within `waitTimeout`; a failed wait attempts remote cancellation. Large JSON results above 1 MiB are stored in Kestra internal storage and returned through `outputUri`. An abrupt worker stop can still leave a remote job running. Do not blindly resubmit after an uncertain response.

### GPU catalog

`gpu.List` returns GPU types, list prices, and availability for an explicit product (`POD`, `CLUSTER`, or `SERVERLESS`), GPU count, and cloud. A listed GPU type is not proof of current capacity. Availability is a snapshot and does not reserve a GPU.

The Pod, volume, and endpoint list tasks offer `fetchType: FETCH`, `FETCH_ONE`, `STORE`, or `NONE`. They handle API cursors internally. `limit` controls page size. `STORE` writes rows to Kestra internal storage and returns a URI.

## Triggers

`gpu.CapacityTrigger` polls one GPU type for current availability. The first confirmed `LOW`, `MEDIUM`, or `HIGH` result starts a flow. Continued availability does not fire again until a confirmed `NONE` result rearms the trigger. API errors do not count as unavailability. The interval defaults to five minutes and must be at least 30 seconds. A capacity signal is not a reservation; Pod creation may still fail if another customer takes the capacity.

See the complete flow examples in each task's plugin documentation and in the repository [README](https://github.com/kestra-io/plugin-runpod/blob/main/README.md). API paths and schemas follow the [RunPod API v2 reference](https://docs.runpod.io/api-reference-v2).
