import com.thelightphone.sdk.server.AudioVolumeRouting
import com.thelightphone.sdk.server.LightVolumeTarget
import com.thelightphone.sdk.server.volumeTargetForUsage
import kotlin.test.*

private const val UID = 10_001
private const val PID = 4_242

class AudioVolumeRoutingTest {
    private var now = 1_000_000L
    private val routing = AudioVolumeRouting(clock = { now })

    @Test
    fun `usages map to media, alarm or call`() {
        assertEquals(LightVolumeTarget.Media, volumeTargetForUsage("Music"))
        assertEquals(LightVolumeTarget.Media, volumeTargetForUsage("Speech"))
        assertEquals(LightVolumeTarget.Call, volumeTargetForUsage("VoiceCall"))
        assertEquals(LightVolumeTarget.Alarm, volumeTargetForUsage("Alarm"))
        assertNull(volumeTargetForUsage("Ringtone"))
        assertNull(volumeTargetForUsage("music"))
    }

    @Test
    fun `a uid without reports has no target`() {
        assertNull(routing.targetFor(UID))
    }

    @Test
    fun `the last report wins`() {
        assertTrue(routing.report(UID, PID, "Music"))
        assertTrue(routing.report(UID, PID, "Alarm"))
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(UID))
    }

    @Test
    fun `an unknown usage is ignored and keeps the previous target`() {
        routing.report(UID, PID, "Speech")
        assertFalse(routing.report(UID, PID, "Ringtone"))
        assertEquals(LightVolumeTarget.Media, routing.targetFor(UID))
    }

    @Test
    fun `reports are kept per uid`() {
        routing.report(UID, PID, "Alarm")
        routing.report(10_002, 4_343, "Music")
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(UID))
        assertEquals(LightVolumeTarget.Media, routing.targetFor(10_002))
        assertNull(routing.targetFor(10_003))
    }

    @Test
    fun `an active target does not expire`() {
        routing.report(UID, PID, "Music")
        now += 60 * 60_000L
        assertEquals(LightVolumeTarget.Media, routing.targetFor(UID))
    }

    @Test
    fun `an idle uid keeps its target for the grace period, then has none`() {
        routing.report(UID, PID, "Alarm")
        now += 30_000L
        assertTrue(routing.report(UID, PID, null))
        now += AudioVolumeRouting.IDLE_GRACE_MS - 1
        assertEquals(LightVolumeTarget.Alarm, routing.targetFor(UID))
        now += 1
        assertNull(routing.targetFor(UID))
    }

    @Test
    fun `repeated idle reports do not extend the grace period`() {
        routing.report(UID, PID, "Music")
        routing.report(UID, PID, null)
        now += 4_000L
        routing.report(UID, PID, null)
        now += 1_000L
        assertNull(routing.targetFor(UID))
    }

    @Test
    fun `audio starting again ends the grace period`() {
        routing.report(UID, PID, "Music")
        routing.report(UID, PID, null)
        now += 3_000L
        routing.report(UID, PID, "Music")
        now += 60_000L
        assertEquals(LightVolumeTarget.Media, routing.targetFor(UID))
    }

    @Test
    fun `idle without an earlier report records nothing`() {
        assertTrue(routing.report(UID, PID, null))
        assertNull(routing.targetFor(UID))
    }

    @Test
    fun `keys from the reporting process keep its target`() {
        routing.report(UID, PID, "Music")
        routing.keyFrom(UID, PID)
        assertEquals(LightVolumeTarget.Media, routing.targetFor(UID))
    }

    @Test
    fun `keys from a new process drop a dead process's target`() {
        routing.report(UID, PID, "Music")
        routing.keyFrom(UID, PID + 1)
        assertNull(routing.targetFor(UID))
    }

    @Test
    fun `an idle report from another process is ignored`() {
        routing.report(UID, PID, "Music")
        routing.report(UID, PID + 1, null)
        now += 60_000L
        assertEquals(LightVolumeTarget.Media, routing.targetFor(UID))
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
        routing.report(10_001, 4_242, "Alarm")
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
