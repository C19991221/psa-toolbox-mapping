package com.bandwa.openadb.util.tbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OilTemperatureScaleTest {

    @Test
    fun oilAndCoolantUseSameOffset() {
        assertEquals(50, OilTemperatureScale.celsius(90))
        assertEquals(61, OilTemperatureScale.celsius(101))
        assertEquals(94, OilTemperatureScale.celsius(134))
    }

    @Test
    fun temperatureTextFormatsCalibratedValue() {
        assertEquals("50 ℃", OilTemperatureScale.temperatureText(90))
        assertEquals("61 ℃", OilTemperatureScale.temperatureText(101))
        assertEquals("94 ℃", OilTemperatureScale.temperatureText(134))
    }

    @Test
    fun temperatureTextShowsDashForBoundaryAndNull() {
        assertEquals("--", OilTemperatureScale.temperatureText(0x00))
        assertEquals("--", OilTemperatureScale.temperatureText(0xFF))
        assertEquals("--", OilTemperatureScale.temperatureText(null))
    }

    @Test
    fun boundaryRawDetection() {
        assertTrue(OilTemperatureScale.isBoundaryRaw(0x00))
        assertTrue(OilTemperatureScale.isBoundaryRaw(0xFF))
        assertFalse(OilTemperatureScale.isBoundaryRaw(1))
        assertFalse(OilTemperatureScale.isBoundaryRaw(90))
        assertFalse(OilTemperatureScale.isBoundaryRaw(0xFE))
    }

    @Test
    fun offsetIsMinus40() {
        assertEquals(-40, OilTemperatureScale.OFFSET_C)
    }
}
