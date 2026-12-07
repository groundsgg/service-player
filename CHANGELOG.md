# Changelog

## [2.9.0](https://github.com/groundsgg/service-player/compare/v2.8.0...v2.9.0) (2026-12-07)


### Features

* **profile:** persist profile details and favourite modes ([#156](https://github.com/groundsgg/service-player/issues/156)) ([500bbb2](https://github.com/groundsgg/service-player/commit/500bbb2be1a400bc520d18176c8d513bd0b82213))
* **settings:** expose a combined player preferences snapshot ([#168](https://github.com/groundsgg/service-player/issues/168)) ([ae5a480](https://github.com/groundsgg/service-player/commit/ae5a48048b8cbdf3a2660ae3a8a49cea564f22c3))


### Performance Improvements

* **player:** bound settings and exact-session reads ([6cc308a](https://github.com/groundsgg/service-player/commit/6cc308a88486bba48468b3994f687d5cf5450551))

## [2.8.0](https://github.com/groundsgg/service-player/compare/v2.7.2...v2.8.0) (2026-11-01)


### Features

* **player:** add portable native runtime and reusable CI ([#154](https://github.com/groundsgg/service-player/issues/154)) ([5558260](https://github.com/groundsgg/service-player/commit/55582601106eaa290490b735accc3480c43fa9a2))

## [2.7.2](https://github.com/groundsgg/service-player/compare/v2.7.1...v2.7.2) (2026-10-31)


### Bug Fixes

* **presence:** bind transfer admission to one destination connection ([#152](https://github.com/groundsgg/service-player/issues/152)) ([289239e](https://github.com/groundsgg/service-player/commit/289239ea8c82d4f9037b4d6e9dc6529598ab2f07))

## [2.7.1](https://github.com/groundsgg/service-player/compare/v2.7.0...v2.7.1) (2026-10-31)


### Bug Fixes

* **settings:** broadcast locale changes with cache disabled ([#150](https://github.com/groundsgg/service-player/issues/150)) ([542b898](https://github.com/groundsgg/service-player/commit/542b898984b5b121086f92b94c9f936482d0a9d8))

## [2.7.0](https://github.com/groundsgg/service-player/compare/v2.6.1...v2.7.0) (2026-10-30)


### Features

* persist scoreboard visibility per player ([#148](https://github.com/groundsgg/service-player/issues/148)) ([2f7be71](https://github.com/groundsgg/service-player/commit/2f7be71e92c55d0e1b78872a2e3edb241ec79ef6))

## [2.6.1](https://github.com/groundsgg/service-player/compare/v2.6.0...v2.6.1) (2026-10-30)


### Bug Fixes

* **presence:** preserve pending handoffs during proxy restarts ([#146](https://github.com/groundsgg/service-player/issues/146)) ([b54bb60](https://github.com/groundsgg/service-player/commit/b54bb60d9da2a3a9fa019b29724cef9af50fbe3d))

## [2.6.0](https://github.com/groundsgg/service-player/compare/v2.5.0...v2.6.0) (2026-10-26)


### Features

* **directory:** search durable player names for offline moderation ([#143](https://github.com/groundsgg/service-player/issues/143)) ([b7e2c32](https://github.com/groundsgg/service-player/commit/b7e2c32b9e963f359349470f62c35521a7633871))
* store a player's web profile visibility ([#145](https://github.com/groundsgg/service-player/issues/145)) ([bfa47f7](https://github.com/groundsgg/service-player/commit/bfa47f744959989600e8fbf5d17a2680aba180c8))

## [2.5.0](https://github.com/groundsgg/service-player/compare/v2.4.0...v2.5.0) (2026-10-24)


### Features

* track playtime per player ([#141](https://github.com/groundsgg/service-player/issues/141)) ([ed4ecef](https://github.com/groundsgg/service-player/commit/ed4ecefec640c5188cf6c0d0cdb98ea83dd38786))

## [2.4.0](https://github.com/groundsgg/service-player/compare/v2.3.0...v2.4.0) (2026-10-19)


### Features

* **player:** queue non-verdict writes, cache settings, broadcast server counts ([#136](https://github.com/groundsgg/service-player/issues/136)) ([8276d59](https://github.com/groundsgg/service-player/commit/8276d5901c465aaf8f13ad6dc93dd3d62bfed9fc))

## [2.3.0](https://github.com/groundsgg/service-player/compare/v2.2.0...v2.3.0) (2026-10-17)


### Features

* **player:** track sessions per Minecraft profile ([#134](https://github.com/groundsgg/service-player/issues/134)) ([ffda05d](https://github.com/groundsgg/service-player/commit/ffda05dd7df571ed5d73692f7a03dddf7c6900cd))

## [2.2.0](https://github.com/groundsgg/service-player/compare/v2.1.0...v2.2.0) (2026-10-17)


### Features

* **db:** run Flyway on a direct migrations datasource ([#133](https://github.com/groundsgg/service-player/issues/133)) ([44ffb0f](https://github.com/groundsgg/service-player/commit/44ffb0ff50dd6c4495d93bcb23f0ed4424beacef))


### Bug Fixes

* **build:** resolve dependencies through the runner mirror in Docker builds ([#126](https://github.com/groundsgg/service-player/issues/126)) ([1bf4ad7](https://github.com/groundsgg/service-player/commit/1bf4ad745ef417f7f0140c0d85c224cc65aadf5c))

## [2.1.0](https://github.com/groundsgg/service-player/compare/v2.0.0...v2.1.0) (2026-10-12)


### Features

* store a player's preferred region ([#124](https://github.com/groundsgg/service-player/issues/124)) ([192b657](https://github.com/groundsgg/service-player/commit/192b65777410c3e310cdd3fb61dc1b17196e1591))

## [2.0.0](https://github.com/groundsgg/service-player/compare/v1.1.0...v2.0.0) (2026-08-10)


### ⚠ BREAKING CHANGES

* drop per-player loadout storage ([#108](https://github.com/groundsgg/service-player/issues/108))

### Features

* drop per-player loadout storage ([#108](https://github.com/groundsgg/service-player/issues/108)) ([aa5a4d0](https://github.com/groundsgg/service-player/commit/aa5a4d03f611295a9cdec0028742c86dd9edf01f))

## [1.1.0](https://github.com/groundsgg/service-player/compare/v1.0.0...v1.1.0) (2026-08-10)


### Features

* **loadouts:** store a player's customised kit per game mode ([#106](https://github.com/groundsgg/service-player/issues/106)) ([647f676](https://github.com/groundsgg/service-player/commit/647f67686d656826407ef08d031ab4715001ae92))

## [1.0.0](https://github.com/groundsgg/service-player/compare/v0.9.0...v1.0.0) (2026-08-07)


### ⚠ BREAKING CHANGES

* **api:** drop the PlayerPresenceService gRPC adapter ([#103](https://github.com/groundsgg/service-player/issues/103))

### Features

* **api:** drop the PlayerPresenceService gRPC adapter ([#103](https://github.com/groundsgg/service-player/issues/103)) ([95f9263](https://github.com/groundsgg/service-player/commit/95f9263887545249c1a231df416393b406925fb9))

## [0.9.0](https://github.com/groundsgg/service-player/compare/v0.8.0...v0.9.0) (2026-08-04)


### Features

* **api:** serve presence over REST and publish an OpenAPI snapshot ([#99](https://github.com/groundsgg/service-player/issues/99)) ([bab100a](https://github.com/groundsgg/service-player/commit/bab100aaf38b8a40587a19b80a458a1d74a9cdc5))

## [0.8.0](https://github.com/groundsgg/service-player/compare/v0.7.0...v0.8.0) (2026-08-04)


### Features

* **metrics:** expose JVM, HTTP and connection-pool metrics ([#97](https://github.com/groundsgg/service-player/issues/97)) ([d9b25f2](https://github.com/groundsgg/service-player/commit/d9b25f295aca72b693cfe7fc6adc6dab74083120))

## [0.7.0](https://github.com/groundsgg/service-player/compare/v0.6.0...v0.7.0) (2026-08-02)


### Features

* **presence:** session takeover on proxy change, proxy-scoped logout ([#95](https://github.com/groundsgg/service-player/issues/95)) ([27be8cb](https://github.com/groundsgg/service-player/commit/27be8cb06295df031da34239801214ec0f03b54e))

## [0.6.0](https://github.com/groundsgg/service-player/compare/v0.5.0...v0.6.0) (2026-07-30)


### Features

* persist a per-player language (Get/SetPlayerLocale) ([#93](https://github.com/groundsgg/service-player/issues/93)) ([3dc9cb4](https://github.com/groundsgg/service-player/commit/3dc9cb4ad44905bed6be40700d6b392e7baa0c7f))

## [0.5.0](https://github.com/groundsgg/service-player/compare/v0.4.0...v0.5.0) (2026-07-24)


### Features

* **presence:** broadcast the network player count every five seconds ([#90](https://github.com/groundsgg/service-player/issues/90)) ([fab6923](https://github.com/groundsgg/service-player/commit/fab6923b5028498f6dc17d1f912e168ba3c4730c))

## [0.4.0](https://github.com/groundsgg/service-player/compare/v0.3.0...v0.4.0) (2026-07-24)


### Features

* **presence:** record a player's region and count players by proxy ([#88](https://github.com/groundsgg/service-player/issues/88)) ([91a39fb](https://github.com/groundsgg/service-player/commit/91a39fbad448fa9c2e0c76f3000799af68b7ff23))

## [0.3.0](https://github.com/groundsgg/service-player/compare/v0.2.1...v0.3.0) (2026-07-24)


### Features

* **grpc:** add CountPlayersByServer RPC for network-wide counts ([#77](https://github.com/groundsgg/service-player/issues/77)) ([2272ca0](https://github.com/groundsgg/service-player/commit/2272ca0cb20291ee16948370a0563c595733fed3))
* **persistence:** declare which reads may be stale ([#87](https://github.com/groundsgg/service-player/issues/87)) ([4027e9f](https://github.com/groundsgg/service-player/commit/4027e9fa55f8706fd06035d9835171229a980d9b))

## [0.2.1](https://github.com/groundsgg/service-player/compare/v0.2.0...v0.2.1) (2026-07-16)


### Bug Fixes

* **auth:** initialize JWT validation at startup ([#82](https://github.com/groundsgg/service-player/issues/82)) ([f467b33](https://github.com/groundsgg/service-player/commit/f467b33cb1d74230324bfc5baff7dbd5ac4c1348))

## [0.2.0](https://github.com/groundsgg/service-player/compare/v0.1.0...v0.2.0) (2026-07-16)


### Features

* add player hearbeat processing ([#21](https://github.com/groundsgg/service-player/issues/21)) ([0285e6c](https://github.com/groundsgg/service-player/commit/0285e6c44d2519941a6638ae651ef8ada40dc03c))
* **player:** add durable player-name index + LookupPlayerNames RPC ([#78](https://github.com/groundsgg/service-player/issues/78)) ([b3c9b04](https://github.com/groundsgg/service-player/commit/b3c9b047552e1a83a16c27bbd2c75751e04fc36d))
* **player:** server-side OpenTelemetry spans for incoming gRPC ([#59](https://github.com/groundsgg/service-player/issues/59)) ([ec98468](https://github.com/groundsgg/service-player/commit/ec984688dfa96d98d40a50f56db6d374aa2feed7))
* **player:** validate incoming gRPC JWTs (v2.2 service auth) ([#58](https://github.com/groundsgg/service-player/issues/58)) ([815fb92](https://github.com/groundsgg/service-player/commit/815fb926b0fe46c79f9e160add7970c663dbd827))
* **presence:** answer session lookups by name, id and prefix ([#75](https://github.com/groundsgg/service-player/issues/75)) ([5a1957d](https://github.com/groundsgg/service-player/commit/5a1957d546b1b4990252fc91f6bbd8319b499bb6))


### Bug Fixes

* **auth:** warm JWKS during startup ([#81](https://github.com/groundsgg/service-player/issues/81)) ([5f4a300](https://github.com/groundsgg/service-player/commit/5f4a300a439913a9485672be1e078214ba573ade))
* migrate gradle plugin to convention plugin ([#43](https://github.com/groundsgg/service-player/issues/43)) ([20f4b7a](https://github.com/groundsgg/service-player/commit/20f4b7a46dbf8676a26d3f1335179dc5f56713e7))

## [0.1.0](https://github.com/groundsgg/service-player/compare/v0.0.1...v0.1.0) (2026-01-18)


### Features

* add a simple github action to build and test the gradle project ([#1](https://github.com/groundsgg/service-player/issues/1)) ([821f445](https://github.com/groundsgg/service-player/commit/821f445ae355938916509e67a4b99290294cb774))
* add docker image and setup release pipeline ([#9](https://github.com/groundsgg/service-player/issues/9)) ([26dfd80](https://github.com/groundsgg/service-player/commit/26dfd80b69782cf3da5ea6b59e38bb5fd6f5891b))
* initial commit ([c7a3abf](https://github.com/groundsgg/service-player/commit/c7a3abfbd204c7c9e54f40a8ae623af19b7bceb1))
* migrate to kotlin ([#8](https://github.com/groundsgg/service-player/issues/8)) ([b52ae55](https://github.com/groundsgg/service-player/commit/b52ae5558e82b2f37689b035679bc4c23993c918))
* retrieve the grpc contract from a dependency ([e343153](https://github.com/groundsgg/service-player/commit/e34315323798475234f8e8ccef1b4880e333bce3))


### Bug Fixes

* devspace is now working again with the needed credentials from the gradle.properties ([#11](https://github.com/groundsgg/service-player/issues/11)) ([369f44f](https://github.com/groundsgg/service-player/commit/369f44f20c411483fdff3cf740fb6fddc8ba91f5))
