package com.inttegro.payments

import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class CheckoutLifecycle(
    val flowId: String = UUID.randomUUID().toString(),
    private val listener: CheckoutEventListener? = null,
) {
    private val sequence = AtomicInteger(0)

    fun emit(
        type: CheckoutEvent.Type,
        order: CheckoutOrder? = null,
        action: CheckoutAction? = null,
        failure: CheckoutFailure? = null,
        complete: Boolean? = null,
        paymentMethod: String? = null,
    ): CheckoutEvent = CheckoutEvent(
        type = type,
        occurredAt = Instant.now(),
        flowId = flowId,
        sequence = sequence.incrementAndGet(),
        order = order,
        action = action,
        failure = failure,
        complete = complete,
        paymentMethod = paymentMethod,
    ).also { listener?.onEvent(it) }
}

internal fun PaymentSheetFailure.toCheckoutFailure(recoverable: Boolean) = CheckoutFailure(
    code = code,
    message = when (code) {
        "checkout_expired" -> "This checkout has expired."
        "unsupported_payment_method" ->
            "This payment method is not supported by this SDK version."
        else -> if (recoverable) {
            "The payment did not complete. Check the details and try again."
        } else {
            "Checkout could not continue. Try again or contact the merchant."
        }
    },
    recoverable = recoverable,
)
