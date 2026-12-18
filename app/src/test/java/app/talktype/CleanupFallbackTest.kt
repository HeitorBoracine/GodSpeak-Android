package app.talktype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupFallbackTest {
    private val groqDaily = "Rate limit reached for model `openai/gpt-oss-120b` in organization `org_x` service tier `on_demand` on requests per day (RPD): Limit 100, Used 100, Requested 1. Please try again in 14m24s. Need more tokens? Upgrade to Dev Tier today at https://console.groq.com/settings/billing"

    @Test fun readsTheWaitFromTheGroqMessage() {
        assertEquals("14m24s", CleanupFallback.waitText(groqDaily))
        assertEquals(14 * 60 + 24L, CleanupFallback.waitSeconds(groqDaily))
    }

    @Test fun waitFormatsAreUnderstood() {
        fun secs(t: String) = CleanupFallback.waitSeconds("Please try again in $t. Ok")
        assertEquals(30L, secs("30s"))
        assertEquals(3723L, secs("1h2m3s"))
        assertEquals(1L, secs("250ms"))
        assertEquals(8L, secs("7.5s"))
        assertNull(CleanupFallback.waitSeconds("sem tempo nenhum"))
    }

    @Test fun onlyLimitAndAvailabilityErrorsTryTheNextModel() {
        assertTrue(CleanupFallback.shouldTryNext(429))
        assertTrue(CleanupFallback.shouldTryNext(404))
        assertTrue(CleanupFallback.shouldTryNext(503))
        assertFalse(CleanupFallback.shouldTryNext(401))
        assertFalse(CleanupFallback.shouldTryNext(400))
    }
}
