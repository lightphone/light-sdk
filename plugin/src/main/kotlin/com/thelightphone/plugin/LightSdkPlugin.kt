package com.thelightphone.plugin

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Dependency
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.ProjectDependency
import java.io.File

class LightSdkPlugin : Plugin<Project> {

    companion object {
        val SDK_MODULES = setOf("client", "shared", "ui", "server", "emulator")

        val ALLOWED_DEPENDENCIES: Set<String> = readResourceLines("allowed-dependencies.txt").toSet()
        val SDK_VERSION: String = readResourceLines("sdk-version.txt").single()

        internal fun readResourceLines(name: String): List<String> {
            val stream = LightSdkPlugin::class.java.getResourceAsStream(name)
                ?: error("Light SDK plugin resource missing: $name")
            return stream.bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
            }
        }

        fun isAllowedCoordinate(group: String, name: String): Boolean =
            ALLOWED_DEPENDENCIES.any { entry ->
                if (':' in entry) {
                    val coordinate = "$group:$name"
                    coordinate == entry || coordinate.startsWith("$entry-")
                } else {
                    group == entry || group.startsWith("$entry.")
                }
            }

        fun isAllowedKspProcessor(group: String, name: String): Boolean =
            "$group:$name" in ALLOWED_KSP_PROCESSORS

        fun isTestConfig(name: String): Boolean = name.startsWith("test") || "Test" in name

        /**
         * Builds the failure message, or null when there is nothing to report.
         * The allowlist is only useful next to dependency violations.
         */
        fun formatViolations(violations: List<String>, dependencyViolations: List<String>): String? {
            if (violations.isEmpty() && dependencyViolations.isEmpty()) return null
            return buildString {
                appendLine("Light SDK: build configuration violations detected:")
                appendLine()
                (violations + dependencyViolations).forEach { appendLine(it) }
                if (dependencyViolations.isNotEmpty()) {
                    appendLine()
                    appendLine("Allowed dependencies:")
                    ALLOWED_DEPENDENCIES.sorted().forEach { appendLine("  $it") }
                }
            }
        }

        private val DYNAMIC_VERSION_MARKERS =listOf("+", "[", "]", "(", ")", ",")

        /**
         * Returns why [version] is not an exact version, or null if it is (or
         * absent, e.g. supplied by a BOM). Dynamic versions resolve to
         * different code over time, so the builder refuses them.
         */
        fun findVersionViolation(version: String?): String? {
            if (version.isNullOrEmpty()) return null
            return when {
                DYNAMIC_VERSION_MARKERS.any { it in version } ->
                    "dynamic version '$version' not allowed — use an exact version"

                version.startsWith("latest.") ->
                    "dynamic version '$version' not allowed — use an exact version"

                version.endsWith("-SNAPSHOT", ignoreCase = true) ->
                    "snapshot version '$version' not allowed — use a release"

                else -> null
            }
        }

        val ALLOWED_PLUGINS = setOf(
            "com.android.application",
            "com.android.library",
            "org.jetbrains.kotlin.android",
            "org.jetbrains.kotlin.jvm",
            "org.jetbrains.kotlin.plugin.compose",
            "org.jetbrains.kotlin.plugin.serialization",
            "com.google.devtools.ksp",
            "com.thelightphone.light-sdk",
        )

        val INTERNAL_CONFIG_PREFIXES = listOf(
            "_internal-",
            "androidJdk",
            "composeMappingProducer",
            "kotlin-extension",
            "kotlinBuildTools",
            "kotlinCompiler",
            "kotlinKlib",
            "kotlinNative",
            "kotlinInternalAbi",
            "kspPlugin",
            "lintChecks",
            "lintPublish",
        )

        val ALLOWED_KSP_PROCESSORS = setOf(
            "androidx.room:room-compiler",
        )

        /** Where [applyToolMetadata] leaves the declared capabilities for the source check. */
        private const val CAPABILITIES_EXTRA = "lightSdk.capabilities"

