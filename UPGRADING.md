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

- `handle.update` takes `UpdateOptions` with an `updateId`. A second call under
  the same id joins the update while it still waits for its answer.
- `worker.wireMetrics()` tells how the worker's calls to the engine are going.
- `handle.update` throws `UpdateFailedException` when the handler failed, and
  `UpdateRejectedException`, a kind of it, when the workflow refused the update
  before applying it. An actor's `invoke` throws
  `ActorOperationFailedException` when the operation failed. Each has the
  handler's message as `reason()` and its `errorType()`. They were plain
  `ClientException`s with the code `UNKNOWN` before, and code that catches that
  type still works. They have codes of their own in `ErrorCode`: a `switch` over
  every code without a `default` needs the new ones. `orcher-testing` throws
  the same exceptions. A test that compares their `getMessage()`, which now also
  says what failed, can compare `reason()` instead.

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
