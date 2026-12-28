package com.inttegro.payments

import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.util.Currency

/**
 * Everything Inttegro needs to prepare one native Checkout presentation.
 *
 * Pass either the public Order ID returned by your backend after finalization,
 * or a public Buy link backed by a Purchase Intent. This type
 * intentionally has no merchant API key, amount, currency, or merchant identity
 * fields: Checkout remains authoritative for those values.
 *
 * @property orderId Public identifier of the finalized Order.
 * @property purchaseIntentId Public Buy link identifier that Checkout presents
 * before creating an Order when the payer continues to payment selection.
 * @property returnUrl Application URL used after a provider handoff.
 * @property appearance Restrained native appearance overrides.
 * @property telemetry Host-owned diagnostics and trace-context options.
 * @property features Optional content and post-payment actions.
 * @property title Visible payment-sheet heading. Defaults to `Payment`.
 * @throws IllegalArgumentException when a value fails synchronous validation.
 */
data class PaymentSheetConfiguration(
    val orderId: String? = null,
    val purchaseIntentId: String? = null,
    val returnUrl: String? = null,
    val appearance: Appearance = Appearance(),
    val telemetry: Telemetry = Telemetry(),
    val features: Features = Features(),
    val title: String = "Payment",
) {
    /**
     * Optional content and actions exposed by the payment sheet.
     *
     * These settings change presentation only. They cannot modify the Order,
     * shipping details, commercial terms, or the customer that owns an attached
     * payment method.
     *
     * @property showLineItems Offer a collapsed, expandable Order summary.
     * Opening it promotes the sheet to its full-height state before showing
     * Checkout-provided line items.
     * @property showInvoiceDownload Offer an invoice after successful payment
     * when Checkout returns one.
     * @property showReceiptDownload Offer a receipt after successful payment
     * when Checkout returns one.
     * @property allowPaymentMethodChange Let the payer replace an attached
     * payment method. Collection remains available when no method is attached.
     */
    data class Features(
        val showLineItems: Boolean = false,
        val showInvoiceDownload: Boolean = false,
        val showReceiptDownload: Boolean = false,
        val allowPaymentMethodChange: Boolean = true,
    )

    /**
     * Host-owned diagnostic and distributed-tracing options.
     *
     * Inttegro installs no exporter. Disabling telemetry prevents diagnostic
     * event emission and trace-header propagation, but not Checkout lifecycle
     * delivery.
     *
     * @property enabled Whether diagnostics and trace propagation are enabled.
     * @property traceParent Valid W3C `traceparent` supplied by the host.
     * @property traceState Optional W3C `tracestate`, limited to 512 UTF-8 bytes
     * and no newline characters.
     */
    data class Telemetry(
        val enabled: Boolean = true,
        val traceParent: String? = null,
        val traceState: String? = null,
    ) {
        internal fun validTraceParent(): String? = traceParent?.takeIf {
            TRACE_PARENT.matches(it)
        }

        internal fun validTraceState(): String? = traceState?.takeIf {
            it.toByteArray(Charsets.UTF_8).size <= 512 && '\r' !in it && '\n' !in it
        }

        private companion object {
            val TRACE_PARENT = Regex(
                "^(?!ff)[0-9a-f]{2}-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$",
            )
        }
    }

    /**
     * Restrained visual overrides applied to the native sheet.
     *
     * Omit values to inherit Material and application defaults. Native layout,
     * controls, accessibility behavior, and state semantics remain owned by the
     * SDK.
     *
     * @property theme Color scheme for this sheet. `SYSTEM` follows the device.
     * @property primaryColor Primary action color as `#RRGGBB` or `#RRGGBBAA`.
     * @property backgroundColor Sheet surface color in hexadecimal notation.
     * @property textColor Primary foreground color in hexadecimal notation.
     * @property cornerRadius Preferred top corner radius from 0 through 40 dp.
     */
    data class Appearance(
        val primaryColor: String? = null,
        val backgroundColor: String? = null,
        val textColor: String? = null,
        val cornerRadius: Float? = null,
        val theme: Theme = Theme.SYSTEM,
    ) {
        /**
         * Color scheme for the sheet. The default follows the device.
         *
         * @property wireValue Stable value used by the React Native and Flutter bridges.
         */
        enum class Theme(val wireValue: String) {
            LIGHT("light"),
            DARK("dark"),
            SYSTEM("system"),
        }
    }

    init {
        require((!orderId.isNullOrBlank()) xor (!purchaseIntentId.isNullOrBlank())) {
            "Provide exactly one of orderId or purchaseIntentId"
        }
        require(title.trim().let { it.isNotEmpty() && it.length <= 120 }) {
            "title must be between 1 and 120 characters"
        }
        require(appearance.cornerRadius == null || appearance.cornerRadius in 0f..40f) {
            "appearance.cornerRadius must be between 0 and 40"
        }
        mapOf(
            "primaryColor" to appearance.primaryColor,
            "backgroundColor" to appearance.backgroundColor,
            "textColor" to appearance.textColor,
        ).forEach { (name, color) ->
            require(color == null || HEX_COLOR.matches(color)) {
                "appearance.$name must be a six or eight digit hex color"
            }
        }
        require(returnUrl == null || URI_PATTERN.matches(returnUrl)) {
            "returnUrl must be an absolute URL"
        }
        require(telemetry.traceParent == null || telemetry.validTraceParent() != null) {
            "telemetry.traceparent must be a valid W3C trace parent"
        }
        require(telemetry.traceState == null || telemetry.validTraceState() != null) {
            "telemetry.tracestate must be at most 512 bytes without newlines"
        }
    }

    /** Validation patterns shared by configuration construction. */
    companion object {
        private val URI_PATTERN = Regex("^[A-Za-z][A-Za-z0-9+.-]*:.*$")
        private val HEX_COLOR = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
    }
}

