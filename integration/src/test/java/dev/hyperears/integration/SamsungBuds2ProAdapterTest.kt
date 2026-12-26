package dev.hyperears.integration

import dev.hyperears.protocol.samsung.SamsungBudsCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungBuds2ProAdapterTest {
    @Test
    fun exactNameAndServiceUuidResolveBeforeStandardFallback() {
        val byName = EarbudAdapterRegistry.resolve(EarbudIdentity("Galaxy Buds2 Pro (1234)", true))
        assertEquals(SamsungBuds2ProAdapter.ID, byName?.id)
        val byCustomizedName = EarbudAdapterRegistry.resolve(
            EarbudIdentity("尚振雨 的 Buds2 Pro", true,
                serviceUuids = setOf(SamsungBuds2ProAdapter.BUDS2_PRO_UUID)),
        )
        assertEquals(SamsungBuds2ProAdapter.ID, byCustomizedName?.id)
        val byService = EarbudAdapterRegistry.resolve(
            EarbudIdentity("SM-R510", true, serviceUuids = setOf(SamsungBuds2ProAdapter.BUDS2_PRO_UUID)),
        )
        assertEquals(SamsungBuds2ProAdapter.ID, byService?.id)
    }

    @Test
    fun privateControlsUnlockOnlyAfterValidExtendedStatus() {
        val adapter = SamsungBuds2ProAdapter()
        assertFalse(adapter.supportsControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC)))
        assertEquals(null, adapter.miLinkCardPresentationId)

        val result = adapter.receive(extendedStatus())
        assertEquals(HandshakeResult.Ready, result.handshake)
        assertTrue(adapter.supportsControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC)))
        assertTrue(adapter.supportsControl(SamsungControlRequest.SetVoiceDetect(false)))
        assertEquals(SamsungMiLinkPresentationIds.BUDS2_PRO, adapter.miLinkCardPresentationId)
        assertNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
        assertEquals(100, adapter.runtimeState().battery.left.percent)
    }

    @Test
    fun noiseAndSettingsCommandsUseSamsungMessageIds() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        val noise = adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.TRANSPARENCY))
        assertTrue(noise.accepted)
        assertFalse(noise.stateChanged)
        assertEquals(NoiseMode.OFF, adapter.runtimeState().noiseMode)
        val noiseAck = adapter.receive(
            SamsungBudsCodec.packet(
                SamsungBudsCodec.UNIVERSAL_ACK,
                byteArrayOf(SamsungBudsCodec.NOISE_CONTROLS.toByte(), 2),
            ),
        )
        assertTrue(noiseAck.stateChanged)
        assertEquals(NoiseMode.TRANSPARENCY, adapter.runtimeState().noiseMode)
        assertEquals(SamsungBudsCodec.NOISE_CONTROLS, SamsungBudsCodec.parseFrame(noise.commands.single())?.id)
        val voice = adapter.executeControl(SamsungControlRequest.SetVoiceDetect(false))
        assertTrue(voice.accepted)
        assertFalse(voice.stateChanged)
        adapter.receive(
            SamsungBudsCodec.packet(
                SamsungBudsCodec.UNIVERSAL_ACK,
                byteArrayOf(SamsungBudsCodec.SET_DETECT_CONVERSATIONS.toByte(), 0),
            ),
        )
        assertFalse(
            requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
                .voiceDetectEnabled,
        )
        assertEquals(
            SamsungBudsCodec.SET_DETECT_CONVERSATIONS,
            SamsungBudsCodec.parseFrame(voice.commands.single())?.id,
        )
    }

    @Test
    fun touchLockUsesAdvancedBuds2ProPayloadAndWaitsForAck() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())

        val control = adapter.executeControl(SamsungControlRequest.SetTouchpadLock(true))
        val touchFrame = requireNotNull(SamsungBudsCodec.parseFrame(control.commands[0]))
        val outsideDoubleTapFrame = requireNotNull(SamsungBudsCodec.parseFrame(control.commands[1]))

        assertTrue(control.accepted)
        assertFalse(control.stateChanged)
        assertEquals(2, control.commands.size)
        assertEquals(SamsungBudsCodec.LOCK_TOUCHPAD, touchFrame.id)
        assertArrayEquals(byteArrayOf(0, 1, 1, 1, 1, 1, 1), touchFrame.payload)
        assertEquals(SamsungBudsCodec.OUTSIDE_DOUBLE_TAP, outsideDoubleTapFrame.id)
        assertArrayEquals(byteArrayOf(0), outsideDoubleTapFrame.payload)
        assertFalse(
            requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
                .touchpadLocked,
        )

        val acknowledgement = adapter.receive(
            SamsungBudsCodec.packet(
                SamsungBudsCodec.UNIVERSAL_ACK,
                byteArrayOf(SamsungBudsCodec.LOCK_TOUCHPAD.toByte(), 0, 1, 1, 1, 1, 1, 1),
            ),
        )
        assertTrue(acknowledgement.stateChanged)
        assertTrue(
            requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
                .touchpadLocked,
        )

        adapter.receive(
            SamsungBudsCodec.packet(
                SamsungBudsCodec.UNIVERSAL_ACK,
                byteArrayOf(SamsungBudsCodec.OUTSIDE_DOUBLE_TAP.toByte(), 0),
            ),
        )
        assertFalse(
            requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
                .outsideDoubleTapEnabled,
        )

        val unlock = adapter.executeControl(SamsungControlRequest.SetTouchpadLock(false))
        assertEquals(2, unlock.commands.size)
        assertArrayEquals(
            byteArrayOf(1, 1, 1, 1, 1, 1, 1),
            requireNotNull(SamsungBudsCodec.parseFrame(unlock.commands[0])).payload,
        )
        assertEquals(
            SamsungBudsCodec.OUTSIDE_DOUBLE_TAP,
            requireNotNull(SamsungBudsCodec.parseFrame(unlock.commands[1])).id,
        )
        assertArrayEquals(
            byteArrayOf(1),
            requireNotNull(SamsungBudsCodec.parseFrame(unlock.commands[1])).payload,
        )
    }

    @Test
    fun individualGesturesAndHoldActionsUseSamsungPayloads() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())

        val gesture = adapter.executeControl(
            SamsungControlRequest.SetTouchGesture(SamsungTouchGesture.DOUBLE_TAP, false),
        )
        val gestureFrame = requireNotNull(SamsungBudsCodec.parseFrame(gesture.commands.single()))
        assertEquals(SamsungBudsCodec.LOCK_TOUCHPAD, gestureFrame.id)
        assertArrayEquals(byteArrayOf(1, 1, 0, 1, 1, 1, 1), gestureFrame.payload)

        val actions = adapter.executeControl(
            SamsungControlRequest.SetTouchHoldActions(
                SamsungTouchAction.NOISE_CONTROL,
                SamsungTouchAction.VOLUME,
            ),
        )
        val actionFrame = requireNotNull(SamsungBudsCodec.parseFrame(actions.commands.first()))
        assertEquals(2, actions.commands.size)
        assertEquals(SamsungBudsCodec.SET_TOUCH_AND_HOLD_NOISE_CONTROLS,
            SamsungBudsCodec.parseFrame(actions.commands[1])?.id)
        assertEquals(SamsungBudsCodec.SET_TOUCHPAD_OPTION, actionFrame.id)
        assertArrayEquals(byteArrayOf(2, 3), actionFrame.payload)
        assertTrue(actions.stateChanged)
        assertTrue(
            requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
                .touchHoldActionsPending,
        )

        adapter.receive(extendedStatus())
        val whileWaiting = requireNotNull(
            adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>(),
        )
        assertEquals(SamsungTouchAction.NOISE_CONTROL, whileWaiting.touchHoldRightAction)
        assertEquals(SamsungTouchAction.VOLUME, whileWaiting.displayedRightAction)
        assertTrue(whileWaiting.touchHoldActionsPending)

        adapter.receive(
            SamsungBudsCodec.packet(
                SamsungBudsCodec.UNIVERSAL_ACK,
                byteArrayOf(SamsungBudsCodec.SET_TOUCHPAD_OPTION.toByte(), 2, 3),
            ),
        )
        val settings = requireNotNull(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
        assertEquals(SamsungTouchAction.NOISE_CONTROL, settings.touchHoldLeftAction)
        assertEquals(SamsungTouchAction.VOLUME, settings.touchHoldRightAction)
        assertFalse(settings.touchHoldActionsPending)
    }

    @Test
    fun noiseCyclesWriteBothSidesAndOnlyMatchingReportsConfirm() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        val request = SamsungControlRequest.SetTouchHoldNoiseCycles(
            SamsungNoiseCycle.ANC_AMBIENT, SamsungNoiseCycle.AMBIENT_OFF,
        )
        assertEquals(request, ControlRequestTransport.decode(ControlRequestTransport.encode(request)))
        val control = adapter.executeControl(request)
        assertTrue(control.accepted)
        assertArrayEquals(byteArrayOf(1, 1, 0, 0, 1, 1),
            SamsungBudsCodec.parseFrame(control.commands.single())?.payload)
        adapter.receive(extendedStatus())
        assertTrue(adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!.touchHoldCyclesPending)
        adapter.receive(SamsungBudsCodec.packet(SamsungBudsCodec.UNIVERSAL_ACK,
            byteArrayOf(0x79, 1, 1, 0, 0, 1, 1)))
        val state = adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!
        assertFalse(state.touchHoldCyclesPending)
        assertEquals(SamsungNoiseCycle.ANC_AMBIENT, state.touchHoldLeftCycle)
        assertEquals(SamsungNoiseCycle.AMBIENT_OFF, state.touchHoldRightCycle)
    }

    @Test
    fun reconnectUsesDeviceReadbackWithoutSendingCachedOrDefaultActions() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        adapter.executeControl(SamsungControlRequest.SetTouchHoldActions(
            SamsungTouchAction.VOICE_ASSISTANT, SamsungTouchAction.NOISE_CONTROL))
        adapter.resetProtocolSession()
        assertEquals(null, adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
        val payload = SamsungBudsCodec.parseFrame(extendedStatus())!!.payload.copyOf()
        payload[11] = 0x12
        payload[21] = 0x65
        adapter.receive(SamsungBudsCodec.packet(SamsungBudsCodec.EXTENDED_STATUS_UPDATED, payload))
        val state = adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!
        assertEquals(SamsungTouchAction.VOICE_ASSISTANT, state.touchHoldLeftAction)
        assertEquals(SamsungTouchAction.NOISE_CONTROL, state.touchHoldRightAction)
        assertEquals(SamsungNoiseCycle.ANC_AMBIENT, state.touchHoldLeftCycle)
        assertEquals(SamsungNoiseCycle.ANC_OFF, state.touchHoldRightCycle)
        assertFalse(state.touchHoldActionsPending)
        assertFalse(state.touchHoldCyclesPending)
    }

    @Test
    fun staleAndTruncatedAckCannotOverwriteNewActionAndPendingIsBounded() {
        var now = 0L
        val session = SamsungBuds2ProProtocolSession(elapsedMs = { now })
        session.offer(extendedStatus())
        session.encode(SamsungControlRequest.SetTouchHoldActions(
            SamsungTouchAction.VOICE_ASSISTANT, SamsungTouchAction.VOLUME))
        session.encode(SamsungControlRequest.SetTouchHoldActions(
            SamsungTouchAction.VOLUME, SamsungTouchAction.VOICE_ASSISTANT))
        assertTrue(session.offer(SamsungBudsCodec.packet(0x42, byteArrayOf(0x92.toByte(), 1))).isEmpty())
        val stale = session.offer(SamsungBudsCodec.packet(0x42, byteArrayOf(0x92.toByte(), 1, 3)))
            .filterIsInstance<ProtocolEvent.FeatureStateChanged>().single().state as SamsungBudsSettingsFeatureState
        assertEquals(SamsungTouchAction.VOICE_ASSISTANT, stale.touchHoldLeftAction)
        assertEquals(SamsungTouchAction.VOLUME, stale.displayedLeftAction)
        assertTrue(stale.touchHoldActionsPending)
        now = 90_001L
        val reported = session.offer(extendedStatus()).filterIsInstance<ProtocolEvent.FeatureStateChanged>()
            .map { it.state }.filterIsInstance<SamsungBudsSettingsFeatureState>().single()
        assertEquals(SamsungTouchAction.NOISE_CONTROL, reported.touchHoldLeftAction)
        assertFalse(reported.touchHoldActionsPending)
        assertTrue(reported.touchHoldActionsTimedOut)
        assertEquals(null, reported.requestedLeftAction)
    }

    @Test
    fun rapidGestureChangesMergeIntoTheNextCompleteTouchPayload() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())

        val single = adapter.executeControl(
            SamsungControlRequest.SetTouchGesture(SamsungTouchGesture.SINGLE_TAP, false),
        )
        val double = adapter.executeControl(
            SamsungControlRequest.SetTouchGesture(SamsungTouchGesture.DOUBLE_TAP, false),
        )

        assertArrayEquals(byteArrayOf(1, 0, 1, 1, 1, 1, 1),
            SamsungBudsCodec.parseFrame(single.commands.single())?.payload)
        assertArrayEquals(byteArrayOf(1, 0, 0, 1, 1, 1, 1),
            SamsungBudsCodec.parseFrame(double.commands.single())?.payload)
    }

    @Test
    fun knownSamsungModelsUseExactAdaptersAndRenamedSharedServiceUsesFamilyFallback() {
        val buds2 = EarbudAdapterRegistry.resolve(EarbudIdentity("Galaxy Buds2", true))!!
        assertEquals("samsung-galaxy-buds2", buds2.id)
        assertEquals(ControlAppCatalog.galaxyBuds2Manager, buds2.controlApps[1])
        val budsFe = EarbudAdapterRegistry.resolve(EarbudIdentity("Galaxy Buds FE", true))!!
        assertEquals("samsung-galaxy-buds-fe", budsFe.id)
        assertEquals(ControlAppCatalog.galaxyBudsFeManager, budsFe.controlApps[1])
        val renamed = EarbudAdapterRegistry.resolve(EarbudIdentity(
            "我的耳机", true, serviceUuids = setOf(SamsungBuds2ProAdapter.BUDS2_PRO_UUID),
        ))
        assertEquals("samsung-galaxy-buds-family", renamed?.id)
        assertEquals(listOf(ControlAppCatalog.galaxyWearable), renamed?.controlApps)
        renamed!!.receive(extendedStatus())
        assertTrue(renamed.supportsControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC)))
        assertEquals(null, renamed.runtimeState().features.get<SamsungBudsSettingsFeatureState>())
    }

    @Test
    fun changingSecondEarDoesNotMarkConfirmedFirstEarPending() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        adapter.executeControl(SamsungControlRequest.SetTouchHoldActions(
            SamsungTouchAction.VOICE_ASSISTANT, SamsungTouchAction.NOISE_CONTROL))
        var state = adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!
        assertTrue(state.leftActionPending)
        assertFalse(state.rightActionPending)
        adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x92.toByte(), 1, 2)))
        adapter.executeControl(SamsungControlRequest.SetTouchHoldActions(
            SamsungTouchAction.VOICE_ASSISTANT, SamsungTouchAction.VOICE_ASSISTANT))
        state = adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!
        assertFalse(state.leftActionPending)
        assertTrue(state.rightActionPending)
        adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x92.toByte(), 1, 1)))
        state = adapter.runtimeState().features.get<SamsungBudsSettingsFeatureState>()!!
        assertFalse(state.leftActionPending)
        assertFalse(state.rightActionPending)
    }

    @Test
    fun rapidUnlockRestoresVolumeTouchBeforeDisableAckArrives() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        adapter.executeControl(SamsungControlRequest.SetTouchpadLock(true))
        val unlock = adapter.executeControl(SamsungControlRequest.SetTouchpadLock(false))
        assertEquals(2, unlock.commands.size)
        assertArrayEquals(byteArrayOf(1),
            SamsungBudsCodec.parseFrame(unlock.commands.last())?.payload)
    }

    @Test
    fun repeatedLockDoesNotLoseOriginalVolumeTouchPreference() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus())
        adapter.executeControl(SamsungControlRequest.SetTouchpadLock(true))
        adapter.receive(SamsungBudsCodec.packet(SamsungBudsCodec.UNIVERSAL_ACK,
            byteArrayOf(SamsungBudsCodec.OUTSIDE_DOUBLE_TAP.toByte(), 0)))
        adapter.executeControl(SamsungControlRequest.SetTouchpadLock(true))
        val unlock = adapter.executeControl(SamsungControlRequest.SetTouchpadLock(false))
        assertEquals(2, unlock.commands.size)
        assertArrayEquals(byteArrayOf(1),
            SamsungBudsCodec.parseFrame(unlock.commands.last())?.payload)
    }

    @Test
    fun invalidSettingAcknowledgementsDoNotPublishConfirmedState() {
        val session = SamsungBuds2ProProtocolSession()
        session.offer(extendedStatus())
        val booleanCommands = listOf(
            SamsungBudsCodec.SET_DETECT_CONVERSATIONS,
            SamsungBudsCodec.SET_ANC_WITH_ONE_EARBUD,
            SamsungBudsCodec.SET_SEAMLESS_CONNECTION,
            SamsungBudsCodec.OUTSIDE_DOUBLE_TAP,
            SamsungBudsCodec.SET_SIDETONE,
            SamsungBudsCodec.EXTRA_HIGH_AMBIENT,
        )
        val invalidParameters = booleanCommands.map { it to byteArrayOf(2) } + listOf(
            SamsungBudsCodec.AMBIENT_VOLUME to byteArrayOf(4),
            SamsungBudsCodec.EQUALIZER to byteArrayOf(6),
            SamsungBudsCodec.LOCK_TOUCHPAD to byteArrayOf(1, 1, 2, 1, 1, 1, 1),
            SamsungBudsCodec.LOCK_TOUCHPAD to byteArrayOf(1, 1),
        )
        invalidParameters.forEach { (command, parameters) ->
            assertTrue("Invalid ACK for command $command must be ignored",
                session.offer(SamsungBudsCodec.packet(SamsungBudsCodec.UNIVERSAL_ACK,
                    byteArrayOf(command.toByte()) + parameters)).isEmpty())
        }
    }

    @Test fun inCaseBlocksNoiseButPreservesBatteryAndRefresh() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(inCaseStatus())
        assertEquals(100, adapter.runtimeState().battery.left.percent)
        assertTrue(adapter.snapshot().capabilities.battery)
        assertTrue(adapter.supportsControl(StandardControlRequest.Refresh))
        assertTrue(adapter.snapshot().capabilities.noiseControl)
        assertFalse(adapter.snapshot().noiseControlWritable)
        assertEquals(setOf(NoiseMode.ANC, NoiseMode.TRANSPARENCY, NoiseMode.OFF), adapter.snapshot().supportedNoiseModes)
        assertEquals(SamsungMiLinkPresentationIds.BUDS2_PRO, adapter.snapshot().presentationId)
        for (mode in listOf(NoiseMode.ANC, NoiseMode.TRANSPARENCY, NoiseMode.OFF)) {
            val request = StandardControlRequest.SetNoiseMode(mode)
            assertFalse(adapter.supportsControl(request))
            assertFalse(adapter.executeControl(request).accepted)
            assertTrue(adapter.protocolSession.encode(request).isEmpty())
        }
    }

    @Test fun placementOnlyChangesRepublishWithoutBatteryChanges() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus(single = false))
        val anc = StandardControlRequest.SetNoiseMode(NoiseMode.ANC)
        adapter.receive(shortStatus(0x11))
        assertTrue(adapter.receive(shortStatus(0x22)).stateChanged)
        assertFalse(adapter.supportsControl(anc))
        val blocked = adapter.snapshot()
        assertTrue(blocked.capabilities.noiseControl)
        assertFalse(blocked.noiseControlWritable)
        assertTrue(adapter.receive(shortStatus(0x11)).stateChanged)
        assertEquals(blocked.copy(noiseControlWritable = true), adapter.snapshot())
        assertTrue(adapter.executeControl(anc).accepted)
        assertEquals(SamsungMiLinkPresentationIds.BUDS2_PRO, adapter.snapshot().presentationId)
        assertTrue(adapter.snapshot().supportedNoiseModes.contains(NoiseMode.TRANSPARENCY))
    }

    @Test fun leftAndRightRespectSingleEarPreferenceAndAcknowledgements() {
        for (placement in listOf(0x10, 0x01, 0x12, 0x21, 0x13, 0x31)) {
            val adapter = SamsungBuds2ProAdapter()
            val anc = StandardControlRequest.SetNoiseMode(NoiseMode.ANC)
            adapter.receive(extendedStatus(placement, single = false))
            assertFalse(adapter.supportsControl(anc))
            adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x6F, 1)))
            assertTrue(adapter.supportsControl(anc))
            adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x6F, 0)))
            assertFalse(adapter.supportsControl(anc))
            adapter.receive(extendedStatus(placement, single = true))
            assertTrue(adapter.supportsControl(anc))
        }
    }

    @Test fun noWearUnknownChargingAndResetCannotReuseOldPermission() {
        val adapter = SamsungBuds2ProAdapter()
        val anc = StandardControlRequest.SetNoiseMode(NoiseMode.ANC)
        adapter.receive(extendedStatus())
        for (placement in listOf(0x00, 0x22, 0x33, 0x44, 0x1F, 0xFF)) {
            adapter.receive(shortStatus(placement))
            assertFalse(adapter.supportsControl(anc))
        }
        adapter.receive(shortStatus(0x11, 0x14))
        assertFalse(adapter.supportsControl(anc))
        adapter.receive(shortStatus(0x11))
        assertTrue(adapter.supportsControl(anc))
        adapter.resetProtocolSession()
        adapter.receive(SamsungBudsCodec.packet(0x77, byteArrayOf(0)))
        assertFalse(adapter.supportsControl(anc))
        adapter.receive(shortStatus(0x10))
        assertFalse(adapter.supportsControl(anc))
        adapter.receive(shortStatus(0x11))
        assertTrue(adapter.supportsControl(anc))
    }

    @Test fun dualWearReappliesConfirmedModeOnceForEitherSide() {
        for (side in listOf(0x10, 0x01)) for (mode in SamsungBudsCodec.NoiseMode.entries) {
            val adapter = SamsungBuds2ProAdapter()
            adapter.receive(extendedStatus(side))
            adapter.receive(SamsungBudsCodec.packet(SamsungBudsCodec.NOISE_CONTROLS_UPDATE,
                byteArrayOf(mode.wire.toByte())))
            val joined = adapter.receive(if (side == 0x10) shortStatus(0x11) else extendedStatus(mode = mode.wire))
            assertArrayEquals(SamsungBudsCodec.noiseModeCommand(mode), joined.commands.single())
            assertTrue(adapter.receive(extendedStatus()).commands.isEmpty())
        }
    }

    @Test fun dualWearUsesAckAndCancelsWhenSecondBudLeaves() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus(0x12))
        val mode = SamsungBudsCodec.NoiseMode.AMBIENT
        adapter.receive(SamsungBudsCodec.packet(0x42,
            byteArrayOf(SamsungBudsCodec.NOISE_CONTROLS.toByte(), mode.wire.toByte())))
        assertTrue(adapter.receive(shortStatus(0x11) + shortStatus(0x12)).commands.isEmpty())
        assertArrayEquals(SamsungBudsCodec.noiseModeCommand(mode),
            adapter.receive(shortStatus(0x11) + shortStatus(0x11)).commands.single())
    }

    @Test fun dualWearSkipsDisabledUnknownAndResetSessions() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus(0x10, single = false))
        assertTrue(adapter.receive(shortStatus(0x11)).commands.isEmpty())
        adapter.receive(extendedStatus(0x01))
        adapter.receive(shortStatus(0x00))
        assertTrue(adapter.receive(shortStatus(0x11)).commands.isEmpty())
        adapter.receive(extendedStatus(0x01))
        adapter.resetProtocolSession()
        adapter.receive(shortStatus(0x10))
        assertTrue(adapter.receive(shortStatus(0x11)).commands.isEmpty())
    }

    @Test fun joiningDuringUserCommandNeverRestoresPreviousMode() {
        val adapter = SamsungBuds2ProAdapter()
        adapter.receive(extendedStatus(0x10, mode = 1))
        assertTrue(adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.TRANSPARENCY)).accepted)
        adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x78, 1)))
        assertTrue(adapter.receive(shortStatus(0x11)).commands.isEmpty())
        adapter.receive(SamsungBudsCodec.packet(0x42, byteArrayOf(0x78, 2)))
        assertEquals(NoiseMode.TRANSPARENCY, adapter.runtimeState().noiseMode)
        adapter.receive(shortStatus(0x10))
        assertArrayEquals(SamsungBudsCodec.noiseModeCommand(SamsungBudsCodec.NoiseMode.AMBIENT),
            adapter.receive(shortStatus(0x11)).commands.single())
    }

    @Test fun newerReportSupersedesQueuedSync() {
        for (report in listOf(shortStatus(0x11) + SamsungBudsCodec.packet(0x77, byteArrayOf(2)),
            extendedStatus(0x11, mode = 2))) {
            val adapter = SamsungBuds2ProAdapter()
            adapter.receive(extendedStatus(0x01, mode = 1))
            assertTrue(adapter.receive(report).commands.isEmpty())
            assertEquals(NoiseMode.TRANSPARENCY, adapter.runtimeState().noiseMode)
        }
    }

    @Test fun missingPercentDoesNotMeanDisconnected() {
        val adapter = SamsungBuds2ProAdapter()
        for (pos in listOf(0x11, 0x13, 0x00, 0x1F, 0x10)) {
            adapter.receive(SamsungBudsCodec.packet(0x60,
                byteArrayOf(1, 90, -1, 1, 0, pos.toByte(), 71, 0)))
            val state = EarbudState(adapter = adapter.snapshot(), features = adapter.runtimeState().features)
            assertEquals(pos == 0x10, state.singleBuds2ProEar != null)
            assertEquals(if (pos == 0x10) null else 71, state.batteryForDisplay.case.percent)
        }
    }

    private fun casePacket(level: Int, placement: Int = 0x11, left: Int = 95) =
        SamsungBudsCodec.packet(0x60, byteArrayOf(1, left.toByte(), 96, 1, 0,
            placement.toByte(), level.toByte(), 0))

    private fun SamsungBuds2ProProtocolSession.caseEvent(packet: ByteArray) =
        offer(packet).filterIsInstance<ProtocolEvent.FeatureStateChanged>()
            .single { it.state is BatteryFeatureState }

    @Test fun transientCaseZeroNeverReachesReminderOrReplacesEarUpdates() {
        var now = 0L
        val session = SamsungBuds2ProProtocolSession(elapsedMs = { now })
        session.caseEvent(casePacket(41))
        val ext = requireNotNull(SamsungBudsCodec.parseFrame(extendedStatus())).payload
        ext[7] = 0
        val held = session.caseEvent(SamsungBudsCodec.packet(0x61, ext))
        assertEquals(41, (held.state as BatteryFeatureState).battery.case.percent)
        assertEquals(null, held.observedBattery?.case?.percent)
        now = 500L
        val changed = session.caseEvent(casePacket(0, left = 92))
        assertEquals(92, changed.observedBattery?.left?.percent)
        assertEquals(41, (changed.state as BatteryFeatureState).battery.case.percent)
        assertEquals(40, session.caseEvent(casePacket(40)).observedBattery?.case?.percent)
        now = 5_000L
        assertEquals(40, (session.caseEvent(casePacket(0)).state as BatteryFeatureState).battery.case.percent)
    }

    @Test fun confirmedZeroRecoversAndResetDropsTheLastCaseReading() {
        var now = 0L
        val session = SamsungBuds2ProProtocolSession(elapsedMs = { now })
        session.caseEvent(casePacket(41))
        session.caseEvent(casePacket(0))
        now = 2_999L
        assertEquals(null, session.caseEvent(casePacket(0)).observedBattery?.case?.percent)
        now++
        assertEquals(0, session.caseEvent(casePacket(0)).observedBattery?.case?.percent)
        assertEquals(1, session.caseEvent(casePacket(1)).observedBattery?.case?.percent)
        session.caseEvent(casePacket(0))
        session.reset()
        now += 6_000L
        val fresh = session.caseEvent(casePacket(0))
        assertEquals(null, (fresh.state as BatteryFeatureState).battery.case.percent)
        assertEquals(null, fresh.observedBattery?.case?.percent)
        now += 3_000L
        assertEquals(0, session.caseEvent(casePacket(0)).observedBattery?.case?.percent)
    }

    @Test fun singleEarZeroDoesNotConfirmAnEmptyCase() {
        var now = 0L
        val session = SamsungBuds2ProProtocolSession(elapsedMs = { now })
        session.caseEvent(casePacket(41))
        for (side in listOf(0x10, 0x01)) {
            now += 4_000L
            val event = session.caseEvent(casePacket(0, side))
            assertTrue((event.state as BatteryFeatureState).singleConnected)
            assertEquals(null, event.observedBattery?.case?.percent)
        }
        now += 4_000L
        assertEquals(41, (session.caseEvent(casePacket(0)).state as BatteryFeatureState).battery.case.percent)
        val other = SamsungBuds2ProProtocolSession(SamsungBudsCodec.Model.BUDS2)
        assertEquals(0, other.caseEvent(casePacket(0)).observedBattery?.case?.percent)
    }

    private fun shortStatus(placement: Int, charging: Int = 0) =
        SamsungBudsCodec.packet(0x60, byteArrayOf(1, 100, 100, 1, 0, placement.toByte(), 88, charging.toByte()))

    private fun extendedStatus(placement: Int = 0x11, single: Boolean = true, mode: Int = 0): ByteArray {
        val payload = requireNotNull(SamsungBudsCodec.parseFrame(inCaseStatus())).payload.copyOf()
        payload[6] = placement.toByte()
        payload[12] = mode.toByte()
        payload[28] = if (single) 1 else 0
        return SamsungBudsCodec.packet(SamsungBudsCodec.EXTENDED_STATUS_UPDATED, payload)
    }

    private fun inCaseStatus(): ByteArray = hex(
        "FD 31 00 61 0D 04 64 64 01 00 33 58 00 01 BF 22 00 01 46 01 46 01 00 00 " +
            "03 35 00 03 00 10 01 01 01 01 32 03 01 01 01 00 0C AE 01 00 03 00 01 00 " +
            "01 01 B6 37 DD",
    )

    private fun hex(value: String): ByteArray = value.trim().split(Regex("\\s+"))
        .map { it.toInt(16).toByte() }.toByteArray()
}
