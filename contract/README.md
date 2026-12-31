# Contract suite

A check that a worker built with this SDK behaves as every ORCHER worker must,
run against a real engine. It finds what unit tests cannot: a worker that
silently runs nothing, reports a failure wrongly or ignores an option.

The scenarios and the judging of them are sdk-core's: `verify/scenarios.json`
there holds the scenarios, and orcher-verify runs them against this SDK's
worker. The Rust, Python, TypeScript and Go SDKs serve the same workflows by the
same names.

- `Contract.java` is the worker. orcher-verify starts it, once for each queue it
  needs, and stops it. sdk-core's `verify/README.md` lists the environment
  variables it reads, under "The worker command".
- The other classes are the workflows, tasks and the actor the worker serves.

The `contract` job in `ci.yml` runs every scenario on each pull request, with
sdk-core's action. The action's commit decides which scenarios run.

To add a scenario, add it to sdk-core, serve its workflow in every SDK's
catalog, and move the action in `ci.yml` to the sdk-core commit that has it.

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

Then install orcher-verify from the commit that `ci.yml` names, and run it:

```sh
cargo install --locked --git https://github.com/orcher-io/sdk-core \
  --rev <the commit> orcher-verify
./gradlew :contract:installDist
ORCHER_CORE_LIBRARY=/path/to/the/core/library orcher-verify scenarios \
  --server-url http://localhost:50051 --sdk java \
  --worker-command contract/build/install/contract/bin/contract
```

`--only <id>` runs one scenario. `engine-restart-then-dispatch` is skipped
unless `--restart-command` is a command that restarts the engine.

The worker gets its work on a stream when the engine serves streams, which it
does with `ORCHER_WORKER_SESSIONS_ENABLED=true`, and polls otherwise. With
`ORCHER_CONTRACT_TRANSPORT=poll` it always polls.
