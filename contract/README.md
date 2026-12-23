# Contract suite

A check that a worker built with this SDK behaves as every ORCHER worker must,
run against a real engine. It finds what unit tests cannot: a worker that
silently runs nothing, reports a failure wrongly or ignores an option.

The scenarios and the judging of them are sdk-core's: `verify/scenarios.json`
there holds the scenarios, and orcher-verify runs them against this SDK's
worker. The Rust, Python, TypeScript and Go SDKs serve the same workflows by the
same names.

- `Contract.java` starts the worker, has orcher-verify run the scenarios, then
  runs those that need workers of their own. It exits with 1 when one fails and
  2 when it cannot run.
- The other classes are the workflows, tasks and the actor the worker serves.
- `harness-scenarios.json`, in the resources, has the scenarios that need
  workers of their own, copied from sdk-core's file.
- `orcher-verify.rev` is the sdk-core commit to install orcher-verify from.

To add a scenario, add it to sdk-core, serve its workflow in every SDK's
catalog, and move `orcher-verify.rev` to the sdk-core commit that has it.

## Running it

Start an engine on port 50051 with:

```sh
ORCHER_DURABLE_TASK_FAILURE=true
ORCHER_DEFAULT_HEARTBEAT_TIMEOUT_SECS=3
ORCHER_TIMEOUT_WATCHER_POLL_INTERVAL_SECS=1
ORCHER_TIMEOUT_WATCHER_GRACE_SECS=1
```

The last three let the engine notice a dead worker in seconds rather than after
a minute. Without them the scenarios about dead workers fail or take minutes.

Then install orcher-verify and run:

```sh
cargo install --locked --git https://github.com/orcher-io/sdk-core \
  --rev "$(cat contract/orcher-verify.rev)" orcher-verify
ORCHER_CORE_LIBRARY=/path/to/the/core/library ./gradlew :contract:run
```

The suite runs in the namespace `contract`, which orcher-verify creates. It is
not `default` on purpose: a child workflow created in the wrong namespace would
land in the right one there by luck. `ORCHER_NAMESPACE`, `ORCHER_SERVER_URL` and
`ORCHER_VERIFY` name another namespace, engine or orcher-verify.

`engine-restart-then-dispatch` is skipped unless `ORCHER_CONTRACT_RESTART_CMD`
is a command that restarts the engine.
