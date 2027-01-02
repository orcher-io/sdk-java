# Changelog

## [0.2.1](https://github.com/orcher-io/sdk-java/compare/v0.2.0...v0.2.1) (2027-01-02)


### Features

* **client:** let a caller name an update's id ([#46](https://github.com/orcher-io/sdk-java/issues/46)) ([da2fe73](https://github.com/orcher-io/sdk-java/commit/da2fe73f6dcfbb3ccb8453e316a826a8601f3acc))
* log workflows, tasks and actor operations with LoggingInterceptor ([#39](https://github.com/orcher-io/sdk-java/issues/39)) ([8abc09c](https://github.com/orcher-io/sdk-java/commit/8abc09c4bde58d569cfa1147721e9dfe4a3dce22))
* read connection settings from the environment ([#43](https://github.com/orcher-io/sdk-java/issues/43)) ([9f7fc08](https://github.com/orcher-io/sdk-java/commit/9f7fc08f2177b84a6807598a021561d7a1fd327f))
* tell a workflow when it started and how long it has run ([#45](https://github.com/orcher-io/sdk-java/issues/45)) ([f8ce86b](https://github.com/orcher-io/sdk-java/commit/f8ce86b094194d001c8823112ff43bd0bae5b2ac))
* trace and measure workers with orcher-opentelemetry ([#42](https://github.com/orcher-io/sdk-java/issues/42)) ([8e9330d](https://github.com/orcher-io/sdk-java/commit/8e9330dea382b1210334884ff16a2e225fef9974))
* **worker:** tell how a worker's calls to the engine go ([#47](https://github.com/orcher-io/sdk-java/issues/47)) ([026a8cb](https://github.com/orcher-io/sdk-java/commit/026a8cb501f80bfc11dfc0dace87e0c43a4bdd38))


### Bug Fixes

* **worker:** keep each log message on one line ([#48](https://github.com/orcher-io/sdk-java/issues/48)) ([6c68607](https://github.com/orcher-io/sdk-java/commit/6c68607e08e2ed8db44f1f3dcdd45f4d39b4628a))
* **worker:** log each failed task attempt as one line ([#44](https://github.com/orcher-io/sdk-java/issues/44)) ([03aaca8](https://github.com/orcher-io/sdk-java/commit/03aaca802e7ce5c5f1c3883d1734571a34aaf827))


### Documentation

* name the key that signs the packages ([#40](https://github.com/orcher-io/sdk-java/issues/40)) ([3c9f0fc](https://github.com/orcher-io/sdk-java/commit/3c9f0fceed9075b02d58dc268d5a56b58a356265))

## [0.2.0](https://github.com/orcher-io/sdk-java/compare/v0.1.2...v0.2.0) (2027-01-01)


### ⚠ BREAKING CHANGES

* show when a run was reset or waits for a worker ([#33](https://github.com/orcher-io/sdk-java/issues/33))
* remove the session options nothing reads ([#27](https://github.com/orcher-io/sdk-java/issues/27))

### Features

* **client:** create, read and change namespaces ([#29](https://github.com/orcher-io/sdk-java/issues/29)) ([61fb0a3](https://github.com/orcher-io/sdk-java/commit/61fb0a3f22a257f174c27d38efcbd6cfd8886182))
* let clients and workers reject unencrypted values ([#25](https://github.com/orcher-io/sdk-java/issues/25)) ([906e2c1](https://github.com/orcher-io/sdk-java/commit/906e2c18ae2d8a3a309d2e333458bac2dad302db))
* remove the session options nothing reads ([#27](https://github.com/orcher-io/sdk-java/issues/27)) ([3adb820](https://github.com/orcher-io/sdk-java/commit/3adb820d9489c22260f56ec31320440fce8d6220))
* show when a run was reset or waits for a worker ([#33](https://github.com/orcher-io/sdk-java/issues/33)) ([26b70a2](https://github.com/orcher-io/sdk-java/commit/26b70a2009b6cab7f0f462de43f040169504a0c7))
* **worker:** choose how a worker gets its work ([#31](https://github.com/orcher-io/sdk-java/issues/31)) ([6b9a837](https://github.com/orcher-io/sdk-java/commit/6b9a83762cd2fe80015723fb5d28e20978e86a2d))
* write the core library's warnings to the Java log ([#24](https://github.com/orcher-io/sdk-java/issues/24)) ([7fbc318](https://github.com/orcher-io/sdk-java/commit/7fbc3182de4191f9f479b46d0d1dade35a97e7ff))


### Bug Fixes

* deliver every event that a workflow sends a child ([#32](https://github.com/orcher-io/sdk-java/issues/32)) ([1f59472](https://github.com/orcher-io/sdk-java/commit/1f594724fba7ac6b0e57e330d3ff2bf756e213da))
* keep a task's last heartbeat, and run the shared contract scenarios in CI ([#30](https://github.com/orcher-io/sdk-java/issues/30)) ([c982e62](https://github.com/orcher-io/sdk-java/commit/c982e6211410811ad2fc08dd09c65fdc80a10f16))
* move to sdk-core 0.30.0 ([#34](https://github.com/orcher-io/sdk-java/issues/34)) ([df3872e](https://github.com/orcher-io/sdk-java/commit/df3872eacb73c4186a7bf8c4c867a653eb72a00b))
* move to sdk-core 0.30.1 ([#36](https://github.com/orcher-io/sdk-java/issues/36)) ([8b140d0](https://github.com/orcher-io/sdk-java/commit/8b140d04831e8bac8a2ac2a19a714924da5c8e12))
* move to sdk-core 0.30.2 ([#37](https://github.com/orcher-io/sdk-java/issues/37)) ([4bcd588](https://github.com/orcher-io/sdk-java/commit/4bcd588804b6aec966c0b33d82d43623f4b9e365))


### Documentation

* link the Discord server ([#22](https://github.com/orcher-io/sdk-java/issues/22)) ([3589e21](https://github.com/orcher-io/sdk-java/commit/3589e2174d5078595e8e47a44bc704f499ad3e1d))
* say what changes between releases, and how deprecation works ([#26](https://github.com/orcher-io/sdk-java/issues/26)) ([bf13631](https://github.com/orcher-io/sdk-java/commit/bf13631e8cc533160abbae7cd37cac4c17eaa9f0))

## [0.1.2](https://github.com/orcher-io/sdk-java/compare/v0.1.1...v0.1.2) (2026-12-25)


### Bug Fixes

* load the library from the user's own folder on Windows ([#17](https://github.com/orcher-io/sdk-java/issues/17)) ([2bbdbd9](https://github.com/orcher-io/sdk-java/commit/2bbdbd9fb34bc2fb05ea840d66bf3515696dec30))
* name the field that doesn't fit its type, not its value ([#18](https://github.com/orcher-io/sdk-java/issues/18)) ([25b1fab](https://github.com/orcher-io/sdk-java/commit/25b1fab684570df3a2434e284492e9ef1e87782d))

## [0.1.1](https://github.com/orcher-io/sdk-java/compare/v0.1.0...v0.1.1) (2026-12-25)


### Bug Fixes

* report the released version to the engine ([#16](https://github.com/orcher-io/sdk-java/issues/16)) ([6d84c81](https://github.com/orcher-io/sdk-java/commit/6d84c8149bf683286a26aa8648eafa21df2f6e37))


### Documentation

* how to install the SDK ([#14](https://github.com/orcher-io/sdk-java/issues/14)) ([08ff3ef](https://github.com/orcher-io/sdk-java/commit/08ff3ef6210b18f84ae307b6aa55f0b4ca7f482e))