/**
 * Client-safe amount policy for creating or changing a customer-selected checkout.
 *
 * Suggested amounts are conveniences rather than an allow-list. The payer may
 * submit any value inside [minimum, maximum], and Checkout remains authoritative.
 * [purchaseIntentId] is present while collecting Buy-link choices that will be
 * submitted to prepare the Order before payment selection.
 * [orderId] and [lineItemId] are present while changing a customer-selected
 * line on a still-pristine existing Order.
 *
 * @property purchaseIntentId Public Buy link identifier for order preparation.
 * @property orderId Public Order identifier when the payer is repricing an existing line item.
 * @property lineItemId Public identifier of the customer-selected line item being repriced.
 * @property merchantName Merchant name shown alongside the amount-selection experience.
 * @property productName Product name that gives the payer context for the amount they choose.
 * @property productAbout Optional product description supplied by the merchant.
 * @property currency ISO 4217 currency code shared by the range and suggested amounts.
 * @property minimum Smallest amount, in minor units, that Checkout will accept.
 * @property maximum Optional largest amount, in minor units, that Checkout will accept.
 * @property suggestions Convenient merchant-provided amounts; payers may still enter any valid amount.
 * @property expiresAt Time after which this policy must be fetched again before it is submitted.
 */
data class PaymentSheetAmountSelection(
    val purchaseIntentId: String? = null,
    val orderId: String? = null,
    val lineItemId: String? = null,
    val merchantName: String,
    val productName: String,
    val productAbout: String? = null,
    val currency: String,
    val minimum: Long,
    val maximum: Long? = null,
    val suggestions: List<Suggestion> = emptyList(),
    val expiresAt: Instant? = null,
) {
    /**
     * One convenient amount proposed by the merchant.
     *
     * @property id Stable identifier used when submitting the selected suggestion.
     * @property value Suggested amount in the currency's minor unit.
     * @property recommended Whether the merchant visually recommends this suggestion.
     */
    data class Suggestion(
        val id: String,
        val value: Long,
        val recommended: Boolean = false,
    )
}

/**
 * Public Buy link choices shown before the payer selects Continue.
 *
 * @property id Public Purchase Intent identifier for the Buy link.
 * @property merchantName Merchant name shown to the payer.
 * @property products Products or variants the payer can select.
 * @property defaultProductId Identifier of the initially selected product.
 * @property variantAxes Merchant-defined choices used to distinguish variants.
 * @property minimumQuantity Smallest permitted purchase quantity.
 * @property maximumQuantity Largest permitted quantity when the offer sets a limit.
 * @property expiresAt Time when this offer expires, if specified.
 */
