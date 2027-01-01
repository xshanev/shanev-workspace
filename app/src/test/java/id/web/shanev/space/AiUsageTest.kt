package id.web.shanev.space

import id.web.shanev.space.domain.AiUsage
import id.web.shanev.space.domain.UsageException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiUsageTest {
    @Test
    fun structuredErrorCarriesStageEndpointStatus() {
        val r = AiUsage.parse(
            """{"ok":false,"host":"muse.ai","stage":"discovery",""" +
                """"endpoint":"fetchSubscriptionAction","status":404,""" +
                """"error":"not found","attempts":["chunk scan candidates: 0"]}""",
            0L
        )
        val e = r.exceptionOrNull() as UsageException
        assertEquals("discovery", e.stage)
        assertEquals(404, e.status)
        assertTrue(e.detail().contains("Stage: discovery"))
        assertTrue(e.detail().contains("HTTP status: 404"))
    }

    @Test
    fun snapshotParses() {
        val r = AiUsage.parse(
            """{"ok":true,"site":"Muse","plan":"Power",""" +
                """"source":"action","meters":[{"label":"Weekly",""" +
                """"usedPercent":42.0,"resetsAtMs":1893456000000}]}""",
            123L
        )
        assertEquals(42.0, r.getOrThrow().meters[0].usedPercent!!, 0.01)
    }
}
