package com.example.audio

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.media.AudioManager
import com.example.AiAudioBookApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsPlaybackServiceStabilityUnitTest {

    @Test
    fun serviceReceiversAndNetworkCallback_areIdempotentAndCleanlyUnregistered() {
        val serviceController = Robolectric.buildService(TtsPlaybackService::class.java).create()
        val service = serviceController.get()

        assertTrue(service.noisyReceiverRegistered)
        // Repeating registration must stay idempotent without throwing
        service.registerNoisyReceiverIfNeeded()
        service.registerNetworkCallbackIfNeeded()
        assertTrue(service.noisyReceiverRegistered)

        // Dispatching ACTION_AUDIO_BECOMING_NOISY while idle must not crash
        service.handleNoisyAudioIntent(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        // Repeating unregistration must be safe and leave no dangling registration flag
        service.unregisterNoisyReceiverSafely()
        service.unregisterNoisyReceiverSafely()
        service.unregisterNetworkCallbackSafely()
        service.unregisterNetworkCallbackSafely()
        assertFalse(service.noisyReceiverRegistered)
        assertFalse(service.networkCallbackRegistered)

        serviceController.destroy()
        assertFalse(service.noisyReceiverRegistered)
        assertFalse(service.networkCallbackRegistered)
    }

    @Test
    fun noisyAudioAndBluetoothDisconnectWhilePlaying_automaticallyPausePlayback() {
        val app = RuntimeEnvironment.getApplication() as AiAudioBookApp
        val controller = app.playbackController
        val serviceController = Robolectric.buildService(TtsPlaybackService::class.java).create()
        val service = serviceController.get()
        service.setControllerForTest(controller)
        try {
            // 1. Wired/system becoming-noisy event while playing -> MUST pause
            controller.setStateForTest { it.copy(isActive = true, isPlaying = true, bookId = "b_noisy") }
            assertTrue(controller.state.value.isPlaying)
            service.handleNoisyAudioIntent(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            assertFalse("Playing state must pause on ACTION_AUDIO_BECOMING_NOISY", controller.state.value.isPlaying)

            // 2. Bluetooth A2DP disconnected event while playing -> MUST pause
            controller.setStateForTest { it.copy(isActive = true, isPlaying = true, bookId = "b_bt") }
            val btDisconnect = Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).apply {
                putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
            }
            service.handleNoisyAudioIntent(btDisconnect)
            assertFalse("Playing state must pause on Bluetooth A2DP disconnect", controller.state.value.isPlaying)

            // 3. Bluetooth A2DP connected event while playing -> MUST NOT pause
            controller.setStateForTest { it.copy(isActive = true, isPlaying = true, bookId = "b_bt_ok") }
            val btConnect = Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).apply {
                putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_CONNECTED)
            }
            service.handleNoisyAudioIntent(btConnect)
            assertTrue("Bluetooth connected event must keep playing", controller.state.value.isPlaying)
        } finally {
            controller.setStateForTest { it.copy(isActive = false, isPlaying = false) }
            serviceController.destroy()
        }
    }

    @Test
    fun weakNetworkRecovery_controllerRecoversBreakerAndUpdatesBadge() {
        val app = RuntimeEnvironment.getApplication() as AiAudioBookApp
        val controller = app.playbackController
        try {
            controller.onlineCircuitBreaker.reset()
            assertTrue(controller.onlineCircuitBreaker.recordOnlineFailure(isImmediateBreak = true))
            controller.setStateForTest { it.copy(activeSourceBadge = "弱网保护 · 系统语音续播") }

            val recovered = controller.onNetworkRestored()
            assertTrue(recovered)
            assertTrue(controller.onlineCircuitBreaker.isHalfOpen())
            assertEquals("网络已恢复 · 即将切回在线语音", controller.state.value.activeSourceBadge)
        } finally {
            controller.onlineCircuitBreaker.reset()
            controller.setStateForTest { it.copy(activeSourceBadge = "") }
        }
    }
}
