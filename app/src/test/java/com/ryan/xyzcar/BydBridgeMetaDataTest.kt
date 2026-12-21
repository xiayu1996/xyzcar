package com.ryan.xyzcar

import com.ryan.xyzcar.data.BydBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class BydBridgeMetaDataTest {
    private fun formatFromMap(map: Map<String, Any?>, key: String = "BYD_SUPPORT_SPLIT_ACTIVITY"): String =
        BydBridge.formatMetaDataValue(
            containsKey = { key in map },
            getInt = { default -> map[key] as? Int ?: default },
            getString = { map[key] as? String },
            getBoolean = { default -> map[key] as? Boolean ?: default },
        )

    @Test fun integerManifestValueFormatsAsIntegerWithoutCallingOtherTypedReads() {
        val result = BydBridge.formatMetaDataValue(
            containsKey = { true },
            getInt = { 1 },
            getString = { fail("getString should not be called for integer metadata"); null },
            getBoolean = { fail("getBoolean should not be called for integer metadata"); false },
        )
        assertEquals("1(Integer)", result)
    }

    @Test fun integerSentinelBoundaryValuesFormatAsInteger() {
        assertEquals("0(Integer)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to 0)))
        assertEquals("${Int.MIN_VALUE}(Integer)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to Int.MIN_VALUE)))
        assertEquals("${Int.MAX_VALUE}(Integer)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to Int.MAX_VALUE)))
    }

    @Test fun stringAndBooleanValuesFormatWithTypeName() {
        assertEquals("yes(String)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to "yes")))
        assertEquals("true(Boolean)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to true)))
        assertEquals("false(Boolean)", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to false)))
    }

    @Test fun missingOrNullKeyReturnsAbsent() {
        assertEquals("absent", formatFromMap(emptyMap()))
        assertEquals("absent", formatFromMap(mapOf("BYD_SUPPORT_SPLIT_ACTIVITY" to null)))
    }
}
