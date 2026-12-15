import com.thelightphone.sdk.server.AudioVolumeRouting
import com.thelightphone.sdk.server.LightVolumeTarget
import com.thelightphone.sdk.server.volumeTargetForUsage
import kotlin.test.*

class AudioVolumeRoutingTest {
    @Test
    fun `usages map to media or alarm`() {
        assertEquals(LightVolumeTarget.Media, volumeTargetForUsage("Music"))
        assertEquals(LightVolumeTarget.Media, volumeTargetForUsage("Speech"))
        assertEquals(LightVolumeTarget.Media, volumeTargetForUsage("VoiceCall"))
        assertEquals(LightVolumeTarget.Alarm, volumeTargetForUsage("Alarm"))
        assertNull(volumeTargetForUsage("Ringtone"))
        assertNull(volumeTargetForUsage("music"))
    }

    @Test
    fun `a uid without reports has no target`() {
        assertNull(AudioVolumeRouting().targetFor(10_001))
    }

    @Test
    fun `the last report wins`() {
        val routing = AudioVolumeRouting()
        assertTrue(routing.report(10_001, "Music"))
        assertTrue(routing.report(10_001, "Alarm"))
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(10_001))
    }

    @Test
    fun `an unknown usage is ignored and keeps the previous target`() {
        val routing = AudioVolumeRouting()
        routing.report(10_001, "Speech")
        assertFalse(routing.report(10_001, "Ringtone"))
        assertEquals(LightVolumeTarget.Media, routing.targetFor(10_001))
    }

    @Test
    fun `reports are kept per uid`() {
        val routing = AudioVolumeRouting()
        routing.report(10_001, "Alarm")
        routing.report(10_002, "Music")
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(10_001))
        assertEquals(LightVolumeTarget.Media, routing.targetFor(10_002))
        assertNull(routing.targetFor(10_003))
    }
}

class AudioVolumeRoutingMarkerTest {
    @Test
    fun `low-level audio without a report means media`() {
        val routing = AudioVolumeRouting()
        routing.setLowLevelAudio(10_001, true)
        assertEquals(LightVolumeTarget.Media, routing.targetFor(10_001))
    }

    @Test
    fun `a report beats the low-level audio default`() {
        val routing = AudioVolumeRouting()
        routing.setLowLevelAudio(10_001, true)
        routing.report(10_001, "Alarm")
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(10_001))
    }

    @Test
    fun `dropping the capability drops the default`() {
        val routing = AudioVolumeRouting()
        routing.setLowLevelAudio(10_001, true)
        routing.setLowLevelAudio(10_001, false)
        assertNull(routing.targetFor(10_001))
    }
}
