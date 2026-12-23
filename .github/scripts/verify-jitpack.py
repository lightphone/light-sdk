#!/usr/bin/env python3
"""Check the publication contract in a fresh Maven local repository."""

import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

GROUP = "com.github.lightphone.light-sdk"
GRADLE_PLUGIN = "sdk-gradle-plugin"
PACKAGES = {
    "sdk-client": ("aar", {"sdk-ui", "sdk-shared"}),
    "sdk-ui": ("aar", set()),
    "sdk-shared": ("jar", set()),
    "sdk-server": ("aar", {"sdk-digest", "sdk-shared", "sdk-trust"}),
    "sdk-digest": ("jar", set()),
    "sdk-trust": ("jar", {"sdk-digest", "sdk-shared"}),
    GRADLE_PLUGIN: ("jar", set()),
}
MAVEN = {"m": "http://maven.apache.org/POM/4.0.0"}


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def check_dependencies(label, dependencies, expected, version):
    internal = set()
    for group, artifact, dependency_version in dependencies:
        if artifact not in PACKAGES and group != GROUP:
            continue
        # It's the coordinate, not just the artifact name, that Gradle uses.
        check(
            group == GROUP and dependency_version == version,
            f"{label}: bad SDK dependency {group}:{artifact}:{dependency_version}",
        )
        internal.add(artifact)
    check(internal == expected, f"{label}: expected SDK dependencies {sorted(expected)}, got {sorted(internal)}")


def verify(repo, sdk_version):
    version = f"v{sdk_version}"
    packages_dir = repo.joinpath(*GROUP.split("."))
    for name, (ext, expected_dependencies) in PACKAGES.items():
        base = packages_dir / name / version / f"{name}-{version}"
        pom_path = base.with_name(base.name + ".pom")
        pom = ET.parse(pom_path).getroot()
        gav = tuple(pom.findtext(f"m:{field}", namespaces=MAVEN) for field in ("groupId", "artifactId", "version"))
        check(gav == (GROUP, name, version), f"{pom_path.name}: unexpected coordinate {gav}")
        check(pom.findtext("m:packaging", "jar", MAVEN) == ext, f"{pom_path.name}: expected packaging {ext}")
        check_dependencies(
            pom_path.name,
            (
                tuple(dep.findtext(f"m:{field}", namespaces=MAVEN) for field in ("groupId", "artifactId", "version"))
                for dep in pom.findall("m:dependencies/m:dependency", MAVEN)
            ),
            expected_dependencies,
            version,
        )

        module_path = base.with_name(base.name + ".module")
        module = json.loads(module_path.read_text())
        component = module["component"]
        check(
            (component["group"], component["module"], component["version"]) == (GROUP, name, version),
            f"{module_path.name}: unexpected component {component}",
        )
        check_dependencies(
            module_path.name,
            (
                (dep["group"], dep["module"], dep.get("version", {}).get("requires"))
                for variant in module["variants"]
                for dep in variant.get("dependencies", ())
            ),
            expected_dependencies,
            version,
        )

        with ZipFile(base.with_name(f"{base.name}.{ext}")) as artifact:
            if name == "sdk-client":
                check("lint.jar" in artifact.namelist(), "sdk-client AAR is missing lint.jar")
            if name == GRADLE_PLUGIN:
                check(
                    "META-INF/gradle-plugins/com.thelightphone.light-sdk.properties" in artifact.namelist(),
                    "plugin JAR is missing the Gradle plugin descriptor",
                )
                check(
                    "META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider" in artifact.namelist(),
                    "plugin JAR is missing the KSP service descriptor",
                )
                resource = artifact.read("com/thelightphone/plugin/sdk-version.txt").decode().splitlines()
                check(sdk_version in resource, "plugin JAR does not carry the unprefixed SDK version")

        print(f"Verified {GROUP}:{name}:{version}")


if __name__ == "__main__":
    verify(Path(sys.argv[1]), sys.argv[2])
