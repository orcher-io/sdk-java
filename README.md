# ORCHER Java SDK

Crash-proof workflows, written as plain Java.

> [!IMPORTANT]
> This SDK is being built and has no release yet. So far it loads the ORCHER
> core library and exchanges requests with it.

It needs Java 21 or later. The SDK runs on the same Rust core as the other
ORCHER SDKs: the core does the networking, polling and replay, and Java runs
your workflows and tasks.

## Development

The tests load a small library built from `testlib`, which needs a Rust
toolchain:

```sh
cargo build --release --manifest-path testlib/Cargo.toml
./gradlew test
```

`./gradlew spotlessApply` formats the code. `./gradlew test -PsoakSeconds=600`
runs the load test for ten minutes.
