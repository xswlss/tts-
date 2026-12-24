package com.example.audio

import com.example.data.local.EdgeTtsStylePreset
import com.example.data.local.ResolvedEdgeProsody
import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeTtsV2UnitTest {

    @Test
    fun generateSecMsGecV2_matchesLiveVerifiedVectors() {
        assertEquals(
            "CD86EE1FE72D6FB4-CA056A1A4003BB55E6EF7C281EB82596AE61DB5AF4A931FE6FCF3F9AE4DFBA06",
            EdgeTtsClient.generateSecMsGecV2(1766573240.0)
        )
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeTtsClient.generateSecMsGecV2(1700000000.0)
        )
    }

    @Test
    fun resolvedEdgeProsody_scalesStyleAndClampsBounds() {
        val gentle = ResolvedEdgeProsody.resolve(
            styleName = EdgeTtsStylePreset.GENTLE.name,
            styleIntensity = 1.5f,
            ratePercent = -5,
            pitchHz = -2,
            volumePercent = 0
        )
        assertEquals("-26%", gentle.rateAttr)
        assertEquals("-11Hz", gentle.pitchAttr)
        assertEquals("-18%", gentle.volumeAttr)
        assertEquals("gentle", gentle.azureStyle)

        val clamped = ResolvedEdgeProsody.resolve(
            styleName = EdgeTtsStylePreset.EXCITED.name,
            styleIntensity = 2.0f,
            ratePercent = 90,
            pitchHz = 40,
            volumePercent = 50
        )
        assertEquals("+100%", clamped.rateAttr)
        assertEquals("+50Hz", clamped.pitchAttr)
        assertEquals("+60%", clamped.volumeAttr)
    }
}