data class PaymentSheetPurchaseIntent(
    val id: String,
    val merchantName: String,
    val products: List<Product>,
    val defaultProductId: String,
    val variantAxes: List<VariantAxis> = emptyList(),
    val minimumQuantity: Int = 1,
    val maximumQuantity: Int? = null,
    val expiresAt: Instant? = null,
) {
    /**
     * One selectable product or variant in the offer.
     *
     * @property id Product identifier submitted when preparing the Order.
     * @property name Display name of the product.
     * @property about Optional product description.
     * @property variantValues Selected values keyed by [VariantAxis.key].
     * @property fixedAmount Fixed price when the payer cannot choose an amount.
     * @property amountSelection Currency, limits and suggestions for a payer-selected amount.
     */
    data class Product(
        val id: String,
        val name: String,
        val about: String? = null,
        val variantValues: Map<String, String> = emptyMap(),
        val fixedAmount: PaymentSheetSession.Money? = null,
        val amountSelection: PaymentSheetAmountSelection? = null,
    )

    /**
     * A merchant-defined product attribute, such as color or size.
     *
     * @property key Stable identifier in [Product.variantValues].
     * @property label Attribute name shown to the payer.
     */
    data class VariantAxis(val key: String, val label: String)
}

/**
 * Payer choices submitted on Continue to prepare the finalized Order.
 *
 * @property productId Identifier of the selected product or variant.
 * @property quantity Number of units requested.
 * @property selectedAmount Amount the payer chose for a variable price. Omit for a fixed price.
 * @property customer Contact details for the Order.
 */
data class PaymentSheetPurchaseSelection(
    val productId: String,
    val quantity: Int,
    val selectedAmount: PaymentSheetSession.Money? = null,
    val customer: Customer,
) {
    /**
     * Customer details collected for the Buy link Order.
     *
     * @property name Customer name supplied during checkout.
     * @property emailAddress Email address when supplied.
     * @property phoneNumber Phone number when supplied.
     */
    data class Customer(
        val name: String,
        val emailAddress: String? = null,
        val phoneNumber: String? = null,
    )
}

/**
 * Client-safe Checkout data used during one payment-sheet presentation.
 *
 * The default adapter constructs this from Inttegro's public projection.
 * Applications normally use it only when implementing [PaymentSheetAdapter];
 * it is display and collection state, not an editable Order.
 *
 * @property id Public Order identifier backing Checkout.
 * @property merchant Merchant identity displayed to the payer.
 * @property amount Checkout-calculated amount being authorized.
 * @property paymentMethods Saved and collectable method choices.
 * @property expiresAt Time after which this projection must not be used.
 * @property lineItems Optional Checkout-provided Order lines.
 * @property documents Secure document links available after completion.
 */
