package com.inttegro.payments

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PaymentSheetTelemetryBridgeTest {
    @Test
    fun payloadContainsOnlyTheApprovedBridgeFields() {
        val event = PaymentSheetTelemetryEvent(
            flowId = "550e8400-e29b-41d4-a716-446655440000",
            sequence = 2,
            name = PaymentSheetTelemetryEvent.Name.RESPONSE_RECEIVED,
            timestamp = Instant.parse("2026-09-09T00:00:00Z"),
            operation = "checkout.lookup",
            httpStatusCode = 200,
            requestId = "req_test",
        )

        val payload = JSONObject(event.bridgePayload())
        assertEquals(
            setOf(
                "flowId",
                "sequence",
                "name",
                "timestamp",
                "operation",
                "httpStatusCode",
                "requestId",
            ),
            payload.keys().asSequence().filterNotNull().toSet(),
        )
        assertFalse(payload.has("orderId"))
        assertFalse(payload.has("paymentId"))
    }
}
