#!/usr/bin/env bash
# Install the release artifacts in Maven local for JitPack to collect.
set -euo pipefail
cd "$(dirname "$0")/../.."

./gradlew -PlightSdk.jitpack=true publishToMavenLocal \
    :plugin:publishPluginMavenPublicationToMavenLocal --stacktrace "$@"
