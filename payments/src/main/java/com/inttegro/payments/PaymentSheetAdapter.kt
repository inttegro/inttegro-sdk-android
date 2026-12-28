package com.inttegro.payments

import java.time.Instant

/**
 * Operations required by Inttegro's native payment state machine.
 *
 * [CheckoutPaymentSheetAdapter] is the production implementation. Supply a
 * custom adapter only for deterministic previews, tests, or a controlled
 * transport that preserves Checkout's read-and-pay security boundary. Retries
 * must be idempotent and delayed methods must remain pending until authoritative
 * completion.
 */
interface PaymentSheetAdapter {
    /**
     * Retrieves the client-safe Checkout projection for a finalized Order.
     *
     * @param configuration Validated configuration containing the public Order ID.
     * @return Immutable display and collection data for this presentation.
     */
    suspend fun retrieve(configuration: PaymentSheetConfiguration): PaymentSheetSession

    /** Loads the client-safe Buy-link choices without creating an Order. */
    suspend fun retrievePurchaseIntent(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetPurchaseIntent = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "This adapter does not support Purchase Intents.",
    )

    /** Creates the Order and starts payment from the payer-confirmed Buy-link values. */
    suspend fun payPurchaseIntent(
        configuration: PaymentSheetConfiguration,
        intent: PaymentSheetPurchaseIntent,
        purchaseSelection: PaymentSheetPurchaseSelection,
        paymentSelection: PaymentSheetPaymentSelection,
    ): PaymentSheetPurchasePaymentResult = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "This adapter does not support Purchase Intents.",
    )

    /** Updates the amount on the same finalized Order before payment starts. */
    suspend fun updateAmount(
        configuration: PaymentSheetConfiguration,
        orderId: String,
        lineItemId: String,
        amount: PaymentSheetSession.Money,
    ): PaymentSheetSession = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "This adapter does not support changing customer-selected amounts.",
    )

    /**
     * Starts or safely retries payment using the payer's current selection.
     *
     * @return Completion, a confirmation challenge, or pending authorization.
     */
    suspend fun pay(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        selection: PaymentSheetPaymentSelection,
    ): PaymentSheetPaymentOutcome

    /** Requests a replacement code for a recoverable confirmation challenge. */
    suspend fun requestConfirmation(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
    ): PaymentSheetPaymentOutcome

    /** Submits the payer's numeric token for the active confirmation challenge. */
    suspend fun confirmPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
        token: String,
    ): PaymentSheetPaymentOutcome

    /** Refreshes authoritative state after provider authorization or processing. */
    suspend fun refreshPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
    ): PaymentSheetPaymentOutcome
}

/**
 * Adapter that fails safely when Checkout transport has not been configured.
 *
 * This is useful for explicit dependency construction and tests; the prebuilt
 * payment sheet uses [CheckoutPaymentSheetAdapter] by default.
 */
object UnavailablePaymentSheetAdapter : PaymentSheetAdapter {
    override suspend fun retrieve(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetSession = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "The client Checkout transport has not been configured.",
    )

    override suspend fun pay(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        selection: PaymentSheetPaymentSelection,
    ): PaymentSheetPaymentOutcome = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "The client Checkout transport has not been configured.",
    )

    override suspend fun requestConfirmation(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
    ): PaymentSheetPaymentOutcome = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "The client Checkout transport has not been configured.",
    )

    override suspend fun confirmPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
        token: String,
    ): PaymentSheetPaymentOutcome = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "The client Checkout transport has not been configured.",
    )

    override suspend fun refreshPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
    ): PaymentSheetPaymentOutcome = throw PaymentSheetException(
        "checkout_transport_unavailable",
        "The client Checkout transport has not been configured.",
    )
}

/**
 * Stable exception raised by payment-sheet adapters.
 *
 * @property code Machine-readable category suitable for application branching.
 * @property message Payer-safe or developer-facing description.
 * @property requestId Inttegro request identifier for support correlation.
 * @property retryAfterSeconds Server-directed delay before retrying the operation.
 */
class PaymentSheetException(
    val code: String,
    override val message: String,
    val requestId: String? = null,
    val retryAfterSeconds: Int? = null,
) : Exception(message)

internal object PreviewPaymentSheetAdapter : PaymentSheetAdapter {
    override suspend fun retrieve(configuration: PaymentSheetConfiguration) = PaymentSheetSession(
        id = "or_preview",
        merchant = PaymentSheetSession.Merchant(
            displayName = "Northstar Coffee",
            supportText = "Payments secured by Inttegro",
        ),
        amount = PaymentSheetSession.Money(2_450, "GHS"),
        paymentMethods = listOf(
            PaymentSheetSession.PaymentMethod(
                id = "wallet",
                kind = PaymentSheetSession.PaymentMethod.Kind.ZEBO_WALLET,
                label = "Zebo Wallet",
                detail = "Available balance",
            ),
            PaymentSheetSession.PaymentMethod(
                id = "mobile-money",
                kind = PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY,
                source = PaymentSheetSession.PaymentMethod.Source.NEW,
                label = "Mobile money",
                detail = "Choose a provider after continuing",
            ),
        ),
        expiresAt = Instant.now().plusSeconds(15 * 60),
    )

    override suspend fun pay(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        selection: PaymentSheetPaymentSelection,
    ): PaymentSheetPaymentOutcome = PaymentSheetPaymentOutcome.Completed()

    override suspend fun requestConfirmation(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
    ): PaymentSheetPaymentOutcome = PaymentSheetPaymentOutcome.RequiresConfirmation(
        PaymentSheetConfirmationChallenge(recipient = "••• ••• 0042", sentVia = "sms"),
    )

    override suspend fun confirmPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
        token: String,
    ): PaymentSheetPaymentOutcome = PaymentSheetPaymentOutcome.Completed()

    override suspend fun refreshPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
    ): PaymentSheetPaymentOutcome = PaymentSheetPaymentOutcome.Completed()
}
