# Upgrading

This file lists what changes for your code from one release to the next, and
what to use in place of anything deprecated.

## How deprecation works

- A deprecated item is marked `@Deprecated` with the release that deprecated it,
  and its Javadoc says what to use instead. `javac -Xlint:deprecation` shows
  where your code uses one. It is listed here and in the changelog.
- It keeps working for at least two minor releases and six months, whichever is
  longer.
- It is removed only in a major release. Before 1.0 that means a release that
  says so here; nothing deprecated is removed in 0.x without one.

Before 1.0, a breaking change raises the minor version, such as 0.1 to 0.2.
Other releases raise the patch.

## Engine versions

[Compatibility and Support](https://docs.orcher.io/guides/core/compatibility)
says which engine and SDK versions work together.

## 0.2.1

- `LoggingInterceptor` logs when workflows, tasks and actor operations start and
  end.
- `WorkflowContext.isReplaying()` is now also true in a `finally` block that runs
  because the worker puts a waiting run aside. Code after a workflow's `next` in
  an interceptor that checks it now runs once for each run, not at every wait.
- From engine 0.9.0, a workflow id starts once. Starting it again when its
  run has ended throws a `WorkflowException` with the code
  `WORKFLOW_ALREADY_EXISTS`, which names the earlier run, unless the start allows
  another. Where you run the same id again on purpose, set
  `.workflowIdReusePolicy(WorkflowIdReusePolicy.ALLOW_DUPLICATE)`, or
  `ALLOW_DUPLICATE_FAILED_ONLY` to do so only after a run that did not complete.
  Java SDK 0.2.0 and earlier always ask for `ALLOW_DUPLICATE` when you set no
  policy, so with them an id can still start again on a newer engine.
- `TestWorkflowEnvironment` follows the same rule, and the policy you set. It
  ignored the policy before and always let an id start again after its run.

## 0.2.0

- `SessionOptions.maxConcurrentTasks` and `SessionOptions.heartbeatInterval` are
  removed. Nothing ever read them: a worker's sessions share one session queue,
  so a limit for one session can't be kept, and sessions send no heartbeats.
  Remove them where you set them.
- The core library's warnings now appear in your program's log, from the logger
  `io.orcher.Core`. They were lost before. To silence them, set that logger's
  level.
- `WorkflowStatus` has the statuses of the other SDKs: `RESET`, `PENDING` and
  `UNKNOWN`. A run that was reset was shown as `RUNNING` before. `UNKNOWN`
  takes the place of `UNSPECIFIED`, which is removed: rename it where you use
  it. A `switch` over every status without a `default` needs the new ones.
- `Encryption.rejectUnencrypted()` refuses values that are not encrypted. Turn
  it on once every running workflow, client and worker encrypts its values.
- The client creates, reads and changes namespaces, such as with
  `client.createNamespace("payments", 30)`.
- `Worker.builder().transport(Transport.STREAM)` has the engine send work on a
  stream instead of the worker asking for it. It is experimental and needs
  engine 0.7.22, set to serve streams. Workers still poll by default.

## 0.1.2

Nothing changes in your code.

- The `orcher-native-*` packages now have the version of the core library they
  hold, such as 0.28.1, instead of the SDK's. `orcher-sdk` brings the right
  ones. If your build names their version, remove it.
- On Windows the library is kept in `%LOCALAPPDATA%\orcher`, not in the
  temporary folder.
