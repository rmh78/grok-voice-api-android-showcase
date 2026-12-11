package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInspectorModelTest {
    @Test
    fun connectedAndSpeakingIsListening() {
        assertEquals(
            "Listening",
            inspectorLiveState(isConnected = true, isSpeakActive = true).label,
        )
    }

    @Test
    fun connectedWithoutSpeakIsMuted() {
        assertEquals(
            "Muted",
            inspectorLiveState(isConnected = true, isSpeakActive = false).label,
        )
    }

    @Test
    fun disconnectedWinsEvenIfSpeakIsStillSet() {
        assertEquals(
            "Disconnected",
            inspectorLiveState(isConnected = false, isSpeakActive = false).label,
        )
        assertEquals(
            "Disconnected",
            inspectorLiveState(isConnected = false, isSpeakActive = true).label,
        )
    }

    @Test
    fun meterUsesAStudioBarCount() {
        assertTrue(InspectorMeterBarCount in 16..20)
    }

    @Test
    fun zeroLevelLightsNoBars() {
        assertEquals(0, activeMeterBars(0f, 18))
        assertEquals(0, activeMeterBars(0f, InspectorMeterBarCount))
    }

    @Test
    fun midLevelsLightAProportionalBarCount() {
        assertEquals(9, activeMeterBars(0.5f, 18))
        assertEquals(8, activeMeterBars(0.5f, 16))
        assertEquals(10, activeMeterBars(0.5f, 20))
        assertEquals(4, activeMeterBars(0.25f, 16))
        assertEquals(5, activeMeterBars(0.25f, 18))
    }

    @Test
    fun fullLevelLightsEveryBar() {
        assertEquals(16, activeMeterBars(1f, 16))
        assertEquals(18, activeMeterBars(1f, 18))
        assertEquals(20, activeMeterBars(1f, 20))
        assertEquals(InspectorMeterBarCount, activeMeterBars(1f, InspectorMeterBarCount))
    }

    @Test
    fun outOfRangeLevelsAndBarCountsClamp() {
        assertEquals(0, activeMeterBars(-0.4f, 18))
        assertEquals(18, activeMeterBars(1.8f, 18))
        assertEquals(0, activeMeterBars(Float.NEGATIVE_INFINITY, 18))
        assertEquals(18, activeMeterBars(Float.POSITIVE_INFINITY, 18))
        assertEquals(0, activeMeterBars(Float.NaN, 18))
        assertEquals(0, activeMeterBars(0.5f, 0))
        assertEquals(0, activeMeterBars(1f, -4))
        assertEquals(0f, clampedMeterLevel(Float.NaN), 0f)
        assertEquals(0f, clampedMeterLevel(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(1f, clampedMeterLevel(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, clampedMeterLevel(-0.2f), 0f)
        assertEquals(1f, clampedMeterLevel(1.4f), 0f)
    }

    @Test
    fun partialBarFillsOnlyTheLeadingEdge() {
        assertEquals(1f, meterBarFill(0.5f, 8, 18), 0f)
        assertEquals(0f, meterBarFill(0.5f, 9, 18), 0f)
        assertEquals(0.5f, meterBarFill(0.25f, 4, 18), 0f)
        assertEquals(0f, meterBarFill(0.25f, -1, 18), 0f)
        assertEquals(0f, meterBarFill(1f, 0, 0), 0f)
    }

    @Test
    fun readyToSpeakStatusShowsTheSessionBadge() {
        assertEquals(
            InspectorStatusLine(message = "Ready to speak", sessionBadge = "session b45c68ce"),
            inspectorStatusLine(voiceStatus("Ready to speak", "b45c68ce")),
        )
    }

    @Test
    fun voiceErrorSuffixShowsTheSessionBadge() {
        assertEquals(
            InspectorStatusLine(
                message = "Microphone permission is missing",
                sessionBadge = "session b45c68ce",
            ),
            inspectorStatusLine(voiceError("Microphone permission is missing", "b45c68ce")),
        )
    }

    @Test
    fun disconnectedStatusDropsTheRepeatedWord() {
        assertEquals(
            null,
            inspectorStatusDisplay(
                InspectorLiveState.Disconnected,
                inspectorStatusLine("Disconnected"),
            ),
        )
        assertEquals(
            null,
            inspectorStatusDisplay(
                InspectorLiveState.Disconnected,
                inspectorStatusLine("disconnected"),
            ),
        )
    }

    @Test
    fun disconnectedStatusKeepsTheSessionBadge() {
        assertEquals(
            InspectorStatusDisplay(message = null, sessionBadge = "session b45c68ce"),
            inspectorStatusDisplay(
                InspectorLiveState.Disconnected,
                inspectorStatusLine(voiceStatus("Disconnected", "b45c68ce")),
            ),
        )
    }

    @Test
    fun realStatusMessagesStayVisible() {
        assertEquals(
            InspectorStatusDisplay(message = "Ready to speak", sessionBadge = "session b45c68ce"),
            inspectorStatusDisplay(
                InspectorLiveState.Listening,
                inspectorStatusLine(voiceStatus("Ready to speak", "b45c68ce")),
            ),
        )
        assertEquals(
            InspectorStatusDisplay(message = "Connecting\u2026", sessionBadge = null),
            inspectorStatusDisplay(
                InspectorLiveState.Disconnected,
                inspectorStatusLine("Connecting\u2026"),
            ),
        )
        assertEquals(
            InspectorStatusDisplay(message = "rate limit", sessionBadge = "session b45c68ce"),
            inspectorStatusDisplay(
                InspectorLiveState.Disconnected,
                inspectorStatusLine(voiceError("rate limit", "b45c68ce")),
            ),
        )
        assertEquals(
            InspectorStatusDisplay(message = "Disconnected", sessionBadge = null),
            inspectorStatusDisplay(
                InspectorLiveState.Muted,
                inspectorStatusLine("Disconnected"),
            ),
        )
    }

    @Test
    fun releaseStatusHasNoSessionBadge() {
        assertEquals(
            InspectorStatusLine(message = "Disconnected", sessionBadge = null),
            inspectorStatusLine("Disconnected"),
        )
        assertEquals(
            InspectorStatusLine(message = "Ready to speak", sessionBadge = null),
            inspectorStatusLine(voiceStatus("Ready to speak", null)),
        )
        assertEquals(
            InspectorStatusLine(message = "rate limit", sessionBadge = null),
            inspectorStatusLine(voiceError("rate limit", null)),
        )
    }

    @Test
    fun statusThatMentionsSessionWithoutTheSuffixStaysIntact() {
        assertEquals(
            InspectorStatusLine(message = "session update failed", sessionBadge = null),
            inspectorStatusLine("session update failed"),
        )
        assertEquals(
            InspectorStatusLine(message = "rate limit (try again)", sessionBadge = null),
            inspectorStatusLine("rate limit (try again)"),
        )
    }

    @Test
    fun listeningYouHintInvitesSpeech() {
        assertEquals(
            "Say something to navigate or analyze the screen\u2026",
            transcriptHint(TranscriptRole.You, InspectorLiveState.Listening),
        )
    }

    @Test
    fun sessionPillConnectsUntilTheSessionIsUp() {
        assertEquals(
            InspectorPill(
                label = "Connect",
                enabled = true,
                emphasis = InspectorPillEmphasis.Primary,
            ),
            inspectorSessionPill(isConnected = false),
        )
        assertEquals(
            InspectorPill(
                label = "Disconnect",
                enabled = true,
                emphasis = InspectorPillEmphasis.Tonal,
            ),
            inspectorSessionPill(isConnected = true),
        )
    }

    @Test
    fun micPillMutesWhileListeningAndUnmutesWhileQuiet() {
        assertEquals(
            InspectorPill(
                label = "Mute",
                enabled = true,
                emphasis = InspectorPillEmphasis.Tonal,
            ),
            inspectorMicPill(isConnected = true, isSpeakActive = true),
        )
        assertEquals(
            InspectorPill(
                label = "Unmute",
                enabled = true,
                emphasis = InspectorPillEmphasis.Accent,
            ),
            inspectorMicPill(isConnected = true, isSpeakActive = false),
        )
    }

    @Test
    fun micPillStaysDisabledUntilConnected() {
        assertEquals(
            InspectorPill(
                label = "Unmute",
                enabled = false,
                emphasis = InspectorPillEmphasis.Tonal,
            ),
            inspectorMicPill(isConnected = false, isSpeakActive = false),
        )
        assertEquals(
            InspectorPill(
                label = "Mute",
                enabled = false,
                emphasis = InspectorPillEmphasis.Tonal,
            ),
            inspectorMicPill(isConnected = false, isSpeakActive = true),
        )
    }

    @Test
    fun lastToolPillShowsNoneUntilANameExists() {
        assertEquals(LastToolPill(text = "None", present = false), lastToolPill(""))
        assertEquals(LastToolPill(text = "None", present = false), lastToolPill("   "))
        assertEquals(
            LastToolPill(text = "navigate_to_screen", present = true),
            lastToolPill("navigate_to_screen"),
        )
    }
}
