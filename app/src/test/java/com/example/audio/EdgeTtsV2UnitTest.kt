package com.example.audio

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
}