data class PaymentSheetSession(
    val id: String,
    val merchant: Merchant,
    val amount: Money,
    val paymentMethods: List<PaymentMethod>,
    val expiresAt: Instant,
    val lineItems: List<LineItem> = emptyList(),
    val documents: Documents = Documents(),
    /** The conversion offered for Mobile Money only. */
    val mobileMoneyQuote: MobileMoneyQuote? = null,
) {
    internal fun pickerMethods(allowChange: Boolean): List<PaymentMethod> {
        val saved = paymentMethods.firstOrNull { it.source == PaymentMethod.Source.SAVED }
        return if (!allowChange && saved != null) listOf(saved.copy(isAdditional = false)) else paymentMethods
    }
    internal val needsPicker get() = paymentMethods.any { it.kind == PaymentMethod.Kind.STRIPE }
    internal val defaultMethodId get() = if (needsPicker) null else paymentMethods.firstOrNull()?.id

    /** A server-issued quote for this order, in minor units. */
    data class MobileMoneyQuote(
        /** Identifier submitted only after review. */
        val id: String,
        /** Unchanged invoice total. */
        val original: Money,
        /** Amount to collect in GHS. */
        val converted: Money,
        /** GHS per invoice currency unit. */
        val rate: String,
        /** Review a new rate after this time. */
        val expiresAt: Instant,
    )
    /**
     * Merchant identity displayed to the payer.
     *
     * @property displayName Merchant-controlled display name from Checkout.
     * @property supportText Optional short support or trust message.
     */
    data class Merchant(val displayName: String, val supportText: String? = null)

    /**
     * Monetary amount represented in the currency's minor unit.
     *
     * @property value Amount in the minor unit, such as pesewas for GHS.
     * @property currency ISO 4217 currency code.
     */
    data class Money(val value: Long, val currency: String) {
        /** Returns locale-aware text for display in the native payment sheet. */
        fun formatted(): String {
            val currencyCode = currency.uppercase()
            return runCatching {
                val fractionDigits = Currency.getInstance(currencyCode)
                    .defaultFractionDigits.coerceAtLeast(0)
                val amount = NumberFormat.getNumberInstance().apply {
                    minimumFractionDigits = fractionDigits
                    maximumFractionDigits = fractionDigits
                }.format(BigDecimal.valueOf(value).movePointLeft(fractionDigits))
                "$currencyCode $amount"
            }.getOrElse { "$currencyCode $value" }
        }
    }

    /**
     * Saved or newly collectable method shown to the payer.
     *
     * @property id Stable Checkout identifier.
     * @property kind Family used to choose native collection UI.
     * @property source Whether the method is saved or needs collection.
     * @property label Primary payer-facing label.
     * @property detail Optional secondary description.
     */
    data class PaymentMethod(
        val id: String,
        val kind: Kind,
        val source: Source = Source.SAVED,
        val label: String,
        val detail: String? = null,
        /** Identifier for the native payment form, if applicable. */
        val stripeType: String? = null,
        /** Whether the choice belongs under More payment methods. */
        val isAdditional: Boolean = false,
        /** Processor configuration supplied by Checkout. */
        internal val stripe: NativeStripeAccount? = null,
    ) {
        /** Payment-method families supported by this SDK version. */
        enum class Kind {
            /** A method backed by a Zebo Wallet. */
            ZEBO_WALLET,

            /** A Ghanaian Mobile Money account. */
            MOBILE_MONEY,

            /** Cards, device wallets and other methods collected through native payment forms. */
            STRIPE,
        }

        /** Origin of a method within this presentation. */
        enum class Source {
            /** Existing method attached to the Order's customer. */
            SAVED,

            /** New method whose details the payer must provide. */
            NEW,
        }
    }

    /**
     * Purchasable item displayed in the optional Order summary.
     *
     * @property id Stable Checkout identifier.
     * @property name Payer-facing product or service name.
     * @property quantity Optional quantity supplied by Checkout.
     * @property total Checkout-calculated line total.
     * @property amountSelection Customer-selected policy when this exact line
     * may still be repriced before payment starts.
     */
    data class LineItem(
        val id: String,
        val name: String,
        val quantity: Int? = null,
        val total: Money,
        val amountSelection: PaymentSheetAmountSelection? = null,
    )

    /**
     * Documents that Checkout made available after payment completed.
     *
     * @property invoiceUrl HTTPS invoice location, when available.
     * @property receiptUrl HTTPS receipt location, when available.
     */
    data class Documents(
        val invoiceUrl: String? = null,
        val receiptUrl: String? = null,
    ) {
        /** Returns a copy updated with any non-null links in [newer]. */
        fun merging(newer: Documents) = Documents(
            invoiceUrl = newer.invoiceUrl ?: invoiceUrl,
            receiptUrl = newer.receiptUrl ?: receiptUrl,
        )
    }
}

/**
 * Client-safe Order snapshot carried by Checkout lifecycle events.
 *
 * @property id Stable Order identifier.
 * @property status Current payment state observed by Checkout.
 * @property merchant Merchant presentation details.
 * @property amount Order total in minor currency units.
 * @property expiresAt Time after which the Order can no longer be paid.
 * @property lineItems Items included in the Order summary.
 * @property documents Customer documents available for the Order.
 */
