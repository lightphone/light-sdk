package com.thelightphone.sdk.audio

import kotlinx.serialization.Serializable

/**
 * Describes how the platform should classify, process, and prioritize audio.
 *
 * Sent to LightOS by name, so values may be added but never renamed or removed.
 */
@Serializable
enum class LightAudioUsage {
    /**
     * Music or other continuous media. Maps to media usage with music content,
     * so playback follows media volume/focus policy and the platform may apply
     * music-oriented processing.
     */
    Music,
    /**
     * Spoken media such as podcasts or narration. Maps to media usage with
     * speech content: it shares media volume/focus policy with [Music], while
     * allowing the platform to select speech-oriented processing.
     */
    Speech,
    /**
     * Alarm or timer sonification. Maps to alarm usage, selecting alarm volume
     * and focus policy. Exact interruption behavior remains device-controlled.
     */
    Alarm,
    /**
     * Voice communication such as a VoIP call. Maps to voice-communication
     * usage with speech content, giving the platform a routing and processing
     * hint for conversational audio. Actual routing remains device-controlled.
     */
    VoiceCall
}
