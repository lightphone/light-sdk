package com.thelightphone.sdk.shared

import com.thelightphone.sdk.audio.LightAudioUsage
import com.thelightphone.sdk.shared.LightServiceMethod.ReportAudioUsage
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ReportAudioUsageTest {

    @Test
    fun `usage is sent by name`() {
        assertEquals(
            """{"usage":"VoiceCall"}""",
            ReportAudioUsage.encodeRequest(ReportAudioUsage.Request(LightAudioUsage.VoiceCall)),
        )
        assertEquals(
            ReportAudioUsage.Request(LightAudioUsage.Music),
            ReportAudioUsage.decodeRequest("""{"usage":"Music"}"""),
        )
    }

    @Test
    fun `no usage is sent as an empty request`() {
        val json = ReportAudioUsage.encodeRequest(ReportAudioUsage.Request(null))
        assertNull(ReportAudioUsage.decodeRequest(json).usage)
    }

    @Test
    fun `a usage added after this build is rejected`() {
        assertFailsWith<SerializationException> {
            ReportAudioUsage.decodeRequest("""{"usage":"Ringtone"}""")
        }
    }
}