data class CheckoutOrder(
    val id: String,
    val status: Status,
    val merchant: Merchant,
    val amount: Money,
    val expiresAt: Instant? = null,
    val lineItems: List<LineItem> = emptyList(),
    val documents: Documents = Documents(),
) {
    /**
     * Payment state represented by the snapshot.
     *
     * @property wireValue Canonical value used by Checkout.
     */
    enum class Status(val wireValue: String) {
        /** The Order can accept a payment attempt. */
        REQUIRES_PAYMENT("requires_payment"),

        /** The payer must complete a confirmation or authorization step. */
        REQUIRES_ACTION("requires_action"),

        /** A submitted payment is awaiting its final outcome. */
        PROCESSING("processing"),

        /** Payment completed successfully. */
        PAID("paid"),

        /** Payment reached a terminal failure. */
        FAILED("failed"),

        /** The payment window expired. */
        EXPIRED("expired"),

        /** The Order was canceled. */
        CANCELED("canceled"),
    }

    /**
     * Merchant details safe to show to the payer.
     *
     * @property displayName Merchant name displayed by Checkout.
     */
    data class Merchant(val displayName: String)

    /**
     * Monetary amount in minor currency units.
     *
     * @property value Amount in the currency's minor unit.
     * @property currency Lowercase ISO 4217 currency code.
     */
    data class Money(val value: Long, val currency: String)

    /**
     * Item included in the client-safe Order summary.
     *
     * @property id Stable line-item identifier.
     * @property name Payer-facing product or service name.
     * @property quantity Quantity supplied by Checkout, when available.
     * @property total Checkout-calculated line total.
     */
    data class LineItem(
        val id: String,
        val name: String,
        val quantity: Int? = null,
        val total: Money,
    )

    /**
     * Customer documents available after payment.
     *
     * @property invoiceUrl HTTPS invoice location, when available.
     * @property receiptUrl HTTPS receipt location, when available.
     */
    data class Documents(
        val invoiceUrl: String? = null,
        val receiptUrl: String? = null,
    )

    internal companion object {
        fun from(
            session: PaymentSheetSession,
            status: Status,
            documents: PaymentSheetSession.Documents = session.documents,
        ) = CheckoutOrder(
            id = session.id,
            status = status,
            merchant = Merchant(session.merchant.displayName),
            amount = Money(session.amount.value, session.amount.currency),
            expiresAt = session.expiresAt,
            lineItems = session.lineItems.map {
                LineItem(
                    id = it.id,
                    name = it.name,
                    quantity = it.quantity,
                    total = Money(it.total.value, it.total.currency),
                )
            },
            documents = Documents(documents.invoiceUrl, documents.receiptUrl),
        )
    }
}

/**
 * Sanitized payer action carried by [CheckoutEvent.Type.PAYMENT_ACTION_REQUIRED].
 *
 * @property type Action the payer must complete.
 * @property expiresAt Time after which Checkout must obtain a fresh action.
 */
data class CheckoutAction(
    val type: Kind,
    val expiresAt: Instant? = null,
) {
    /**
     * Payer action requested by Checkout.
     *
     * @property wireValue Canonical value used by Checkout.
     */
    enum class Kind(val wireValue: String) {
        /** Enter a confirmation value in the payment sheet. */
        CONFIRMATION("confirmation"),

        /** Approve the payment through the provider or device. */
        AUTHORIZATION("authorization"),

        /** Continue through a secure provider-owned redirect. */
        REDIRECT("redirect"),
    }
}

/**
 * Sanitized failure carried by public Checkout lifecycle events.
 *
 * @property code Machine-readable failure category.
 * @property message Safe message suitable for application UI.
 * @property recoverable Whether the current presentation can accept another attempt.
 */
data class CheckoutFailure(
    val code: String,
    val message: String,
    val recoverable: Boolean,
)

/**
 * One ordered, application-facing event from a Checkout presentation.
 *
 * @property type Lifecycle transition represented by this event.
 * @property occurredAt Time the SDK observed the transition.
 * @property flowId Identifier shared by events from one presentation.
 * @property sequence Monotonic position within the presentation.
 * @property order Client-safe Order snapshot when the event concerns an Order.
 * @property action Sanitized payer action when further interaction is required.
 * @property failure Sanitized failure details for attempt or terminal failures.
 * @property complete Whether the currently entered payment details are complete.
 * @property paymentMethod Selected payment-method family for change events.
 */
data class CheckoutEvent(
    val type: Type,
    val occurredAt: Instant,
    val flowId: String,
    val sequence: Int,
    val order: CheckoutOrder? = null,
    val action: CheckoutAction? = null,
    val failure: CheckoutFailure? = null,
    val complete: Boolean? = null,
    val paymentMethod: String? = null,
) {
    /**
     * Canonical Checkout lifecycle transition.
     *
     * @property wireValue Value shared with Inttegro's web and mobile SDKs.
     */
    enum class Type(val wireValue: String) {
        /** A new Checkout presentation began. */
        PRESENTED("presented"),

        /** Checkout is ready for payer interaction. */
        READY("ready"),

        /** Payer input changed the form state. */
        CHANGE("change"),

        /** A Purchase Intent produced the Order Checkout will pay. */
        ORDER_PREPARED("orderPrepared"),

        /** Checkout started a payment attempt. */
        PAYMENT_ATTEMPT_STARTED("paymentAttemptStarted"),

        /** The payer must complete a confirmation or authorization action. */
        PAYMENT_ACTION_REQUIRED("paymentActionRequired"),

        /** A submitted payment is still pending. */
        PAYMENT_PROCESSING("paymentProcessing"),

        /** One attempt failed while Checkout remains available for retry. */
        PAYMENT_ATTEMPT_FAILED("paymentAttemptFailed"),

        /** Checkout reached its successful terminal experience. */
        COMPLETED("completed"),

        /** The payer deliberately left the presentation. */
        CANCELED("canceled"),

        /** Checkout cannot continue this presentation. */
        FAILED("failed"),
    }
}