        val BLOCKED_IMPORTS = listOf(
            "android.app.",
            "android.content.Context",
            "android.content.Intent",
            "android.content.ComponentName",
            "android.content.BroadcastReceiver",
            "android.content.ContentProvider",
            "android.content.ServiceConnection",
            "androidx.compose.ui.platform.LocalContext",
            "androidx.compose.ui.platform.LocalView",
            "androidx.compose.ui.platform.LocalLifecycleOwner",
            "androidx.lifecycle.compose.LocalLifecycleOwner",
            "androidx.activity.",
            "androidx.appcompat.",
            "java.lang.reflect.",
            "java.lang.invoke.",
            "kotlin.reflect.",
        )

        val BLOCKED_CODE_PATTERNS = listOf(
            Regex("""\bLocalContext\b""") to "LocalContext is not allowed — use LightScreen APIs instead",
            Regex("""\bLocalView\b""") to "LocalView is not allowed — use LightScreen APIs instead",
            Regex("""\bLocalActivity\b""") to "LocalActivity is not allowed — use LightScreen APIs instead",
            Regex("""\bLocalLifecycleOwner\b""") to "LocalLifecycleOwner is not allowed — use LightScreen APIs instead",
            Regex("""\bas\??\s+(?:\w+\.)*\w*Activity\b""") to "Casting to Activity is not allowed",
            Regex("""\bas\??\s+(?:\w+\.)*(?:Context|ContextWrapper|ContextThemeWrapper|Application|Service|ContentProvider|BroadcastReceiver)\b""") to "Casting to Android framework type is not allowed",
            Regex("""\bstartActivity\s*\(""") to "startActivity() is not allowed — use LightScreen.navigateTo() instead",
            Regex("""\bstartService\s*\(""") to "startService() is not allowed",
            Regex("""\bbindService\s*\(""") to "bindService() is not allowed",
            Regex("""\bregisterReceiver\s*\(""") to "registerReceiver() is not allowed",
            Regex("""\bgetSystemService\s*\(""") to "getSystemService() is not allowed",
            Regex("""\bcontentResolver\b""") to "contentResolver access is not allowed",
            Regex("""\bgetBaseContext\s*\(""") to "getBaseContext() is not allowed",
            Regex("""\battachBaseContext\s*\(""") to "attachBaseContext() is not allowed",
            Regex("""\bcreatePackageContext\s*\(""") to "createPackageContext() is not allowed",
            Regex("""\bcreateConfigurationContext\s*\(""") to "createConfigurationContext() is not allowed",
            Regex("""\bcreateDeviceProtectedStorageContext\s*\(""") to "createDeviceProtectedStorageContext() is not allowed",
            Regex("""\bcreateContextForSplit\s*\(""") to "createContextForSplit() is not allowed",
            Regex("""\bcreateAttributionContext\s*\(""") to "createAttributionContext() is not allowed",
            Regex("""\bcreateWindowContext\s*\(""") to "createWindowContext() is not allowed",
            Regex("""\bcreateDisplayContext\s*\(""") to "createDisplayContext() is not allowed",
            Regex("""\b\.javaClass\b""") to "Reflection is not allowed",
            Regex("""\b\.java\s*\.\s*\w""") to "Reflection is not allowed",
            Regex("""\bClass\s*\.\s*forName\s*\(""") to "Reflection is not allowed",
            Regex("""\b\.getDeclaredMethod\s*\(""") to "Reflection is not allowed",
            Regex("""\b\.getMethod\s*\(""") to "Reflection is not allowed",
            Regex("""\b\.getDeclaredField\s*\(""") to "Reflection is not allowed",
            Regex("""\b\.getField\s*\(""") to "Reflection is not allowed",
            Regex("""\bMethodHandles\b""") to "java.lang.invoke.MethodHandles is not allowed",
        )

