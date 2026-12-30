package com.thelightphone.plugin

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LowLevelAudioCapabilityTest {
    private val withCapability = listOf(LightToolPolicy.LOW_LEVEL_AUDIO)

    private fun violations(line: String, capabilities: List<String> = emptyList()) =
        LightSdkPlugin.findSourceLineViolations(line, capabilities)

    @Test
    fun `low-level-audio is declarable and emits its marker`() {
        assertTrue(LightToolPolicy.LOW_LEVEL_AUDIO in LightToolPolicy.ALLOWED_CAPABILITIES)
        assertEquals(
            "com.thelightphone.sdk.CAPABILITY_LOW_LEVEL_AUDIO",
            LightToolPolicy.capabilityMarker(LightToolPolicy.LOW_LEVEL_AUDIO),
        )
    }

    @Test
    fun `AudioTrack needs the capability`() {
        assertTrue(violations("import android.media.AudioTrack").any { "low-level-audio" in it })
        assertTrue(
            violations("val rate = android.media.AudioTrack.getNativeOutputSampleRate(3)")
                .any { "low-level-audio" in it }
        )
    }

    @Test
    fun `AudioTrack constants are allowed with the capability`() {
        assertEquals(emptyList(), violations("import android.media.AudioTrack", withCapability))
        assertEquals(
            emptyList(),
            violations("setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)", withCapability),
        )
        assertEquals(
            emptyList(),
            violations("val track = lightContext.buildAudioTrack(LightAudioUsage.Music) {", withCapability),
        )
    }

    @Test
    fun `constructing AudioTrack is blocked even with the capability`() {
        listOf(
            "val b = AudioTrack.Builder()",
            "val b = AudioTrack . Builder ()",
            "val b = android.media.AudioTrack.Builder()",
            "val t = AudioTrack(attributes, format, size, mode, session)",
        ).forEach { line ->
            assertTrue(
                violations(line, withCapability).any { "buildAudioTrack" in it },
                "expected a construction violation for: $line",
            )
        }
    }

    @Test
    fun `the SDK's own track types are not mistaken for AudioTrack`() {
        assertEquals(emptyList(), violations("val t: LightAudioTrack = buildAudioTrack(usage) { }"))
    }

    @Test
    fun `aliasing AudioTrack is blocked`() {
        assertTrue(
            violations("import android.media.AudioTrack as T", withCapability).any { "aliased" in it }
        )
    }

    @Test
    fun `platform players are blocked for every tool`() {
        listOf("MediaPlayer", "SoundPool", "ToneGenerator", "JetPlayer").forEach { name ->
            assertTrue(
                violations("import android.media.$name", withCapability).any { name in it },
                "expected $name import to be blocked",
            )
            assertTrue(
                violations("val p = android.media.$name()", withCapability).any { name in it },
                "expected qualified $name to be blocked",
            )
        }
        assertTrue(violations("import android.media.SoundPool.Builder").any { "SoundPool" in it })
    }

    @Test
    fun `the android media wildcard import is blocked`() {
        assertTrue(violations("import android.media.*", withCapability).isNotEmpty())
    }

    @Test
    fun `unrelated android media imports stay allowed`() {
        assertEquals(emptyList(), violations("import android.media.AudioFormat"))
        assertEquals(emptyList(), violations("import android.media.AudioTimestamp"))
        assertEquals(emptyList(), violations("import android.media.AudioManager"))
    }
}