/** Receives lifecycle events independently of diagnostic telemetry. */
fun interface CheckoutEventListener {
    /** Handles one canonical Checkout lifecycle [event]. */
    fun onEvent(event: CheckoutEvent)
}

/**
 * Payer-supplied Mobile Money details for a new payment method.
 *
 * Account numbers are sent only to Checkout. Billing details are collected
 * only when the payer explicitly saves the method. The native sheet requires
 * a complete billing address and never passes shipping details through this
 * value.
 *
 * @property network Current network selected or confirmed by the payer.
 * @property accountNumber Mobile Money number entered by the payer.
 * @property billingDetails Personal and billing details used when saving.
 * @property savePaymentMethod Whether Checkout should attach the new method to
 * the immutable Order customer.
 */
data class PaymentSheetMobileMoneyInput(
    val network: Network,
    val accountNumber: String,
    val billingDetails: BillingDetails? = null,
    val savePaymentMethod: Boolean = false,
) {
    /**
     * Ghanaian Mobile Money networks recognized by Checkout.
     *
     * @property wireValue Stable value sent to Checkout.
     * @property displayName Current network name shown to the payer.
     */
    enum class Network(
        val wireValue: String,
        val displayName: String,
        internal val productName: String,
    ) {
        /** MTN Mobile Money. */
        MTN("mtn", "MTN", "MoMo"),

        /** Legacy Vodafone Cash value retained for existing integrations. */
        VODAFONE("vodafone", "Vodafone", "Cash"),

        /** AirtelTigo Money. */
        AIRTEL("airtel", "AirtelTigo", "Money"),

        /** Telecel Cash. */
        TELECEL("telecel", "Telecel", "Cash"),
        ;

        /** Networks shown by the current native payment collection UI. */
        companion object {
            internal val paymentSheetOptions = listOf(MTN, TELECEL, AIRTEL)
        }
    }

    /**
     * Personal and billing information supplied when saving a method.
     *
     * @property name Name of the person who owns the payment method.
     * @property phoneNumber Optional contact number for that person.
     * @property address Billing address associated with the saved method.
     */
    data class BillingDetails(
        val name: String,
        val phoneNumber: String? = null,
        val address: Address,
    ) {
        /**
         * Billing address for the person saving the payment method.
         *
         * @property line1 First street-address line.
         * @property line2 Optional second street-address line.
         * @property city City or locality.
         * @property region Region, state, or province.
         * @property postCode Postal code, when used by the country.
         * @property country Two-letter ISO 3166-1 country code.
         */
        data class Address(
            val line1: String? = null,
            val line2: String? = null,
            val city: String? = null,
            val region: String? = null,
            val postCode: String? = null,
            val country: String,
        )
    }
}

/** Payer selection consumed by the next payment attempt. */
sealed interface PaymentSheetPaymentSelection {
    /**
     * Continue with a method attached to the immutable customer.
     *
     * @property paymentMethod Saved method selected by the payer.
     */
    data class Saved(val paymentMethod: PaymentSheetSession.PaymentMethod) :
        PaymentSheetPaymentSelection

    /**
     * Pay with newly entered Mobile Money details.
     *
     * @property input New method details collected by the native sheet.
     */
    data class MobileMoney(val input: PaymentSheetMobileMoneyInput) :
        PaymentSheetPaymentSelection
}

/**
 * Recoverable confirmation-code challenge returned by Checkout.
 *
 * @property paymentId Payment being confirmed, when exposed by Checkout.
 * @property confirmationId Server-issued challenge identifier.
 * @property recipient Masked destination to which the code was sent.
 * @property sentVia Delivery channel, such as `sms`, when available.
 * @property tokenSize Exact number of numeric digits required.
 * @property expiresAt Time after which the current code is invalid.
 * @property requestAfter Earliest time another code may be requested.
 * @property requiresNewCode Whether a replacement code is required first.
 */
