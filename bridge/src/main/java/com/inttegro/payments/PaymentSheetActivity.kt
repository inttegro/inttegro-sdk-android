package com.inttegro.payments

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Internal Activity-backed presentation host for framework adapters.
 *
 * Native Compose applications should render [InttegroPaymentSheet] directly.
 * React Native and Flutter use [PaymentSheetLauncher], which scopes configuration
 * and telemetry state to one Activity result flow.
 */
internal class PaymentSheetActivity : ComponentActivity() {
    private val finished = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val flowId = intent.getStringExtra(EXTRA_FLOW_ID) ?: UUID.randomUUID().toString()
        val configuration = try {
            PaymentSheetBridgeContract.configuration(
                requireNotNull(intent.getStringExtra(EXTRA_CONFIGURATION)),
            )
        } catch (error: Exception) {
            val event = CheckoutEvent(
                type = CheckoutEvent.Type.FAILED,
                occurredAt = Instant.now(),
                flowId = flowId,
                sequence = 1,
                failure = CheckoutFailure(
                    code = (error as? PaymentSheetException)?.code
                        ?: "invalid_configuration",
                    message = error.message
                        ?: "The payment sheet configuration is invalid.",
                    recoverable = false,
                ),
            )
            PaymentSheetLauncher.lifecycle(flowId).onEvent(event)
            finishWith(
                PaymentSheetResult.Failed(event),
            )
            return
        }
        val telemetry = PaymentSheetLauncher.telemetry(configuration, flowId)

        setContent {
            InttegroPaymentSheet(
                configuration = configuration,
                onResult = ::finishWith,
                onDismissRequest = {},
                telemetry = telemetry,
                eventListener = PaymentSheetLauncher.lifecycle(flowId),
            )
        }
    }

    private fun finishWith(result: PaymentSheetResult) {
        if (!finished.compareAndSet(false, true)) return
        setResult(
            Activity.RESULT_OK,
            Intent()
                .putExtra(EXTRA_RESULT, PaymentSheetBridgeContract.result(result))
                .putExtra(EXTRA_FLOW_ID, intent.getStringExtra(EXTRA_FLOW_ID)),
        )
        finish()
        overridePendingTransition(0, 0)
    }

    /** Intent keys shared with the framework launcher. */
    companion object {
        internal const val EXTRA_CONFIGURATION = "com.inttegro.sdk.configuration"
        internal const val EXTRA_RESULT = "com.inttegro.sdk.result"
        internal const val EXTRA_FLOW_ID = "com.inttegro.sdk.telemetry_flow_id"
    }
}

/** Receives a bridge-safe JSON diagnostic payload for a framework adapter. */
fun interface PaymentSheetBridgeEventListener {
    /** Handles one ordered event emitted by the active native sheet. */
    fun onEvent(payload: String)
}

/**
 * Stable Activity launcher consumed by the official React Native and Flutter SDKs.
 *
 * It validates versioned JSON before creating an Intent, correlates telemetry
 * with that presentation, and releases listeners when the result is decoded.
 * Native Compose applications should prefer [InttegroPaymentSheet].
 */
object PaymentSheetLauncher {
    private val lifecycleListeners =
        ConcurrentHashMap<String, PaymentSheetBridgeEventListener>()
    private val telemetryListeners =
        ConcurrentHashMap<String, PaymentSheetBridgeEventListener>()

    /** Validates framework configuration without presenting UI. */
    @JvmStatic
    @Throws(PaymentSheetException::class)
    fun validateConfiguration(payload: String) {
        PaymentSheetBridgeContract.configuration(payload)
    }

    /**
     * Creates an Intent for one isolated native presentation.
     *
     * @param context Context used to target [PaymentSheetActivity].
     * @param payload Versioned configuration JSON from the framework wrapper.
     * @param eventListener Optional receiver for public lifecycle events.
     * @param telemetryListener Optional receiver for diagnostic telemetry.
     */
    @JvmStatic
    @Throws(PaymentSheetException::class)
    @JvmOverloads
    fun createIntent(
        context: Context,
        payload: String,
        eventListener: PaymentSheetBridgeEventListener? = null,
        telemetryListener: PaymentSheetBridgeEventListener? = null,
    ): Intent {
        validateConfiguration(payload)
        val flowId = UUID.randomUUID().toString()
        eventListener?.let { lifecycleListeners[flowId] = it }
        telemetryListener?.let { telemetryListeners[flowId] = it }
        return Intent(context, PaymentSheetActivity::class.java)
            .putExtra(PaymentSheetActivity.EXTRA_CONFIGURATION, payload)
            .putExtra(PaymentSheetActivity.EXTRA_FLOW_ID, flowId)
    }

