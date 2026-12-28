package com.inttegro.payments

import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * One ordered, privacy-safe diagnostic event from a payment-sheet flow.
 *
 * Events exclude Order and Payment IDs, payer data, payment-method details,
 * bodies, redirect URLs, and raw error messages. Use [flowId] and [requestId]
 * for targeted correlation rather than metric dimensions.
 *
 * @property flowId Random identifier shared by one presentation.
 * @property sequence Monotonically increasing event number within the flow.
 * @property name Stable lifecycle or transport event name.
 * @property timestamp Time at which the native SDK emitted the event.
 * @property operation Fixed Checkout operation name for network events.
 * @property httpStatusCode HTTP status when a response was received.
 * @property requestId Bounded Inttegro request ID for support correlation.
 * @property retryAfterSeconds Bounded server-directed retry delay.
 * @property errorType Privacy-safe category rather than a raw message.
 */
data class PaymentSheetTelemetryEvent(
    val flowId: String,
    val sequence: Int,
    val name: Name,
    val timestamp: Instant,
    val operation: String? = null,
    val httpStatusCode: Int? = null,
    val requestId: String? = null,
    val retryAfterSeconds: Int? = null,
    val errorType: String? = null,
) {
    /**
     * Stable event names shared by native and cross-platform SDKs.
     *
     * @property wireValue Exact name emitted across the platform bridge.
     */
    enum class Name(val wireValue: String) {
        /** The native sheet became visible. */
        SHEET_PRESENTED("inttegro.payment_sheet.presented"),
        /** Checkout retrieval began. */
        CHECKOUT_LOAD_STARTED("inttegro.checkout.load.started"),
        /** Checkout retrieval produced a valid client-safe session. */
        CHECKOUT_LOAD_SUCCEEDED("inttegro.checkout.load.succeeded"),
        /** Checkout retrieval failed. */
        CHECKOUT_LOAD_FAILED("inttegro.checkout.load.failed"),
        /** A payment mutation began. */
        PAYMENT_ATTEMPT_STARTED("inttegro.payment.attempt.started"),
        /** A recoverable payment attempt failed. */
        PAYMENT_ATTEMPT_FAILED("inttegro.payment.attempt.failed"),
        /** Checkout requires a confirmation code. */
        CONFIRMATION_REQUIRED("inttegro.payment.confirmation.required"),
        /** Checkout is waiting for provider or device authorization. */
        AUTHORIZATION_REQUIRED("inttegro.payment.authorization.required"),
        /** The SDK is polling Checkout for authoritative state. */
        STATUS_POLLING("inttegro.payment.status.polling"),
        /** The sheet reached its Checkout-confirmed success state. */
        SHEET_COMPLETED("inttegro.payment_sheet.completed"),
        /** The payer dismissed the sheet. */
        SHEET_CANCELED("inttegro.payment_sheet.canceled"),
        /** A terminal SDK failure closed the flow. */
        SHEET_FAILED("inttegro.payment_sheet.failed"),
        /** The Checkout transport prepared a request. */
        REQUEST_PREPARED("inttegro.request.prepared"),
        /** An HTTP attempt began, including a safe retry. */
        HTTP_ATTEMPT_STARTED("inttegro.http.attempt.started"),
        /** A Checkout response arrived. */
        RESPONSE_RECEIVED("inttegro.response.received"),
        /** A Checkout response passed structural decoding. */
        RESPONSE_DECODED("inttegro.response.decoded"),
        /** A Checkout transport or decoding operation failed. */
        REQUEST_FAILED("inttegro.request.failed"),
    }

}

/** Host callback for ordered diagnostic events. */
fun interface PaymentSheetTelemetryListener {
    /** Records one privacy-safe event without blocking the payment flow. */
    fun onEvent(event: PaymentSheetTelemetryEvent)
}

/**
 * Dependency-free telemetry source owned by the host application.
 *
 * Inttegro installs no exporter. The listener runs synchronously after sequence
 * allocation, so it should hand expensive recording work to the application's
 * diagnostics pipeline.
 *
 * @param configuration Enablement and optional W3C trace context.
 * @param listener Application receiver, or null to emit nothing.
 * @property flowId Random identifier shared by every event from this source.
 */
class PaymentSheetTelemetry @JvmOverloads constructor(
    configuration: PaymentSheetConfiguration.Telemetry = PaymentSheetConfiguration.Telemetry(),
    private val listener: PaymentSheetTelemetryListener? = null,
    val flowId: String = UUID.randomUUID().toString(),
) {
    private val enabled = configuration.enabled
    private val traceParent = configuration.validTraceParent()
    private val traceState = configuration.validTraceState()
    private val sequence = AtomicInteger(0)

    internal fun emit(
        name: PaymentSheetTelemetryEvent.Name,
        operation: String? = null,
        httpStatusCode: Int? = null,
        requestId: String? = null,
        retryAfterSeconds: Int? = null,
        errorType: String? = null,
    ) {
        if (!enabled || listener == null) return
        val boundedRequestId = requestId?.takeIf {
            it.toByteArray(Charsets.UTF_8).size in 1..255
        }
        val boundedRetryAfter = retryAfterSeconds?.takeIf { it in 0..300 }
        listener.onEvent(
            PaymentSheetTelemetryEvent(
                flowId = flowId,
                sequence = sequence.incrementAndGet(),
                name = name,
                timestamp = Instant.now(),
                operation = operation,
                httpStatusCode = httpStatusCode,
                requestId = boundedRequestId,
                retryAfterSeconds = boundedRetryAfter,
                errorType = errorType,
            ),
        )
    }

    internal fun traceHeaders(): Map<String, String> = if (!enabled) {
        emptyMap()
    } else {
        buildMap {
            traceParent?.let { put("traceparent", it) }
            traceState?.let { put("tracestate", it) }
        }
    }

    /** Stable privacy-safe error classification used by native SDK internals. */
    companion object {
        internal fun safeErrorType(error: Throwable): String = when (error) {
            is PaymentSheetException -> safeErrorType(error.code)
            else -> "sdk_error"
        }

        internal fun safeErrorType(code: String): String {
            if (code.matches(Regex("^checkout_http_[1-5][0-9]{2}$"))) return code
            return if (code in SAFE_ERROR_TYPES) code else "sdk_error"
        }

        private val SAFE_ERROR_TYPES = setOf(
            "checkout_expired",
            "checkout_unavailable",
            "confirmation_failed",
            "confirmation_request_failed",
            "invalid_checkout_response",
            "payment_method_required",
            "payment_requires_action",
            "payment_sheet_already_presented",
            "payment_sheet_failed",
            "unsupported_payment_method",
        )
    }
}
