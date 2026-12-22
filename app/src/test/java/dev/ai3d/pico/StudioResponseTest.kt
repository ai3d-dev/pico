package dev.ai3d.pico

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StudioResponseTest {
    @Test fun onlyRetrievableJobIdsConfirmSubmissionOrRecovery() {
        val id = "d604a350-096a-4b6a-867e-a5b29bc6f50f"
        for (key in listOf("id", "job_id")) {
            val job = JSONObject().put(key, id)
            assertEquals(id, job.requireJobId())
            assertEquals(id, JSONObject().put("job", job).requireJobId())
            for (malformed in listOf("", "pending", "0-0-0-0-0", id.dropLast(1), "g" + id.drop(1))) {
                job.put(key, malformed)
                assertThrows(IllegalStateException::class.java) { job.requireJobId() }
                assertThrows(IllegalStateException::class.java) { JSONObject().put("job", job).requireJobId() }
            }
        }
    }

    @Test fun catalogAndQuotePricesUseDistinctWording() {
        assertEquals("Default estimate $0.05", defaultEstimateLabel(JSONObject().put("reserve_nano_usd", 50_000_000)))
        assertEquals("Reserve up to $0.20", priceLabel(JSONObject().put("reserve_nano_usd", 200_000_000)))
        assertEquals("Default estimate $0.00", defaultEstimateLabel(JSONObject().put("reserve_estimate_usd", "0")))
        assertEquals("", defaultEstimateLabel(JSONObject().put("reserve_nano_usd", "bad")))
        assertEquals("", priceLabel(JSONObject().put("reserve_nano_usd", -1)))
        val fastPan = JSONObject().put("model", "fast-pan2").put("seconds", 5)
            .put("unit_price_usd", "0.01").put("unit", "output second").put("reserve_estimate_usd", "0.05")
        assertEquals("Default estimate $0.05 (5s) · $0.01/output second", defaultEstimateLabel(fastPan))
        val rodin = JSONObject().put("unit", "generations").put("unit_price_usd", "0.40")
            .put("reserve_estimate_usd", "0.4")
        assertEquals("Default estimate $0.40", defaultEstimateLabel(rodin))
    }
}