        /** Build-script patterns banned everywhere (SDK modules + consumer apps). */
        val UNIVERSAL_BUILD_SCRIPT_PATTERNS = listOf(
            Regex("""\bbuildscript\s*\{""") to "buildscript {} block not allowed",
            Regex("""\bresolutionStrategy\b""") to "resolutionStrategy not allowed",
            Regex("""\bdependencySubstitution\b""") to "dependencySubstitution not allowed",
            Regex("""\bapply\s*\(\s*plugin""") to "apply(plugin = ...) not allowed — use the plugins {} block",
            Regex("""\bapply\s*\(\s*from""") to "apply(from = ...) not allowed — external scripts are not permitted",
            Regex("""\bapply\s*<""") to "apply<...>() not allowed — use the plugins {} block",
            Regex("""\bpluginManager\s*\.\s*apply\b""") to "pluginManager.apply() not allowed — use the plugins {} block",
            Regex("""(?<![.\w])apply\s*\{""") to "apply {} block not allowed — use the plugins {} block",
            Regex("""\bsrcDirs?\s*\(""") to "custom source directories (srcDir/srcDirs) are not allowed",
        )

        /** Build-script patterns banned only on consumer (tool) modules. */
        val CONSUMER_BUILD_SCRIPT_PATTERNS = listOf(
            Regex("""\bapplicationId\s*=""") to "applicationId must be declared in lighttool.toml, not the build script",
            Regex("""\bversionCode\s*=""") to "versionCode must be declared in lighttool.toml, not the build script",
            Regex("""\bversionName\s*=""") to "versionName must be declared in lighttool.toml, not the build script",
            Regex("""\bnamespace\s*=""") to "namespace is derived from tool.id in lighttool.toml and may not be set in the build script",
        )

        private val PLUGIN_ID_PATTERN = Regex("""id\s*\(\s*["']([^"']+)["']\s*\)""")

        /**
         * Takes the script body and returns one violation message per problem. Used by the Gradle
         * Plugin entry point and by tests.
         */
        fun findBuildScriptViolations(content: String, isConsumer: Boolean): List<String> {
            val stripped = content
                .replace(Regex("//.*"), "")
                .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")

            val violations = mutableListOf<String>()

            PLUGIN_ID_PATTERN.findAll(stripped).forEach { match ->
                val pluginId = match.groupValues[1]
                if (pluginId !in ALLOWED_PLUGINS) {
                    violations.add("Plugin not allowed: $pluginId")
                }
            }

            UNIVERSAL_BUILD_SCRIPT_PATTERNS.forEach { (regex, msg) ->
                if (regex.containsMatchIn(stripped)) violations.add(msg)
            }
            if (isConsumer) {
                CONSUMER_BUILD_SCRIPT_PATTERNS.forEach { (regex, msg) ->
                    if (regex.containsMatchIn(stripped)) violations.add(msg)
                }
            }
            return violations
        }

