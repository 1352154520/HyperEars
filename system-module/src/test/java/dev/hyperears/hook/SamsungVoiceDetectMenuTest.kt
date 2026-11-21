package dev.hyperears.hook

import dev.hyperears.integration.DeviceLifecycle
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.SamsungBudsSettingsFeatureState
import dev.hyperears.integration.SamsungControlRequest
import dev.hyperears.integration.SamsungTouchAction
import dev.hyperears.integration.SystemProfileState
import dev.hyperears.integration.withFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungVoiceDetectMenuTest {
    private val feature = SamsungBudsSettingsFeatureState(
        equalizerEnabled = false,
        equalizerPreset = 0,
        touchpadLocked = true,
        singleTapEnabled = true,
        doubleTapEnabled = true,
        tripleTapEnabled = true,
        touchHoldEnabled = true,
        doubleTapCallEnabled = true,
        touchHoldCallEnabled = true,
        touchHoldLeftAction = SamsungTouchAction.NOISE_CONTROL,
        touchHoldRightAction = SamsungTouchAction.NOISE_CONTROL,
        ambientVolume = 1,
        voiceDetectEnabled = false,
        noiseControlsWithOneEarbud = false,
        seamlessConnectionEnabled = false,
        outsideDoubleTapEnabled = false,
        sidetoneEnabled = false,
        extraHighAmbientEnabled = false,
    )
    private val connected = EarbudState(lifecycle = DeviceLifecycle(SystemProfileState.CONNECTED))

    @Test
    fun voiceDetectIsIndependentOfTheTouchMasterSwitch() {
        val current = connected.withFeature(feature)
        val rendered = SamsungVoiceDetectToggleSpec.render(current)
        assertTrue(rendered.available)
        assertTrue(rendered.enabled)
        assertFalse(rendered.checked)
        assertEquals(SamsungControlRequest.SetVoiceDetect(true), SamsungVoiceDetectToggleSpec.request(current, true))
        assertNull(SamsungVoiceDetectToggleSpec.request(current, false))
    }

    @Test
    fun unavailableOrDisconnectedVoiceDetectDoesNotSendCommands() {
        val unsupported = connected.withFeature(feature.copy(voiceDetectSupported = false))
        assertFalse(SamsungVoiceDetectToggleSpec.render(unsupported).available)
        assertNull(SamsungVoiceDetectToggleSpec.request(unsupported, true))
        assertFalse(SamsungVoiceDetectToggleSpec.render(connected).available)
        val disconnected = EarbudState().withFeature(feature)
        assertFalse(SamsungVoiceDetectToggleSpec.render(disconnected).enabled)
        assertNull(SamsungVoiceDetectToggleSpec.request(disconnected, true))
    }
}
