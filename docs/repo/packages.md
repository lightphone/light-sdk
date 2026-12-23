# SDK package inventory

The standalone tool template needs only the SDK client and Gradle plugin. Both are built from the same `lightphone/light-sdk` tag (`vX.Y.Z`); the unprefixed `X.Y.Z` remains the version in the tool manifest and the builder image tag. Use `https://jitpack.io` for the following coordinates.

| Source | Artifact | JitPack coordinate (at `vX.Y.Z`) | Previous GitHub Packages coordinate (at `X.Y.Z`) |
| --- | --- | --- | --- |
| `:sdk:client` | Release AAR, including Light lint rules | `com.github.lightphone.light-sdk:sdk-client` | — |
| `:plugin` (included build) | Gradle plugin and KSP processor JAR; plugin ID `com.thelightphone.light-sdk` | `com.github.lightphone.light-sdk:sdk-gradle-plugin` | — |
| `:sdk:ui` | Release AAR, pulled in by `sdk-client` | `com.github.lightphone.light-sdk:sdk-ui` | `com.thelightphone:sdk-ui` |
| `:sdk:shared` | JVM JAR, pulled in by `sdk-client`, `sdk-server` and `sdk-trust` | `com.github.lightphone.light-sdk:sdk-shared` | `com.thelightphone:sdk-shared` |
| `:sdk:server` | Release AAR, used by LightOS and the emulator | `com.github.lightphone.light-sdk:sdk-server` | `com.thelightphone:sdk-server` |
| `:sdk:trust` | JVM JAR, pulled in by `sdk-server` | `com.github.lightphone.light-sdk:sdk-trust` | `com.thelightphone:sdk-trust` |
| `:sdk:digest` | JVM JAR, pulled in by `sdk-server` and `sdk-trust` | `com.github.lightphone.light-sdk:sdk-digest` | `com.thelightphone:sdk-digest` |

Not separately published: `:lint-rules` (embedded in the client AAR), `:sdk:trust-apksig` (internal adapter), `:sdk:trust-android-validation` (device tests), `:sdk:emulator`, `:tool`, and the examples (APKs). The builder is a Docker Hub image; the signer is not a Maven package.

## Packages from other Light repositories

These are the first-party Maven dependencies in this checkout's version catalog. This isn't an inventory of every package in the Lightphone GitHub organization.

| Repository | Coordinates in use | Consumed by | Migration |
| --- | --- | --- | --- |
| `light-keyboard` | `com.github.lightphone:light-keyboard:v0.0.21` | UI and server | Already on JitPack |
| `light-tool-manager` | `com.github.lightphone.light-tool-manager:client-android:v0.0.25` and `com.github.lightphone.light-tool-manager:server-android:v0.0.25` | Client and server respectively | Already on JitPack |
| `light-backup` | `com.thelightphone.backup:library-android:0.0.11` | Server only; not needed by template | Verify the existing coordinate resolves without credentials on JitPack. Migrate and test the new coordinate in `light-backup` before switching the SDK catalog. |

## Publishing and rollout

`jitpack.yml` runs the same [publish script](../../.github/scripts/publish-jitpack.sh) as PR CI. It installs Gradle publications into Maven local for JitPack to collect; it does not need GitHub Packages credentials. To run the check locally from a checkout with JDK 17 and Android SDK 36:

```sh
repo="$(mktemp -d)"
bash .github/scripts/publish-jitpack.sh "-Dmaven.repo.local=$repo"
# Substitute the unprefixed sdkVersion from gradle.properties.
python3 .github/scripts/verify-jitpack.py "$repo" X.Y.Z
```

The verifier checks the artifact files, POM and Gradle module coordinates and intra-SDK dependencies, the embedded lint rules, and the plugin descriptors and SDK version.

1. After a **new** `vX.Y.Z` tag containing `jitpack.yml` is released, request the client and plugin from JitPack to start the on-demand build. For example, request `https://jitpack.io/com/github/lightphone/light-sdk/sdk-client/vX.Y.Z/sdk-client-vX.Y.Z.pom`. Older tags don't contain these publications.
2. Resolve all seven modules in a clean Gradle environment and build the future standalone template against the client and plugin. In the template's `pluginManagement.resolutionStrategy`, map the plugin ID `com.thelightphone.light-sdk` to the implementation module `com.github.lightphone.light-sdk:sdk-gradle-plugin:vX.Y.Z`; it does not use a Gradle Plugin Portal marker.
3. Switch the existing GitHub Packages consumers (including downstream LightOS builds) after validating the new coordinates. Remove the GitHub Packages publisher only once those consumers have moved.
