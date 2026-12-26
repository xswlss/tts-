package com.example.audio

import android.content.Intent
import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
}
