package com.inttegro.payments

import org.json.JSONObject

/** Shared JSON boundary used by React Native and Flutter platform adapters. */
internal object PaymentSheetBridgeContract {
    fun configuration(payload: String): PaymentSheetConfiguration = try {
        val value = JSONObject(payload)
        val orderId = value.optionalString("orderId")?.trim()
        val purchaseIntentId = value.optionalString("purchaseIntentId")?.trim()
        if ((orderId != null) == (purchaseIntentId != null)) {
            throw IllegalArgumentException(
                "Provide exactly one of orderId or purchaseIntentId",
            )
        }
        if (value.has("wallets")) {
            throw IllegalArgumentException(
                "wallets is not supported; Apple Pay and Google Pay are not available",
            )
        }
        val appearance = value.optionalObject("appearance")
        val telemetry = value.optionalObject("telemetry")
        val features = value.optionalObject("features")
        PaymentSheetConfiguration(
            orderId = orderId,
            purchaseIntentId = purchaseIntentId,
            title = value.optionalString("title")?.trim() ?: "Payment",
            returnUrl = value.optionalString("returnURL"),
            appearance = PaymentSheetConfiguration.Appearance(
                theme = appearance?.optionalTheme()
                    ?: PaymentSheetConfiguration.Appearance.Theme.SYSTEM,
                primaryColor = appearance?.optionalString("primaryColor"),
                backgroundColor = appearance?.optionalString("backgroundColor"),
                textColor = appearance?.optionalString("textColor"),
                cornerRadius = appearance?.optionalNumber("cornerRadius")?.toFloat(),
            ),
            telemetry = PaymentSheetConfiguration.Telemetry(
                enabled = telemetry?.optionalBoolean("enabled") ?: true,
                traceParent = telemetry?.optionalString("traceparent"),
                traceState = telemetry?.optionalString("tracestate"),
            ),
            features = PaymentSheetConfiguration.Features(
                showLineItems = features?.optionalBoolean("showLineItems") ?: false,
                showInvoiceDownload = features?.optionalBoolean("showInvoiceDownload") ?: false,
                showReceiptDownload = features?.optionalBoolean("showReceiptDownload") ?: false,
                allowPaymentMethodChange =
                    features?.optionalBoolean("allowPaymentMethodChange") ?: true,
            ),
        )
    } catch (error: PaymentSheetException) {
        throw error
    } catch (error: Exception) {
        throw PaymentSheetException(
            code = "invalid_configuration",
            message = error.message ?: "The payment sheet configuration is invalid.",
        )
    }

    fun result(result: PaymentSheetResult): String = when (result) {
        is PaymentSheetResult.Completed -> result.event.bridgePayload()
        is PaymentSheetResult.Canceled -> result.event.bridgePayload()
        is PaymentSheetResult.Failed -> result.event.bridgePayload()
    }
}

private fun JSONObject.optionalTheme(): PaymentSheetConfiguration.Appearance.Theme? =
    optionalString("theme")?.let { value ->
        PaymentSheetConfiguration.Appearance.Theme.entries.firstOrNull {
            it.wireValue == value
        } ?: throw IllegalArgumentException(
            "appearance.theme must be light, dark, or system",
        )
    }

private fun JSONObject.requiredString(name: String): String =
    optionalString(name) ?: throw IllegalArgumentException("$name must be a string")

private fun JSONObject.optionalString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return opt(name) as? String
        ?: throw IllegalArgumentException("$name must be a string")
}

private fun JSONObject.optionalObject(name: String): JSONObject? {
    if (!has(name) || isNull(name)) return null
    return opt(name) as? JSONObject
        ?: throw IllegalArgumentException("$name must be an object")
}

private fun JSONObject.optionalNumber(name: String): Number? {
    if (!has(name) || isNull(name)) return null
    return opt(name) as? Number
        ?: throw IllegalArgumentException("$name must be a number")
}

private fun JSONObject.optionalBoolean(name: String): Boolean? {
    if (!has(name) || isNull(name)) return null
    return opt(name) as? Boolean
        ?: throw IllegalArgumentException("$name must be a boolean")
}
