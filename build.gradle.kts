plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

val sdkVersion = providers.gradleProperty("sdkVersion").get()
val jitpack = providers.gradleProperty("lightSdk.jitpack").orNull == "true"
group = providers.gradleProperty(if (jitpack) "sdkJitPackGroup" else "sdkGroup").get()
version = if (jitpack) "v$sdkVersion" else sdkVersion

ext["compileSdk"] = 36
ext["minSdk"] = 34
ext["targetSdk"] = 34
ext["jvmTarget"] = "17"
ext["lintVersion"] = "31.12.3"

val localProperties = java.util.Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

subprojects {
    group = rootProject.group
    version = rootProject.version

    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(gradle.includedBuild("plugin").task(":check"))
    }

    // Keep the existing GitHub Packages artifacts during consumer migration.
    // New artifacts (the client and the separately packaged plugin) use JitPack.
    if (!jitpack && path != ":sdk:client") {
        afterEvaluate {
            plugins.withId("maven-publish") {
                extensions.configure<PublishingExtension> {
                    repositories {
                        maven {
                            name = "GitHubPackages"
                            url = uri("https://maven.pkg.github.com/lightphone/light-sdk")
                            credentials {
                                username = localProperties.getProperty("gpr.user") ?: System.getenv("GITHUB_ACTOR")
                                password = localProperties.getProperty("gpr.key") ?: System.getenv("GITHUB_TOKEN")
                            }
                        }
                    }
                }
            }
        }
    }
}