data class PaymentSheetConfirmationChallenge(
    val paymentId: String? = null,
    val confirmationId: String? = null,
    val recipient: String? = null,
    val sentVia: String? = null,
    val tokenSize: Int = 6,
    val expiresAt: Instant? = null,
    val requestAfter: Instant? = null,
    val requiresNewCode: Boolean = false,
)

/** Provider-owned work that must finish outside the payment sheet. */
sealed interface PaymentSheetExternalAction {
    /**
     * Open a secure web redirect and return through the configured URL.
     *
     * @property url HTTPS provider destination.
     * @property expiresAt Time after which the redirect must not be used.
     */
    data class Redirect(
        val url: String,
        val expiresAt: Instant? = null,
    ) : PaymentSheetExternalAction

    /**
     * Ask the payer to approve in a provider or device experience.
     *
     * @property scheme Optional provider scheme supplied by Checkout.
     * @property expiresAt Time after which authorization must be refreshed.
     */
    data class Authorize(
        val scheme: String? = null,
        val expiresAt: Instant? = null,
    ) : PaymentSheetExternalAction
}

/**
 * Intermediate outcome returned by a [PaymentSheetAdapter] operation.
 *
 * The native state machine consumes these values. Applications should use
 * [PaymentSheetResult] for terminal presentation behavior.
 */
sealed interface PaymentSheetPaymentOutcome {
    /**
     * Checkout reports completion and may include document actions.
     *
     * @property documents Invoice and receipt links currently available.
     */
    data class Completed(
        val documents: PaymentSheetSession.Documents = PaymentSheetSession.Documents(),
    ) : PaymentSheetPaymentOutcome

    /**
     * The payer must enter a confirmation code inside the sheet.
     *
     * @property challenge Server-issued confirmation challenge.
     */
    data class RequiresConfirmation(val challenge: PaymentSheetConfirmationChallenge) :
        PaymentSheetPaymentOutcome

    /**
     * Provider authorization or asynchronous processing remains outstanding.
     *
     * @property action Optional provider-owned action to present.
     */
    data class Pending(val action: PaymentSheetExternalAction? = null) : PaymentSheetPaymentOutcome
}

/**
 * Result of an adapter creating and paying an Order in one request.
 *
 * @property session Checkout state of the resulting Order.
 * @property outcome Payment result when the attempt has no failure.
 * @property failure Payment failure when there is no outcome.
 */
data class PaymentSheetPurchasePaymentResult(
    val session: PaymentSheetSession,
    val outcome: PaymentSheetPaymentOutcome? = null,
    val failure: PaymentSheetFailure? = null,
) {
    init {
        require((outcome == null) != (failure == null)) {
            "Provide exactly one of outcome or failure"
        }
    }
}

/**
 * Terminal result of one native payment-sheet presentation.
 *
 * Client completion is not permission to fulfill an Order. The merchant backend
 * must retrieve the owner-scoped Order and verify authoritative payment state.
 */
sealed interface PaymentSheetResult {
    /**
     * The native flow reached its Checkout-confirmed success state.
     *
     * @property event Canonical completion event containing the client-safe Order.
     */
    data class Completed(val event: CheckoutEvent) : PaymentSheetResult

    /**
     * The payer dismissed the sheet before completion.
     *
     * @property event Canonical cancellation event for the presentation.
     */
    data class Canceled(val event: CheckoutEvent) : PaymentSheetResult

    /**
     * A terminal SDK or Checkout failure prevented continuation.
     *
     * @property event Canonical failure event containing safe failure details.
     */
    data class Failed(val event: CheckoutEvent) : PaymentSheetResult
}

/**
 * Stable application-facing details for a terminal sheet failure.
 *
 * @property code Machine-readable failure category suitable for branching.
 * @property message Payer-safe or developer-facing description.
 * @property declineCode Optional processor decline classification.
 * @property requestId Inttegro request identifier for support correlation.
 * @property retryAfterSeconds Server-directed delay before retrying the operation.
 */
data class PaymentSheetFailure(
    val code: String,
    val message: String,
    val declineCode: String? = null,
    val requestId: String? = null,
    val retryAfterSeconds: Int? = null,
)
