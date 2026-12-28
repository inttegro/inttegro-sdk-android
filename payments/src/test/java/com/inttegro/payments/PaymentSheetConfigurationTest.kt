package com.inttegro.payments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PaymentSheetConfigurationTest {
    @Test
    fun acceptsValidConfiguration() {
        val configuration = PaymentSheetConfiguration(
            orderId = "or_test",
            title = "Complete contribution",
            returnUrl = "merchant-app://inttegro-return",
            appearance = PaymentSheetConfiguration.Appearance(
                theme = PaymentSheetConfiguration.Appearance.Theme.DARK,
                cornerRadius = 16f,
            ),
        )

        assertEquals("or_test", configuration.orderId)
        assertEquals("Complete contribution", configuration.title)
        assertEquals(
            PaymentSheetConfiguration.Appearance.Theme.DARK,
            configuration.appearance.theme,
        )
    }

    @Test
    fun acceptsCustomerSelectedPurchaseIntent() {
        val configuration = PaymentSheetConfiguration(
            purchaseIntentId = "sale_test",
        )

        assertEquals("sale_test", configuration.purchaseIntentId)
        assertEquals(null, configuration.orderId)
    }

    @Test
    fun rejectsAmbiguousCheckoutReference() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                purchaseIntentId = "sale_test",
            )
        }
    }

    @Test
    fun rejectsBlankOrderId() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration("   ")
        }
    }

    @Test
    fun rejectsBlankTitle() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(orderId = "or_test", title = "   ")
        }
    }

    @Test
    fun rejectsOutOfRangeCornerRadius() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                appearance = PaymentSheetConfiguration.Appearance(cornerRadius = 41f),
            )
        }
    }

    @Test
    fun rejectsRelativeReturnUrl() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                returnUrl = "/inttegro-return",
            )
        }
    }

    @Test
    fun rejectsMalformedAppearanceColor() {
        assertThrows(IllegalArgumentException::class.java) {
            PaymentSheetConfiguration(
                orderId = "or_test",
                appearance = PaymentSheetConfiguration.Appearance(primaryColor = "purple"),
            )
        }
    }
}
