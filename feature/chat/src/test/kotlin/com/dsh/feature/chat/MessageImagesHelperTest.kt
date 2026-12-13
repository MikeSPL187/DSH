package com.dsh.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageImagesHelperTest {

    @Test
    fun `calculateInSampleSize downsamples high-res images to power of two`() {
        // 12MP (4000x3000) into 396x396 thumbnail -> half is 2000x1500 -> sampleSize 4 keeps >=396x396 (1000x750)
        assertEquals(4, calculateInSampleSize(4000, 3000, 396, 396))
        // 4000x3000 into 256x256 -> sampleSize 8 keeps >=256x256 (500x375; sampleSize 16 gives 250x187 < 256)
        assertEquals(8, calculateInSampleSize(4000, 3000, 256, 256))
        // Boundary around 3000/8 = 375
        assertEquals(8, calculateInSampleSize(4000, 3000, 375, 375))
        assertEquals(4, calculateInSampleSize(4000, 3000, 376, 376))
        // Compact image stays at 1
        assertEquals(1, calculateInSampleSize(300, 200, 396, 396))
        // Invalid dimensions safely return 1
        assertEquals(1, calculateInSampleSize(0, 0, 396, 396))
        assertEquals(1, calculateInSampleSize(-10, 100, 396, 396))
    }

    @Test
    fun `hiddenImageCount computes +N badge count accurately`() {
        assertEquals(0, hiddenImageCount(0))
        assertEquals(0, hiddenImageCount(1))
        assertEquals(0, hiddenImageCount(3))
        assertEquals(1, hiddenImageCount(4))
        assertEquals(7, hiddenImageCount(10))
    }
}
