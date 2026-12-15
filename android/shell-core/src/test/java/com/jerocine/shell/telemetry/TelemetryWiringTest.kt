package com.jerocine.shell.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 接线辅助（M5 Task 26）：请求头实际值 / 只装一次 / 白名单外字段。 */
class TelemetryWiringTest {

    @Test
    fun userAgentMatchesExpectedShape() {
        val ua = TelemetryWiring.userAgent("1.1.0", 30, "Pixel 7")
        assertEquals("Jerocine-Android/1.1.0 (Android 30; Pixel 7)", ua)
        assertFalse(ua.contains("java/"))
        assertFalse(ua.contains("curl"))
        assertFalse(ua.contains("bot"))
    }

    @Test
    fun originKeepsSchemeHostPortOnly() {
        assertEquals("https://cdn.example.com", TelemetryWiring.origin("https://cdn.example.com/a/b?x=1"))
        assertEquals("http://127.0.0.1:8080", TelemetryWiring.origin("http://127.0.0.1:8080/api/v1"))
    }

    @Test
    fun installOnceIsIdempotentAndRespectsSwitch() {
        val installed = mutableSetOf<String>()
        var count = 0
        assertFalse(TelemetryWiring.installOnce(installed, "crash", enabled = false) { count++ })
        assertEquals(0, count) // 关闭 → 零注册
        assertTrue(TelemetryWiring.installOnce(installed, "crash", enabled = true) { count++ })
        assertFalse(TelemetryWiring.installOnce(installed, "crash", enabled = true) { count++ })
        assertEquals(1, count) // 幂等：只装一次
    }

    @Test
    fun serializedBodyMustNotContainForbiddenFields() {
        val ok = """{"category":"diag","path":"startup","label":"","value":0,"duration":0,"clientTs":1,"sessionId":"s","extra":{}}"""
        assertFalse(TelemetryWiring.containsForbiddenField(ok))
        assertTrue(TelemetryWiring.containsForbiddenField("""{"token":"abc"}"""))
        assertTrue(TelemetryWiring.containsForbiddenField("""{"path":"https://x/p?sign=zz"}"""))
    }
}
