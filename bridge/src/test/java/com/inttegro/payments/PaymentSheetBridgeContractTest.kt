package com.inttegro.payments

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PaymentSheetBridgeContractTest {
    @Test
    fun decodesSharedConfiguration() {
        val configuration = PaymentSheetBridgeContract.configuration(
            """
                {
                  "orderId": "  or_test  ",
                  "title": "Complete contribution",
                  "returnURL": "merchant-app://inttegro-return",
                  "appearance": {
                    "theme": "dark",
                    "primaryColor": "#112233",
                    "cornerRadius": 24
                  },
                  "telemetry": {
                    "enabled": true,
                    "traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                    "tracestate": "vendor=value"
                  },
                  "features": {
                    "showLineItems": true,
                    "showInvoiceDownload": true,
                    "showReceiptDownload": true,
                    "allowPaymentMethodChange": false
                  }
                }
            """.trimIndent(),
        )

        assertEquals("or_test", configuration.orderId)
        assertEquals("Complete contribution", configuration.title)
        assertEquals("merchant-app://inttegro-return", configuration.returnUrl)
        assertEquals(
            PaymentSheetConfiguration.Appearance.Theme.DARK,
            configuration.appearance.theme,
        )
        assertEquals("#112233", configuration.appearance.primaryColor)
        assertEquals(24f, configuration.appearance.cornerRadius)
        assertEquals(true, configuration.telemetry.enabled)
        assertEquals(
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
            configuration.telemetry.traceParent,
        )
        assertEquals("vendor=value", configuration.telemetry.traceState)
        assertEquals(true, configuration.features.showLineItems)
        assertEquals(true, configuration.features.showInvoiceDownload)
        assertEquals(true, configuration.features.showReceiptDownload)
        assertEquals(false, configuration.features.allowPaymentMethodChange)
    }

    @Test
    fun rejectsMalformedNestedConfiguration() {
        val error = assertThrows(PaymentSheetException::class.java) {
            PaymentSheetBridgeContract.configuration(
                """{"orderId":"or_test","appearance":{"cornerRadius":"large"}}""",
            )
        }

        assertEquals("invalid_configuration", error.code)
    }

    @Test
    fun rejectsUnknownTheme() {
        val error = assertThrows(PaymentSheetException::class.java) {
            PaymentSheetBridgeContract.configuration(
                """{"orderId":"or_test","appearance":{"theme":"sepia"}}""",
            )
        }

        assertEquals("invalid_configuration", error.code)
    }

    @Test
    fun decodesCustomerSelectedPurchaseIntent() {
        val configuration = PaymentSheetBridgeContract.configuration(
            """{"purchaseIntentId":"sale_test"}""",
        )

        assertEquals("sale_test", configuration.purchaseIntentId)
        assertEquals(null, configuration.orderId)
    }

    @Test
    fun rejectsLegacyWalletConfiguration() {
        val error = assertThrows(PaymentSheetException::class.java) {
            PaymentSheetBridgeContract.configuration(
                """{"orderId":"or_test","wallets":{"googlePayEnvironment":"test"}}""",
            )
        }

        assertEquals("invalid_configuration", error.code)
    }

    @Test
    fun encodesOnlyTerminalPublicResults() {
        val order = CheckoutOrder(
            id = "or_test",
            status = CheckoutOrder.Status.PAID,
            merchant = CheckoutOrder.Merchant("Acme"),
            amount = CheckoutOrder.Money(1_500, "ghs"),
        )
        val completed = JSONObject(
            PaymentSheetBridgeContract.result(
                PaymentSheetResult.Completed(
                    CheckoutEvent(
                        type = CheckoutEvent.Type.COMPLETED,
                        occurredAt = Instant.parse("2026-10-16T10:00:00Z"),
                        flowId = "550e8400-e29b-41d4-a716-446655440000",
                        sequence = 7,
                        order = order,
                    ),
                ),
            ),
        )
        assertEquals("completed", completed.getString("type"))
        assertEquals("or_test", completed.getJSONObject("order").getString("id"))

        val failed = JSONObject(
            PaymentSheetBridgeContract.result(
                PaymentSheetResult.Failed(
                    CheckoutEvent(
                        type = CheckoutEvent.Type.FAILED,
                        occurredAt = Instant.parse("2026-10-16T10:01:00Z"),
                        flowId = "550e8400-e29b-41d4-a716-446655440000",
                        sequence = 8,
                        order = order,
                        failure = CheckoutFailure(
                            code = "payment_failed",
                            message = "Payment failed.",
                            recoverable = false,
                        ),
                    ),
                ),
            ),
        )
        assertEquals("failed", failed.getString("type"))
        assertEquals(
            "payment_failed",
            failed.getJSONObject("failure").getString("code"),
        )
        assertEquals(false, failed.getJSONObject("failure").getBoolean("recoverable"))
    }
}
