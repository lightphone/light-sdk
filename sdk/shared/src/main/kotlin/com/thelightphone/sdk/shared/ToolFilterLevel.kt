package com.thelightphone.sdk.shared

/**
 * Which APKs LightOS admits for installation or update, from strictest to most permissive.
 * Tightening this setting does not revoke a matching admission for an installed APK.
 *
 * Persisted two ways, so neither may change for an existing constant: hosts store the level by
 * ordinal (settings, the LightOS JS bridge), and admission records store it by name. Append new
 * levels only at the end.
 */
enum class ToolFilterLevel {
    // Do not admit third-party APKs.
    ExcludeAllApks,

    // Require a Light-signed build listed in the current bundle.
    AllowLightApprovedApks,

    // Require a Light-signed build, whether or not it is listed in the bundle.
    AllowLightSignedApks,

    // Admit APKs without requiring Light provenance or bundle approval.
    AllowAllApks,
}