        /**
         * Pure-function form of the per-line source check. Returns one
         * violation message per problem found in the line.
         */
        fun findSourceLineViolations(
            line: String,
            capabilities: Collection<String> = emptySet(),
        ): List<String> {
            val violations = mutableListOf<String>()
            val lowLevelAudio = LightToolPolicy.LOW_LEVEL_AUDIO in capabilities
            line.split(';').forEach { statement ->
                val trimmed = statement.trim()
                if (trimmed.startsWith("import ")) {
                    val importPath = trimmed.removePrefix("import ").trim()
                    BLOCKED_IMPORTS.forEach { blocked ->
                        if (importPath.startsWith(blocked)) {
                            violations.add("blocked import '$importPath'")
                        }
                    }
                    violations += audioImportViolations(importPath, lowLevelAudio)
                    return@forEach
                }
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) return@forEach
                BLOCKED_CODE_PATTERNS.forEach { (regex, msg) ->
                    if (regex.containsMatchIn(statement)) {
                        violations.add(msg)
                    }
                }
                AUDIO_CODE_PATTERNS.forEach { (regex, msg) ->
                    if (regex.containsMatchIn(statement)) violations.add(msg)
                }
                if (!lowLevelAudio && QUALIFIED_AUDIO_TRACK.containsMatchIn(statement)) {
                    violations.add(LOW_LEVEL_AUDIO_REQUIRED)
                }
            }
            return violations
        }

        private const val LOW_LEVEL_AUDIO_REQUIRED =
            "AudioTrack requires capabilities = [\"low-level-audio\"] in lighttool.toml; " +
                "build it with lightContext.buildAudioTrack { }, so the volume keys adjust its stream"

        private const val BUILD_AUDIO_TRACK =
            "Constructing AudioTrack is not allowed — use lightContext.buildAudioTrack { } " +
                "with capabilities = [\"low-level-audio\"]"

        /** Platform players the SDK replaces, blocked for every tool. */
        private val BLOCKED_AUDIO_CLASSES = mapOf(
            "MediaPlayer" to "use LightAudioPlayer",
            "SoundPool" to "use LightAudioVoice or buildAudioTrack",
            "ToneGenerator" to "use LightAudioVoice or buildAudioTrack",
            "JetPlayer" to "use LightAudioPlayer or buildAudioTrack",
        )

        private val QUALIFIED_AUDIO_TRACK = Regex("""\bandroid\s*\.\s*media\s*\.\s*AudioTrack\b""")

        private val AUDIO_CODE_PATTERNS: List<Pair<Regex, String>> =
            listOf(
                Regex("""\bAudioTrack\s*\.\s*Builder\s*\(""") to BUILD_AUDIO_TRACK,
                Regex("""\bAudioTrack\s*\(""") to BUILD_AUDIO_TRACK,
            ) + BLOCKED_AUDIO_CLASSES.map { (name, fix) ->
                Regex("""\bandroid\s*\.\s*media\s*\.\s*$name\b""") to "$name is not allowed — $fix"
            }

        private fun audioImportViolations(importPath: String, lowLevelAudio: Boolean): List<String> {
            val path = importPath.substringBefore(" as ").trim()
            val aliased = " as " in importPath
            return buildList {
                if (path == "android.media.*") {
                    add("blocked import '$importPath' — import the android.media classes you use")
                }
                BLOCKED_AUDIO_CLASSES.forEach { (name, fix) ->
                    if (path == "android.media.$name" || path.startsWith("android.media.$name.")) {
                        add("blocked import '$importPath' — $name is not allowed, $fix")
                    }
                }
                val audioTrack = path == "android.media.AudioTrack" || path.startsWith("android.media.AudioTrack.")
                if (audioTrack && !lowLevelAudio) add(LOW_LEVEL_AUDIO_REQUIRED)
                if (audioTrack && aliased) add("blocked import '$importPath' — AudioTrack may not be aliased")
            }
        }

        /**
         * Returns one violation message per `.java` file under the given src dir.
         */
        fun findJavaSourceViolations(srcDir: File, projectDir: File): List<String> {
            if (!srcDir.exists()) return emptyList()
            return srcDir.walkTopDown()
                .filter { it.isFile && it.extension == "java" }
                .map {
                    "${it.relativeTo(projectDir).path}: Java source files are not allowed " +
                            "— Light SDK tools must be written in Kotlin"
                }
                .toList()
        }
    }

    override fun apply(project: Project) {
        project.pluginManager.withPlugin("com.google.devtools.ksp") {
            // SDK modules have nothing to register, and running the processor there
            // emits an empty LightSdkRegistry that ships in the SDK jar and collides
            // with the consumer app's generated one at class-load time.
            if (project.name !in SDK_MODULES) {
                val pluginJar = this@LightSdkPlugin::class.java.protectionDomain.codeSource.location
                project.dependencies.add("ksp", project.files(pluginJar))
            }
        }

        // Hook AGP for tool modules only; SDK modules don't have lighttool.toml.
        if (project.name !in SDK_MODULES) {
            project.pluginManager.withPlugin("com.android.application") {
                applyToolMetadata(project)
            }
        }

        project.afterEvaluate(::validate)
    }

    /**
     * Reads `lighttool.toml`, configures AGP's `defaultConfig` with the
     * declared metadata, and points `sourceSets.main.manifest.srcFile` at a
     * generated manifest. After this runs the dev does not need (and is not
     * allowed) to provide their own AndroidManifest.xml or applicationId.
     *
     * When `-DlightSdk.unsigned=true` is passed (the server-side builder
     * does this), the variant API is used to disable APK signing for every
     * scheme so the artifact comes out unsigned and ready for the signing
     * service to apply the per-tool key. Locally devs run without the flag
     * and the dev keystore signs as normal.
     *
     * `-DlightSdk.allowAltServerPackage=true` lets `tool.serverPackage` be
     * something other than com.lightos, e.g. the emulator package. The
     * builder never passes it.
     */
    private fun applyToolMetadata(project: Project) {
        val tomlFile = File(project.projectDir, LightToolMetadata.FILE_NAME)
        val allowAltServerPackage = System.getProperty("lightSdk.allowAltServerPackage") == "true"
        val metadata = try {
            LightToolMetadata.parse(tomlFile, allowAltServerPackage)
        } catch (e: LightToolMetadataException) {
            throw GradleException("Light SDK: ${e.message}")
        }

        // A warning, not an error: the bundled examples and Light's core tools use these namespaces.
        if (LightToolPolicy.isReservedToolId(metadata.toolId)) {
            project.logger.warn(
                "Light SDK: tool.id '${metadata.toolId}' is in a namespace reserved for Light " +
                        "(${LightToolPolicy.RESERVED_TOOL_ID_NAMESPACES.joinToString { "*.$it.*" }}). " +
                        "Change it in lighttool.toml (e.g. com.example.mytool) before registering your tool."
            )
        }

        project.extensions.extraProperties[CAPABILITIES_EXTRA] = metadata.capabilities

        metadata.capabilities
            .flatMap { LightToolPolicy.CAPABILITY_IMPLIED_DEPENDENCIES[it].orEmpty() }
            .forEach { project.dependencies.add("implementation", it) }

        // Generated manifest path. Anchored under build/ so a clean rebuild
        // always regenerates from current metadata.
        val generatedManifestDir = File(project.layout.buildDirectory.asFile.get(), "generated/light-sdk")
        val generatedManifest = File(generatedManifestDir, "AndroidManifest.xml")

        val app = project.extensions.getByType(ApplicationExtension::class.java)
        with(app) {
            namespace = metadata.toolId
            defaultConfig.applicationId = metadata.toolId
            defaultConfig.versionCode = metadata.versionCode
            defaultConfig.versionName = metadata.versionName
            sourceSets.getByName("main").manifest.srcFile(generatedManifest.path)
        }

        // Always (re)write the manifest at configure time so it's present
        // before AGP starts wiring up its tasks. Cheap; the file is tiny.
        generatedManifestDir.mkdirs()
        generatedManifest.writeText(ManifestGenerator.render(metadata))

        val ac = project.extensions.getByType(
            com.android.build.api.variant.ApplicationAndroidComponentsExtension::class.java
        )
        // finalizeDsl runs after the dev's build script body has evaluated
        // but before AGP creates variants from the DSL, so these settings win
        // over anything the script set. Doing this in afterEvaluate is too
        // late because AGP has already snapshotted the DSL into variants.
        ac.finalizeDsl { ext ->
            // AGP strips .so files only when an NDK is installed. Never
            // stripping keeps packaged bytes identical to the AAR's on every
            // host, which the signing service's native-library check needs.
            ext.packaging.jniLibs.keepDebugSymbols.add("**/*.so")

            val placeholders = ext.defaultConfig.manifestPlaceholders
            val declared = placeholders["sdkVersion"]
            if (declared != null && declared.toString() != SDK_VERSION) {
                project.logger.warn(
                    "Light SDK: overriding manifestPlaceholders[\"sdkVersion\"] = $declared " +
                            "with the SDK version this tool compiles against ($SDK_VERSION)"
                )
            }
            placeholders["sdkVersion"] = SDK_VERSION

            // The server-side builder passes the ABIs Light devices run
            // (-DlightSdk.abiFilters=arm64-v8a). Local builds keep every ABI
            // so x86_64 emulators still work.
            val abiFilters = System.getProperty("lightSdk.abiFilters")
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                .orEmpty()
            if (abiFilters.isNotEmpty()) {
                ext.defaultConfig.ndk.abiFilters.clear()
                ext.defaultConfig.ndk.abiFilters.addAll(abiFilters)
            }

            // -DlightSdk.unsigned=true (passed by the server-side builder):
            // with no signing config, AGP never wires a signing path into any
            // variant, so the APK comes out unsigned for the signing service.
            if (System.getProperty("lightSdk.unsigned") == "true") {
                ext.buildTypes.configureEach { bt ->
                    if (bt.signingConfig != null) {
                        project.logger.info(
                            "Light SDK: clearing signingConfig on buildType ${bt.name}"
                        )
                        bt.signingConfig = null
                    }
                }
            }
        }
    }

    private fun validate(project: Project) {
        val violations = mutableListOf<String>()
        val dependencyViolations = DependencyViolations()

        validateBuildScript(project, violations)
        validateSourceFiles(project, violations)
        validateDeclaredDependencies(project, dependencyViolations)
        if (project.name !in SDK_MODULES) {
            validateNoUserManifest(project, violations)
            validateNoJavaSources(project, violations)
        }

        formatViolations(violations, dependencyViolations.lines())?.let { throw GradleException(it) }

        registerResolvedDependencyCheck(project)
    }

    /**
     * Parse the build script file and reject disallowed plugins, buildscript blocks,
     * resolutionStrategy, and other dangerous constructs.
     */
    private fun validateBuildScript(project: Project, violations: MutableList<String>) {
        val buildFile = project.buildFile
        if (!buildFile.exists()) return
        val isConsumer = project.name !in SDK_MODULES
        findBuildScriptViolations(buildFile.readText(), isConsumer).forEach {
            violations.add("  $it")
        }
    }

    /**
     * The plugin generates the AndroidManifest.xml from lighttool.toml. A
     * hand-written src/main/AndroidManifest.xml would be silently overridden,
     * so reject it loudly instead of letting devs think their edits matter.
     */
    private fun validateNoUserManifest(project: Project, violations: MutableList<String>) {
        val manifest = project.projectDir.resolve("src/main/AndroidManifest.xml")
        if (manifest.isFile) {
            violations.add(
                "  src/main/AndroidManifest.xml is not allowed — declare your tool's" +
                        " metadata and permissions in lighttool.toml"
            )
        }
    }

    private fun validateNoJavaSources(project: Project, violations: MutableList<String>) {
        findJavaSourceViolations(project.projectDir.resolve("src"), project.projectDir)
            .forEach { violations.add("  $it") }
    }

    /**
     * Scan user source files for blocked imports and code patterns.
     */
    private fun validateSourceFiles(project: Project, violations: MutableList<String>) {
        // Only scan consumer projects, not the SDK itself
        if (project.name in SDK_MODULES) return

        val srcDirs = project.projectDir.resolve("src")
        if (!srcDirs.exists()) return
        @Suppress("UNCHECKED_CAST")
        val capabilities = project.extensions.extraProperties.properties[CAPABILITIES_EXTRA]
            as? List<String> ?: emptyList()

        srcDirs.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(project.projectDir).path
                file.readLines().forEachIndexed { index, line ->
                    findSourceLineViolations(line, capabilities).forEach { msg ->
                        violations.add("  $relativePath:${index + 1}: $msg")
                    }
                }
            }
    }

    private fun isInternalConfig(name: String): Boolean {
        return INTERNAL_CONFIG_PREFIXES.any { name.startsWith(it) }
    }

    /**
     * KSP exposes one declarable + many variant configurations (ksp,
     * kspDebug, kspRelease, kspAndroidTest, ...). All of them feed
     * generated Kotlin into the APK and need the processor allowlist.
     * KSP's own internal classpath uses `kspPlugin*` and is excluded by
     * [INTERNAL_CONFIG_PREFIXES].
     */
    private fun isKspConfig(name: String): Boolean = name.startsWith("ksp")

    /**
     * Returns the on-disk location of this plugin jar (or classes dir during
     * dev/test). Used to allowlist the file dep we self-add to `ksp(...)`.
     */
    private fun ownPluginJar(): File? = try {
        this::class.java.protectionDomain?.codeSource?.location
            ?.let { File(it.toURI()).canonicalFile }
    } catch (_: Throwable) {
        null
    }

    /**
     * Check all declarable configurations for disallowed dependencies.
     * Catches: direct disallowed deps, file/jar deps, custom configurations.
     */
    private fun validateDeclaredDependencies(project: Project, violations: DependencyViolations) {
        val pluginJar = ownPluginJar()

        project.configurations
            .filter { it.isCanBeDeclared && !isInternalConfig(it.name) }
            .forEach { config ->
                val isKsp = isKspConfig(config.name)
                config.dependencies.forEach { dep ->
                    if (dep is FileCollectionDependency) {
                        // We self-add the plugin jar to `ksp` for the registry
                        // processor. Allow exactly that file; reject anything
                        // else, since file deps bypass coordinate validation.
                        if (isKsp && pluginJar != null &&
                            dep.files.files.all { it.canonicalFile == pluginJar }
                        ) {
                            return@forEach
                        }
                        violations.add(config.name, "file dependency not allowed (${dep.files.files.joinToString { it.name }})")
                        return@forEach
                    }

                    if (dep is ProjectDependency) return@forEach

                    val group = dep.group ?: return@forEach
                    if (isKsp) {
                        if (!isAllowedKspProcessor(group, dep.name)) {
                            violations.add(config.name, "${group}:${dep.name}:${dep.version ?: "?"} (KSP processor not allowed)")
                        }
                    } else {
                        if (!isAllowedCoordinate(group, dep.name)) {
                            violations.add(config.name, "${group}:${dep.name}:${dep.version ?: "?"}")
                        }
                    }

                    declaredVersions(dep).mapNotNull(::findVersionViolation).distinct().forEach {
                        violations.add(config.name, "${group}:${dep.name}: $it")
                    }
                }
            }
    }

    private fun declaredVersions(dep: Dependency): List<String?> =
        if (dep is ExternalModuleDependency) {
            with(dep.versionConstraint) { listOf(requiredVersion, strictVersion, preferredVersion) }
        } else {
            listOf(dep.version)
        }

    /**
     * Validate resolved dependency graphs to detect substitution attacks.
     * Runs as a task so resolution happens at execution time, not while
     * configuring. Test configurations never reach the APK and are skipped.
     */
    private fun registerResolvedDependencyCheck(project: Project) {
        val task = project.tasks.register(
            "lightSdkValidateDependencies",
            ValidateResolvedDependenciesTask::class.java,
        ) { task ->
            project.configurations
                .filter { it.isCanBeResolved && !isInternalConfig(it.name) && !isTestConfig(it.name) }
                .forEach { task.resolutionRoots[it.name] = it.incoming.resolutionResult.rootComponent }
        }
        project.tasks.matching { it.name == "preBuild" }.configureEach { it.dependsOn(task) }
    }
}