    /** Returns bridge-safe terminal result JSON and releases its listener. */
    @JvmStatic
    fun resultFrom(data: Intent?): String? {
        release(data)
        return data?.getStringExtra(PaymentSheetActivity.EXTRA_RESULT)
    }

    /** Releases telemetry state when an Activity result will not be decoded. */
    @JvmStatic
    fun release(intent: Intent?) {
        intent?.getStringExtra(PaymentSheetActivity.EXTRA_FLOW_ID)?.let { flowId ->
            lifecycleListeners.remove(flowId)
            telemetryListeners.remove(flowId)
        }
    }

    internal fun telemetry(
        configuration: PaymentSheetConfiguration,
        flowId: String,
    ): PaymentSheetTelemetry = PaymentSheetTelemetry(
        configuration = configuration.telemetry,
        listener = PaymentSheetTelemetryListener { event ->
            telemetryListeners[flowId]?.onEvent(event.bridgePayload())
        },
        flowId = flowId,
    )

    internal fun lifecycle(flowId: String): CheckoutEventListener =
        CheckoutEventListener { event ->
            lifecycleListeners[flowId]?.onEvent(event.bridgePayload())
        }
}

internal fun PaymentSheetTelemetryEvent.bridgePayload(): String = JSONObject().apply {
    put("flowId", flowId)
    put("sequence", sequence)
    put("name", name.wireValue)
    put("timestamp", timestamp.toString())
    operation?.let { put("operation", it) }
    httpStatusCode?.let { put("httpStatusCode", it) }
    requestId?.let { put("requestId", it) }
    retryAfterSeconds?.let { put("retryAfterSeconds", it) }
    errorType?.let { put("errorType", it) }
}.toString()

internal fun CheckoutEvent.bridgePayload(): String = JSONObject().apply {
    put("type", type.wireValue)
    put("occurredAt", occurredAt.toString())
    put("flowId", flowId)
    put("sequence", sequence)
    order?.let { put("order", it.bridgePayload()) }
    action?.let { put("action", it.bridgePayload()) }
    failure?.let { put("failure", it.bridgePayload()) }
    complete?.let { put("complete", it) }
    paymentMethod?.let { put("paymentMethod", it) }
}.toString()

internal fun CheckoutOrder.bridgePayload(): JSONObject = JSONObject().apply {
    put("id", id)
    put("status", status.wireValue)
    put("merchant", JSONObject().put("displayName", merchant.displayName))
    put("amount", amount.bridgePayload())
    expiresAt?.let { put("expiresAt", it.toString()) }
    put(
        "lineItems",
        org.json.JSONArray().apply {
            lineItems.forEach { put(it.bridgePayload()) }
        },
    )
    put("documents", documents.bridgePayload())
}

private fun CheckoutOrder.Money.bridgePayload() = JSONObject()
    .put("value", value)
    .put("currency", currency)

private fun CheckoutOrder.LineItem.bridgePayload() = JSONObject().apply {
    put("id", id)
    put("name", name)
    quantity?.let { put("quantity", it) }
    put("total", total.bridgePayload())
}

private fun CheckoutOrder.Documents.bridgePayload() = JSONObject().apply {
    invoiceUrl?.let { put("invoiceUrl", it) }
    receiptUrl?.let { put("receiptUrl", it) }
}

private fun CheckoutAction.bridgePayload() = JSONObject().apply {
    put("type", type.wireValue)
    expiresAt?.let { put("expiresAt", it.toString()) }
}

private fun CheckoutFailure.bridgePayload() = JSONObject()
    .put("code", code)
    .put("message", message)
    .put("recoverable", recoverable)
