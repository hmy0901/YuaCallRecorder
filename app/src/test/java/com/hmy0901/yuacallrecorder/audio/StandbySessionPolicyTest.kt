package com.hmy0901.yuacallrecorder.audio

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.TerminationReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbySessionPolicyTest {

    @Test
    fun enterStandby_rejectsWhenProjectionMissingOrNoConsent() {
        val idle = StandbyPolicyState()

        val noConsent = StandbySessionPolicy.enterStandby(
            state = idle,
            hasConsent = false,
            projectionReady = true,
            tokenId = 1L
        )
        assertTrue(noConsent is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_CONSENT_REQUIRED,
            (noConsent as StandbyTransitionResult.Rejected).reasonCode
        )
        assertFalse(noConsent.currentState.standbyActive)

        val noProjection = StandbySessionPolicy.enterStandby(
            state = idle,
            hasConsent = true,
            projectionReady = false,
            tokenId = 1L
        )
        assertTrue(noProjection is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_PROJECTION_REQUIRED,
            (noProjection as StandbyTransitionResult.Rejected).reasonCode
        )

        val nullToken = StandbySessionPolicy.enterStandby(
            state = idle,
            hasConsent = true,
            projectionReady = true,
            tokenId = null
        )
        assertTrue(nullToken is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_PROJECTION_REQUIRED,
            (nullToken as StandbyTransitionResult.Rejected).reasonCode
        )
    }

    @Test
    fun enterStandby_succeedsWithZeroAudioCaptureGuaranteed_andCannotOverwriteActiveRecording() {
        val entered = StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 10L
        ) as StandbyTransitionResult.Allowed

        assertEquals(StandbyPhase.STANDBY_ACTIVE, entered.nextState.phase)
        assertTrue(entered.nextState.standbyActive)
        assertTrue(entered.nextState.hasLiveProjection)
        assertTrue(entered.nextState.zeroAudioCaptureGuaranteed)
        assertFalse(entered.nextState.standbyNeedsReauth)
        assertNull(entered.nextState.stopReason)

        // Start recording reusing live standby projection
        val recording = StandbySessionPolicy.startCapture(
            state = entered.nextState,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = true,
            returnToStandbyOnStop = true
        ) as StandbyTransitionResult.Allowed

        assertEquals(StandbyPhase.RECORDING, recording.nextState.phase)
        assertTrue(recording.reuseLiveProjection)
        assertFalse(recording.nextState.zeroAudioCaptureGuaranteed)

        // Attempting to overwrite active recording with enterStandby MUST be rejected
        val overwrite = StandbySessionPolicy.enterStandby(
            state = recording.nextState,
            hasConsent = true,
            projectionReady = true,
            tokenId = 20L
        )
        assertTrue(overwrite is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_CANNOT_OVERWRITE_ACTIVE_RECORDING,
            (overwrite as StandbyTransitionResult.Rejected).reasonCode
        )
        assertEquals(StandbyPhase.RECORDING, overwrite.currentState.phase)
        assertEquals(10L, overwrite.currentState.liveTokenId)
    }

    @Test
    fun startCapture_rejectedWithoutExplicitConsent_fromBothIdleAndStandby() {
        val idleDenied = StandbySessionPolicy.startCapture(
            state = StandbyPolicyState(),
            captureMode = CaptureMode.MIC_ONLY,
            hasExplicitConsent = false
        )
        assertTrue(idleDenied is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_CONSENT_REQUIRED,
            (idleDenied as StandbyTransitionResult.Rejected).reasonCode
        )

        val standby = (StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 1L
        ) as StandbyTransitionResult.Allowed).nextState

        val standbyDenied = StandbySessionPolicy.startCapture(
            state = standby,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = false,
            returnToStandbyOnStop = true
        )
        assertTrue(standbyDenied is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_CONSENT_REQUIRED,
            (standbyDenied as StandbyTransitionResult.Rejected).reasonCode
        )
        // Standby remains intact and zero-capture after rejected start
        assertEquals(StandbyPhase.STANDBY_ACTIVE, standbyDenied.currentState.phase)
        assertTrue(standbyDenied.currentState.zeroAudioCaptureGuaranteed)
    }

    @Test
    fun stopCapture_withReturnToStandbyAndLiveProjection_returnsToZeroCaptureStandbyAcrossMultipleCycles() {
        val standby0 = (StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 42L
        ) as StandbyTransitionResult.Allowed).nextState

        // Cycle 1: Standby -> Recording -> Stop -> Standby (same token 42L)
        val rec1 = StandbySessionPolicy.startCapture(
            state = standby0,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = true,
            returnToStandbyOnStop = true
        ) as StandbyTransitionResult.Allowed
        assertTrue(rec1.reuseLiveProjection)
        assertEquals(42L, rec1.nextState.liveTokenId)

        val backToStandby1 = StandbySessionPolicy.stopCapture(
            state = rec1.nextState,
            reason = TerminationReason.USER_STOPPED,
            projectionStillAlive = true
        ) as StandbyTransitionResult.Allowed
        assertTrue(backToStandby1.downgradeToStandby)
        assertEquals(StandbyPhase.STANDBY_ACTIVE, backToStandby1.nextState.phase)
        assertTrue(backToStandby1.nextState.standbyActive)
        assertTrue(backToStandby1.nextState.zeroAudioCaptureGuaranteed)
        assertEquals(42L, backToStandby1.nextState.liveTokenId)

        // Cycle 2: Standby -> PLAYBACK_ONLY -> Stop -> Standby (still token 42L)
        val rec2 = StandbySessionPolicy.startCapture(
            state = backToStandby1.nextState,
            captureMode = CaptureMode.PLAYBACK_ONLY,
            hasExplicitConsent = true,
            returnToStandbyOnStop = true
        ) as StandbyTransitionResult.Allowed
        assertTrue(rec2.reuseLiveProjection)

        val backToStandby2 = StandbySessionPolicy.stopCapture(
            state = rec2.nextState,
            reason = TerminationReason.USER_STOPPED,
            projectionStillAlive = true
        ) as StandbyTransitionResult.Allowed
        assertTrue(backToStandby2.downgradeToStandby)
        assertEquals(StandbyPhase.STANDBY_ACTIVE, backToStandby2.nextState.phase)
        assertTrue(backToStandby2.nextState.zeroAudioCaptureGuaranteed)
        assertEquals(42L, backToStandby2.nextState.liveTokenId)
    }

    @Test
    fun onProjectionStopped_alwaysTransitionsToNeedsReauth_andForbidsReusingRevokedToken() {
        val standby = (StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 7L
        ) as StandbyTransitionResult.Allowed).nextState

        val stopped = StandbySessionPolicy.onProjectionStopped(
            state = standby,
            reason = StandbySessionPolicy.REASON_PROJECTION_STOPPED
        ) as StandbyTransitionResult.Allowed

        assertEquals(StandbyPhase.NEEDS_REAUTH, stopped.nextState.phase)
        assertFalse(stopped.nextState.standbyActive)
        assertTrue(stopped.nextState.standbyNeedsReauth)
        assertFalse(stopped.nextState.hasLiveProjection)
        assertNull(stopped.nextState.liveTokenId)
        assertEquals(StandbySessionPolicy.REASON_PROJECTION_STOPPED, stopped.nextState.stopReason)
        assertTrue(7L in stopped.nextState.revokedTokenIds)

        // Reusing revoked token 7L to enter standby MUST be rejected
        val reuseEnter = StandbySessionPolicy.enterStandby(
            state = stopped.nextState,
            hasConsent = true,
            projectionReady = true,
            tokenId = 7L
        )
        assertTrue(reuseEnter is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN,
            (reuseEnter as StandbyTransitionResult.Rejected).reasonCode
        )

        // Reusing revoked token 7L to start capture MUST be rejected
        val reuseStart = StandbySessionPolicy.startCapture(
            state = stopped.nextState,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = true,
            freshProjectionReady = true,
            freshTokenId = 7L
        )
        assertTrue(reuseStart is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN,
            (reuseStart as StandbyTransitionResult.Rejected).reasonCode
        )

        // Starting projection-based capture in NEEDS_REAUTH without a fresh token MUST be rejected
        val startWithoutFresh = StandbySessionPolicy.startCapture(
            state = stopped.nextState,
            captureMode = CaptureMode.PLAYBACK_ONLY,
            hasExplicitConsent = true,
            freshProjectionReady = false,
            freshTokenId = null
        )
        assertTrue(startWithoutFresh is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_REAUTH_REQUIRED,
            (startWithoutFresh as StandbyTransitionResult.Rejected).reasonCode
        )

        // Fresh interactive consent with a brand-new token 8L succeeds
        val reauthorized = StandbySessionPolicy.enterStandby(
            state = stopped.nextState,
            hasConsent = true,
            projectionReady = true,
            tokenId = 8L
        ) as StandbyTransitionResult.Allowed
        assertEquals(StandbyPhase.STANDBY_ACTIVE, reauthorized.nextState.phase)
        assertTrue(reauthorized.nextState.standbyActive)
        assertFalse(reauthorized.nextState.standbyNeedsReauth)
        assertEquals(8L, reauthorized.nextState.liveTokenId)
        assertTrue(7L in reauthorized.nextState.revokedTokenIds)
    }

    @Test
    fun projectionStoppedOrTimeoutDuringRecording_neverReturnsToStandby_alwaysNeedsReauth() {
        val standby = (StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 99L
        ) as StandbyTransitionResult.Allowed).nextState

        val recording = (StandbySessionPolicy.startCapture(
            state = standby,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = true,
            returnToStandbyOnStop = true
        ) as StandbyTransitionResult.Allowed).nextState

        val stoppedBySystem = StandbySessionPolicy.stopCapture(
            state = recording,
            reason = TerminationReason.PROJECTION_STOPPED,
            projectionStillAlive = false
        ) as StandbyTransitionResult.Allowed

        assertFalse(stoppedBySystem.downgradeToStandby)
        assertEquals(StandbyPhase.NEEDS_REAUTH, stoppedBySystem.nextState.phase)
        assertFalse(stoppedBySystem.nextState.standbyActive)
        assertTrue(stoppedBySystem.nextState.standbyNeedsReauth)
        assertEquals(StandbySessionPolicy.REASON_PROJECTION_STOPPED, stoppedBySystem.nextState.stopReason)
        assertTrue(99L in stoppedBySystem.nextState.revokedTokenIds)

        val stoppedByTimeout = StandbySessionPolicy.stopCapture(
            state = recording,
            reason = TerminationReason.SERVICE_TIMEOUT,
            projectionStillAlive = false
        ) as StandbyTransitionResult.Allowed

        assertFalse(stoppedByTimeout.downgradeToStandby)
        assertEquals(StandbyPhase.NEEDS_REAUTH, stoppedByTimeout.nextState.phase)
        assertEquals(StandbySessionPolicy.REASON_PROJECTION_STOPPED, stoppedByTimeout.nextState.stopReason)
    }

    @Test
    fun exitStandby_revokesTokenAndForbidsExitWhileRecording() {
        val standby = (StandbySessionPolicy.enterStandby(
            state = StandbyPolicyState(),
            hasConsent = true,
            projectionReady = true,
            tokenId = 55L
        ) as StandbyTransitionResult.Allowed).nextState

        val recording = (StandbySessionPolicy.startCapture(
            state = standby,
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            hasExplicitConsent = true,
            returnToStandbyOnStop = true
        ) as StandbyTransitionResult.Allowed).nextState

        val exitDuringRecording = StandbySessionPolicy.exitStandby(recording)
        assertTrue(exitDuringRecording is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_CANNOT_EXIT_STANDBY_WHILE_RECORDING,
            (exitDuringRecording as StandbyTransitionResult.Rejected).reasonCode
        )

        val exited = StandbySessionPolicy.exitStandby(standby) as StandbyTransitionResult.Allowed
        assertEquals(StandbyPhase.IDLE, exited.nextState.phase)
        assertFalse(exited.nextState.standbyActive)
        assertFalse(exited.nextState.standbyNeedsReauth)
        assertTrue(55L in exited.nextState.revokedTokenIds)

        // Token 55L cannot be reused after exiting standby
        val reuseAfterExit = StandbySessionPolicy.enterStandby(
            state = exited.nextState,
            hasConsent = true,
            projectionReady = true,
            tokenId = 55L
        )
        assertTrue(reuseAfterExit is StandbyTransitionResult.Rejected)
        assertEquals(
            StandbySessionPolicy.REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN,
            (reuseAfterExit as StandbyTransitionResult.Rejected).reasonCode
        )
    }

    @Test
    fun backwardCompatDirectModesAndProcessRestart_behaveAsExpected() {
        // Direct MIC_ONLY without projection
        val micStart = StandbySessionPolicy.startCapture(
            state = StandbyPolicyState(),
            captureMode = CaptureMode.MIC_ONLY,
            hasExplicitConsent = true
        ) as StandbyTransitionResult.Allowed
        assertEquals(StandbyPhase.RECORDING, micStart.nextState.phase)
        assertFalse(micStart.reuseLiveProjection)
        assertNull(micStart.nextState.liveTokenId)

        val micStop = StandbySessionPolicy.stopCapture(
            state = micStart.nextState,
            reason = TerminationReason.USER_STOPPED,
            projectionStillAlive = false
        ) as StandbyTransitionResult.Allowed
        assertFalse(micStop.downgradeToStandby)
        assertEquals(StandbyPhase.IDLE, micStop.nextState.phase)

        // Process restart / reboot ALWAYS resets to IDLE (never auto-restarts standby)
        val restarted = StandbySessionPolicy.onProcessRestartedOrBoot()
        assertEquals(StandbyPhase.IDLE, restarted.phase)
        assertFalse(restarted.standbyActive)
        assertFalse(restarted.hasLiveProjection)
        assertTrue(restarted.zeroAudioCaptureGuaranteed)
    }
}
