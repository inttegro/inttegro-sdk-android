package com.inttegro.payments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PaymentSheetTelemetryTest {
    private val traceParent =
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

    @Test
    fun emitsOrderedPrivacySafeEventsAndTraceContext() {
        val events = mutableListOf<PaymentSheetTelemetryEvent>()
        val telemetry = PaymentSheetTelemetry(
            configuration = PaymentSheetConfiguration.Telemetry(
                traceParent = traceParent,
                traceState = "vendor=value",
            ),
            listener = events::add,
            flowId = "550e8400-e29b-41d4-a716-446655440000",
        )

        telemetry.emit(
            PaymentSheetTelemetryEvent.Name.REQUEST_PREPARED,
            operation = "checkout.lookup",
        )
        telemetry.emit(
            name = PaymentSheetTelemetryEvent.Name.RESPONSE_RECEIVED,
            operation = "checkout.lookup",
            httpStatusCode = 200,
            requestId = "req_test",
            retryAfterSeconds = 30,
        )

        assertEquals(listOf(1, 2), events.map { it.sequence })
        assertEquals(
            setOf("550e8400-e29b-41d4-a716-446655440000"),
            events.map { it.flowId }.toSet(),
        )
        assertEquals(
            listOf(
                PaymentSheetTelemetryEvent.Name.REQUEST_PREPARED,
                PaymentSheetTelemetryEvent.Name.RESPONSE_RECEIVED,
            ),
            events.map { it.name },
        )
        assertEquals(
            mapOf("traceparent" to traceParent, "tracestate" to "vendor=value"),
            telemetry.traceHeaders(),
        )
        assertEquals(30, events.last().retryAfterSeconds)
    }

    @Test
    fun dropsUnboundedServerRequestIdentifiers() {
        val events = mutableListOf<PaymentSheetTelemetryEvent>()
        val telemetry = PaymentSheetTelemetry(listener = events::add)

        telemetry.emit(
            PaymentSheetTelemetryEvent.Name.RESPONSE_RECEIVED,
            requestId = "x".repeat(256),
        )

        assertNull(events.single().requestId)
    }

    @Test
    fun canDisableEventsAndTracePropagationTogether() {
        val events = mutableListOf<PaymentSheetTelemetryEvent>()
        val telemetry = PaymentSheetTelemetry(
            configuration = PaymentSheetConfiguration.Telemetry(
                enabled = false,
                traceParent = traceParent,
            ),
            listener = events::add,
        )

        telemetry.emit(PaymentSheetTelemetryEvent.Name.SHEET_PRESENTED)

        assertEquals(emptyList<PaymentSheetTelemetryEvent>(), events)
        assertEquals(emptyMap<String, String>(), telemetry.traceHeaders())
    }

    @Test
    fun rejectsZeroAndReservedW3cTraceIdentifiers() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                telemetry = PaymentSheetConfiguration.Telemetry(
                    traceParent =
                        "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                telemetry = PaymentSheetConfiguration.Telemetry(
                    traceParent =
                        "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                ),
            )
        }
    }
}
