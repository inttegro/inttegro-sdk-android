package com.inttegro.payments

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant

internal class PaymentSheetController(
    private val configuration: PaymentSheetConfiguration,
    private val adapter: PaymentSheetAdapter,
    private val telemetry: PaymentSheetTelemetry = PaymentSheetTelemetry(configuration.telemetry),
    private val lifecycle: CheckoutLifecycle = CheckoutLifecycle(flowId = telemetry.flowId),
) {
    sealed interface State {
        data object Loading : State
        data class AmountSelection(
            val selection: PaymentSheetAmountSelection,
            val isProcessing: Boolean = false,
            val failure: PaymentSheetFailure? = null,
        ) : State
        data class PurchaseIntent(
            val intent: PaymentSheetPurchaseIntent,
            val isProcessing: Boolean = false,
            val failure: PaymentSheetFailure? = null,
        ) : State
        data class PurchasePayment(
            val intent: PaymentSheetPurchaseIntent,
            val selection: PaymentSheetPurchaseSelection,
            val isProcessing: Boolean = false,
            val failure: PaymentSheetFailure? = null,
        ) : State
        data class Ready(val session: PaymentSheetSession) : State
        data class Processing(val session: PaymentSheetSession) : State
        data class Confirmation(
            val session: PaymentSheetSession,
            val challenge: PaymentSheetConfirmationChallenge,
            val isProcessing: Boolean = false,
            val failure: PaymentSheetFailure? = null,
        ) : State
        data class AwaitingResult(
            val session: PaymentSheetSession,
            val action: PaymentSheetExternalAction? = null,
            val isRefreshing: Boolean = false,
            val failure: PaymentSheetFailure? = null,
        ) : State
        data class Completed(
            val session: PaymentSheetSession,
            val documents: PaymentSheetSession.Documents = session.documents,
        ) : State
        data class Failed(val failure: PaymentSheetFailure) : State
    }

    enum class Field {
        ACCOUNT_NUMBER,
        NETWORK,
        BILLING_NAME,
        BILLING_LINE_1,
        BILLING_CITY,
        BILLING_REGION,
        BILLING_POST_CODE,
        BILLING_COUNTRY,
        CONFIRMATION_TOKEN,
    }

    private enum class NetworkSelectionSource {
        MANUAL,
        SUGGESTED,
    }

    var state: State by mutableStateOf(State.Loading)
        private set
    var inlineFailure: PaymentSheetFailure? by mutableStateOf(null)
        private set
    var validationMessages: Map<Field, String> by mutableStateOf(emptyMap())
        private set
    var selectedPaymentMethodId: String? by mutableStateOf(null)
        private set
    var mobileMoneyNetwork: PaymentSheetMobileMoneyInput.Network? by mutableStateOf(null)
        private set
    var networkSelectorRevealed: Boolean by mutableStateOf(false)
        private set
    private var mobileMoneyAccountNumberState by mutableStateOf("")
    var mobileMoneyAccountNumber: String
        get() = mobileMoneyAccountNumberState
        set(value) {
            mobileMoneyAccountNumberState = value
            updateNetworkSuggestion()
            emitChangeIfNeeded()
        }
    private var savePaymentMethodState by mutableStateOf(false)
    var savePaymentMethod: Boolean
        get() = savePaymentMethodState
        set(value) {
            savePaymentMethodState = value
            emitChangeIfNeeded()
        }
    private var billingNameState by mutableStateOf("")
    var billingName: String
        get() = billingNameState
        set(value) {
            billingNameState = value
            emitChangeIfNeeded()
        }
    private var billingPhoneNumberState by mutableStateOf("")
    var billingPhoneNumber: String
        get() = billingPhoneNumberState
        set(value) {
            billingPhoneNumberState = value
            emitChangeIfNeeded()
        }
    private var billingLine1State by mutableStateOf("")
    var billingLine1: String
        get() = billingLine1State
        set(value) {
            billingLine1State = value
            emitChangeIfNeeded()
        }
    private var billingLine2State by mutableStateOf("")
    var billingLine2: String
        get() = billingLine2State
        set(value) {
            billingLine2State = value
            emitChangeIfNeeded()
        }
    private var billingCityState by mutableStateOf("")
    var billingCity: String
        get() = billingCityState
        set(value) {
            billingCityState = value
            emitChangeIfNeeded()
        }
    private var billingRegionState by mutableStateOf("")
    var billingRegion: String
        get() = billingRegionState
        set(value) {
            billingRegionState = value
            emitChangeIfNeeded()
        }
    private var billingPostCodeState by mutableStateOf("")
    var billingPostCode: String
        get() = billingPostCodeState
        set(value) {
            billingPostCodeState = value
            emitChangeIfNeeded()
        }
    private var billingCountryState by mutableStateOf("GH")
    var billingCountry: String
        get() = billingCountryState
        set(value) {
            billingCountryState = value
            emitChangeIfNeeded()
        }
    var confirmationToken by mutableStateOf("")
    var selectedAmountValue by mutableStateOf(0L)
        private set
    var selectedPurchaseProductId: String? by mutableStateOf(null)
        private set
    var selectedPurchaseQuantity: Int by mutableStateOf(1)
        private set
    private var purchaseCustomerNameState by mutableStateOf("")
    var purchaseCustomerName: String
        get() = purchaseCustomerNameState
        set(value) {
            purchaseCustomerNameState = value
            emitChangeIfNeeded()
        }
    private var purchaseCustomerEmailState by mutableStateOf("")
    var purchaseCustomerEmail: String
        get() = purchaseCustomerEmailState
        set(value) {
            purchaseCustomerEmailState = value
            emitChangeIfNeeded()
        }
    private var purchaseCustomerPhoneState by mutableStateOf("")
    var purchaseCustomerPhone: String
        get() = purchaseCustomerPhoneState
        set(value) {
            purchaseCustomerPhoneState = value
            emitChangeIfNeeded()
        }
    private var amountOrderId: String? = null
    private var networkSelectionSource: NetworkSelectionSource? = null
    private var terminalResult: PaymentSheetResult? = null
    private var lastChangeComplete: Boolean? = null
    private var lastChangePaymentMethod: String? = null

    val isProcessing: Boolean
        get() = state is State.Processing ||
            (state as? State.AmountSelection)?.isProcessing == true ||
            (state as? State.PurchaseIntent)?.isProcessing == true ||
            (state as? State.PurchasePayment)?.isProcessing == true ||
            (state as? State.Confirmation)?.isProcessing == true

    val selectedMethod: PaymentSheetSession.PaymentMethod?
        get() {
            val session = when (val current = state) {
                is State.Ready -> current.session
                is State.Processing -> current.session
                is State.Confirmation -> current.session
                is State.AwaitingResult -> current.session
                is State.Completed -> current.session
                State.Loading, is State.AmountSelection, is State.PurchaseIntent,
                is State.PurchasePayment,
                is State.Failed -> null
            }
            return session?.paymentMethods?.firstOrNull { it.id == selectedPaymentMethodId }
        }

    val completedResult: PaymentSheetResult.Completed?
        get() = terminalResult as? PaymentSheetResult.Completed

    fun dismissalResult(): PaymentSheetResult {
        terminalResult?.let { return it }
        val event = lifecycle.emit(
            type = CheckoutEvent.Type.CANCELED,
            order = currentCheckoutOrder(),
        )
        return PaymentSheetResult.Canceled(event).also { terminalResult = it }
    }

    val canSelectAmount: Boolean
        get() {
            val selection = (state as? State.AmountSelection)?.selection ?: return false
            return selectedAmountValue >= selection.minimum &&
                (selection.maximum == null || selectedAmountValue <= selection.maximum)
        }

    val canChangeAmount: Boolean
        get() = (state as? State.Ready)?.session?.lineItems
            ?.any { it.amountSelection != null } == true

    val selectedPurchaseProduct: PaymentSheetPurchaseIntent.Product?
        get() {
            val intent = when (val current = state) {
                is State.PurchaseIntent -> current.intent
                is State.PurchasePayment -> current.intent
                else -> return null
            }
            return intent.products.firstOrNull { it.id == selectedPurchaseProductId }
        }

    val canContinuePurchaseIntent: Boolean
        get() {
            val current = state as? State.PurchaseIntent ?: return false
            if (current.isProcessing) return false
            val product = selectedPurchaseProduct ?: return false
            if (selectedPurchaseQuantity < current.intent.minimumQuantity) return false
            if (
                current.intent.maximumQuantity?.let { selectedPurchaseQuantity > it } == true
            ) return false
            if (purchaseCustomerName.isBlank()) return false
            if (purchaseCustomerEmail.isBlank() && purchaseCustomerPhone.isBlank()) return false
            val selection = product.amountSelection ?: return true
            return selectedAmountValue >= selection.minimum &&
                (selection.maximum == null || selectedAmountValue <= selection.maximum)
        }

    val purchasePaymentAmount: PaymentSheetSession.Money?
        get() {
            val current = state as? State.PurchasePayment ?: return null
            current.selection.selectedAmount?.let { return it }
            val fixed = current.intent.products.firstOrNull {
                it.id == current.selection.productId
            }?.fixedAmount ?: return null
            return fixed.copy(value = fixed.value * current.selection.quantity)
        }

    private var stripeCardComplete = false

    fun cardValidityChanged(complete: Boolean) {
        if (selectedMethod?.stripeType != "card" || selectedMethod?.source != PaymentSheetSession.PaymentMethod.Source.NEW) return
        stripeCardComplete = complete
        emitChangeIfNeeded()
    }

    val canPay: Boolean
        get() {
            if (state is State.PurchasePayment) {
                return mobileMoneyPaymentReady
            }
            val method = selectedMethod ?: return false
            if (method.source == PaymentSheetSession.PaymentMethod.Source.SAVED) return true
            if (method.kind == PaymentSheetSession.PaymentMethod.Kind.STRIPE) return stripeCardComplete
            return mobileMoneyPaymentReady
        }

    private val mobileMoneyPaymentReady: Boolean
        get() = mobileMoneyAccountNumber.count(Char::isDigit) == 10 &&
            mobileMoneyNetwork != null &&
            (!savePaymentMethod || paymentMethodOwnerReady)

    val networkSuggestionHint: String?
        get() {
            val digits = mobileMoneyAccountNumber.filter(Char::isDigit)
            if (digits.length < 3) return null
            val prefix = digits.take(3)
            val inferredNetwork = inferMobileMoneyNetwork(digits)
                ?: return "We could not match that prefix. " +
                    "Choose the current network for this account."
            val selectedNetwork = mobileMoneyNetwork
            if (selectedNetwork != null && selectedNetwork != inferredNetwork) {
                return "This number is usually associated with ${inferredNetwork.displayName}, " +
                    "but you can continue with ${selectedNetwork.displayName} " +
                    "if this number was moved."
            }
            if (networkSelectionSource == NetworkSelectionSource.SUGGESTED) {
                return "Suggested ${inferredNetwork.displayName} from prefix $prefix. " +
                    "Change it if this number has been ported."
            }
            return null
        }

    val paymentMethodOwnerReady: Boolean
        get() = billingName.isNotBlank() &&
            billingLine1.isNotBlank() &&
            billingCity.isNotBlank() &&
            billingRegion.isNotBlank() &&
            billingPostCode.isNotBlank() &&
            billingCountry.trim().matches(Regex("^[A-Za-z]{2}$"))

    fun chooseMethod() {
        if (state !is State.Ready) return
        selectedPaymentMethodId = null
        inlineFailure = null
        validationMessages = emptyMap()
        emitChangeIfNeeded()
    }

    fun selectPaymentMethod(id: String) {
        stripeCardComplete = false
        selectedPaymentMethodId = id
        inlineFailure = null
        validationMessages = emptyMap()
        emitChangeIfNeeded()
    }

    fun selectMobileMoneyNetwork(network: PaymentSheetMobileMoneyInput.Network) {
        mobileMoneyNetwork = network
        networkSelectionSource = NetworkSelectionSource.MANUAL
        validationMessages = validationMessages - Field.NETWORK
        emitChangeIfNeeded()
    }

    fun validationMessage(field: Field): String? = validationMessages[field]

    suspend fun load() {
        telemetry.emit(PaymentSheetTelemetryEvent.Name.CHECKOUT_LOAD_STARTED)
        state = State.Loading
        inlineFailure = null
        validationMessages = emptyMap()
        amountOrderId = null
        lastChangeComplete = null
        lastChangePaymentMethod = null
        selectedPurchaseProductId = null
        selectedPurchaseQuantity = 1
        state = try {
            val purchaseIntentId = configuration.purchaseIntentId
            if (purchaseIntentId != null) {
                val intent = adapter.retrievePurchaseIntent(configuration)
                if (intent.expiresAt?.isAfter(Instant.now()) == false) {
                    throw PaymentSheetException(
                        code = "checkout_expired",
                        message = "This checkout has expired.",
                    )
                }
                if (intent.products.isEmpty()) throw PaymentSheetException(
                    code = "invalid_checkout_response",
                    message = "This checkout does not include a purchasable product.",
                )
                selectedPurchaseProductId = intent.defaultProductId.takeIf { id ->
                    intent.products.any { it.id == id }
                } ?: intent.products.first().id
                selectedPurchaseQuantity = intent.minimumQuantity
                initializeSelectedAmount(
                    intent.products.first { it.id == selectedPurchaseProductId },
                )
                State.PurchaseIntent(intent)
            } else {
                val session = adapter.retrieve(configuration)
                if (!session.expiresAt.isAfter(Instant.now())) {
                    State.Failed(
                        PaymentSheetFailure(
                            code = "checkout_expired",
                            message = "This checkout has expired.",
                        ),
                    )
                } else {
                    selectedPaymentMethodId = session.defaultMethodId
                    State.Ready(session)
                }
            }
        } catch (error: PaymentSheetException) {
            State.Failed(error.toPaymentSheetFailure())
        } catch (_: Throwable) {
            State.Failed(
                PaymentSheetFailure(
                    code = "checkout_unavailable",
                    message = "The checkout could not be loaded.",
                ),
            )
        }
        when (val current = state) {
            is State.Ready, is State.AmountSelection, is State.PurchaseIntent -> {
                telemetry.emit(PaymentSheetTelemetryEvent.Name.CHECKOUT_LOAD_SUCCEEDED)
                lifecycle.emit(CheckoutEvent.Type.READY)
                emitChangeIfNeeded()
            }
            is State.Failed -> {
                telemetry.emit(
                    name = PaymentSheetTelemetryEvent.Name.CHECKOUT_LOAD_FAILED,
                    errorType = PaymentSheetTelemetry.safeErrorType(current.failure.code),
                )
                val event = lifecycle.emit(
                    type = CheckoutEvent.Type.FAILED,
                    failure = current.failure.toCheckoutFailure(recoverable = false),
                )
                terminalResult = PaymentSheetResult.Failed(event)
            }
            else -> Unit
        }
    }

    fun chooseAmount(value: Long) {
        selectedAmountValue = value
        state = when (val current = state) {
            is State.AmountSelection -> current.copy(isProcessing = false, failure = null)
            is State.PurchaseIntent -> current.copy(isProcessing = false, failure = null)
            else -> return
        }
        emitChangeIfNeeded()
    }

    fun selectPurchaseProduct(productId: String) {
        val current = state as? State.PurchaseIntent ?: return
        if (current.isProcessing || current.intent.products.none { it.id == productId }) return
        selectedPurchaseProductId = productId
        initializeSelectedAmount(selectedPurchaseProduct)
        state = current.copy(failure = null)
        emitChangeIfNeeded()
    }

    fun selectPurchaseVariantValue(axisKey: String, value: String) {
        val current = state as? State.PurchaseIntent ?: return
        val selected = selectedPurchaseProduct ?: return
        val desired = selected.variantValues + (axisKey to value)
        val candidate = current.intent.products.firstOrNull { product ->
            desired.all { (key, selectedValue) -> product.variantValues[key] == selectedValue }
        } ?: current.intent.products.firstOrNull { it.variantValues[axisKey] == value }
        candidate?.let { selectPurchaseProduct(it.id) }
    }

    fun changePurchaseQuantity(delta: Int) {
        val current = state as? State.PurchaseIntent ?: return
        if (current.isProcessing) return
        selectedPurchaseQuantity = (selectedPurchaseQuantity + delta).coerceIn(
            current.intent.minimumQuantity,
            current.intent.maximumQuantity ?: Int.MAX_VALUE,
        )
        emitChangeIfNeeded()
    }

    suspend fun continueWithPurchaseIntent() {
        val current = state as? State.PurchaseIntent ?: return
        val product = selectedPurchaseProduct ?: return
        if (current.isProcessing || !canContinuePurchaseIntent) return
        val selection = PaymentSheetPurchaseSelection(
            productId = product.id,
            quantity = if (product.amountSelection == null) {
                selectedPurchaseQuantity
            } else {
                1
            },
            selectedAmount = product.amountSelection?.let {
                PaymentSheetSession.Money(selectedAmountValue, it.currency)
            },
            customer = PaymentSheetPurchaseSelection.Customer(
                name = purchaseCustomerName.trim(),
                emailAddress = purchaseCustomerEmail.trimmedOrNull(),
                phoneNumber = purchaseCustomerPhone.trimmedOrNull(),
            ),
        )
        if (adapter is CheckoutPaymentSheetAdapter) {
            state = current.copy(isProcessing = true, failure = null)
            try {
                val session = adapter.preparePurchase(configuration, selection)
                if (!session.expiresAt.isAfter(Instant.now())) throw PaymentSheetException("checkout_expired", "This checkout has expired.")
                amountOrderId = session.id
                selectedPaymentMethodId = session.defaultMethodId
                state = State.Ready(session)
                lifecycle.emit(CheckoutEvent.Type.ORDER_PREPARED, order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_PAYMENT))
            } catch (error: Exception) {
                state = current.copy(failure = error.checkoutFailure())
            }
        } else {
            state = State.PurchasePayment(intent = current.intent, selection = selection)
        }
        emitChangeIfNeeded()
    }

    fun editPurchaseIntent() {
        val current = state as? State.PurchasePayment ?: return
        if (current.isProcessing) return
        state = State.PurchaseIntent(current.intent)
        inlineFailure = null
        validationMessages = emptyMap()
        emitChangeIfNeeded()
    }

    suspend fun continueWithSelectedAmount() {
        val current = state as? State.AmountSelection ?: return
        if (current.isProcessing || !canSelectAmount) return
        state = current.copy(isProcessing = true, failure = null)
        state = try {
            val amount = PaymentSheetSession.Money(
                value = selectedAmountValue,
                currency = current.selection.currency,
            )
            val orderId = amountOrderId ?: throw PaymentSheetException(
                code = "invalid_checkout_response",
                message = "The editable Order is missing.",
            )
            val lineItemId = current.selection.lineItemId ?: throw PaymentSheetException(
                code = "invalid_checkout_response",
                message = "The editable Order line item is missing.",
            )
            val session = adapter.updateAmount(
                configuration = configuration,
                orderId = orderId,
                lineItemId = lineItemId,
                amount = amount,
            )
            if (!session.expiresAt.isAfter(Instant.now())) {
                throw PaymentSheetException(
                    code = "checkout_expired",
                    message = "This checkout has expired.",
                )
            }
            amountOrderId = session.id
            selectedPaymentMethodId = session.defaultMethodId
            State.Ready(session)
        } catch (error: PaymentSheetException) {
            current.copy(isProcessing = false, failure = error.toPaymentSheetFailure())
        } catch (_: Throwable) {
            current.copy(
                isProcessing = false,
                failure = PaymentSheetFailure(
                    code = "checkout_unavailable",
                    message = "The checkout could not be prepared.",
                ),
            )
        }
        (state as? State.Ready)?.session?.let { session ->
            lifecycle.emit(
                type = CheckoutEvent.Type.ORDER_PREPARED,
                order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_PAYMENT),
            )
            emitChangeIfNeeded()
        }
    }

    fun editAmount(lineItemId: String) {
        val current = state as? State.Ready ?: return
        val lineItem = current.session.lineItems.firstOrNull { it.id == lineItemId } ?: return
        val selection = lineItem.amountSelection ?: return
        amountOrderId = current.session.id
        selectedAmountValue = lineItem.total.value
        inlineFailure = null
        validationMessages = emptyMap()
        state = State.AmountSelection(selection)
        emitChangeIfNeeded()
    }

    private fun Exception.checkoutFailure() = (this as? PaymentSheetException)?.toPaymentSheetFailure()
        ?: PaymentSheetFailure("checkout_unavailable", "Could not load checkout. Please try again.")

    suspend fun refreshQuote() {
        val current = state as? State.Ready ?: return
        state = State.Processing(current.session)
        try {
            val next = adapter.retrieve(configuration.copy(orderId = current.session.id, purchaseIntentId = null))
            selectedPaymentMethodId = next.defaultMethodId
            inlineFailure = null
            state = State.Ready(next)
            emitChangeIfNeeded()
        } catch (error: Exception) {
            inlineFailure = error.checkoutFailure()
            state = current
        }
    }

    var stripeAttempt: StripeAttempt? = null
        private set

    fun beginStripe(method: PaymentSheetSession.PaymentMethod, wallet: Boolean): StripeAttempt? {
        val session = (state as? State.Ready)?.session ?: return null
        if (adapter !is CheckoutPaymentSheetAdapter || stripeAttempt != null ||
            method.stripe == null || method.kind != PaymentSheetSession.PaymentMethod.Kind.STRIPE ||
            method !in session.pickerMethods(configuration.features.allowPaymentMethodChange) ||
            wallet && (method.source != PaymentSheetSession.PaymentMethod.Source.NEW || method.stripeType != "card")
        ) return null
        val attempt = StripeAttempt(session, method, adapter)
        stripeAttempt = attempt
        lastChangeComplete = false
        lastChangePaymentMethod = if (wallet) "google_pay" else method.stripeType
        lifecycle.emit(CheckoutEvent.Type.CHANGE, complete = false, paymentMethod = lastChangePaymentMethod)
        inlineFailure = null
        state = State.Processing(session)
        lifecycle.emit(CheckoutEvent.Type.PAYMENT_ATTEMPT_STARTED,
            order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_PAYMENT))
        telemetry.emit(PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_STARTED)
        return attempt
    }

    suspend fun finishStripe(attempt: StripeAttempt, result: StripeCollectionResult): PaymentSheetResult? {
        if (attempt !== stripeAttempt || adapter !is CheckoutPaymentSheetAdapter) return null
        stripeAttempt = null
        val session = attempt.session
        selectedPaymentMethodId = null
        try {
            if (attempt.submitted) {
                val outcome = adapter.stripeResult(session)
                if (outcome != null) return handle(outcome, session)
                // Stripe can finish before the webhook. Only Checkout can declare the order paid.
                if (result == StripeCollectionResult.COMPLETED) return handle(PaymentSheetPaymentOutcome.Pending(), session)
            }
            if (result == StripeCollectionResult.FAILED) {
                throw PaymentSheetException("stripe_collection_failed",
                    "We couldn’t complete that payment. Please try again or choose another method.")
            }
            state = State.Ready(session)
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (result == StripeCollectionResult.COMPLETED && attempt.submitted) {
                return handle(PaymentSheetPaymentOutcome.Pending(), session)
            }
            val failure = error.checkoutFailure()
            inlineFailure = failure
            state = State.Ready(session)
            lifecycle.emit(CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_PAYMENT),
                failure = failure.toCheckoutFailure(recoverable = true))
        }
        emitChangeIfNeeded()
        return null
    }

    suspend fun pay(): PaymentSheetResult? {
        val purchase = state as? State.PurchasePayment
        if (purchase != null) {
            val paymentSelection = mobileMoneySelection() ?: return null
            inlineFailure = null
            state = purchase.copy(isProcessing = true, failure = null)
            telemetry.emit(PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_STARTED)
            return try {
                val result = adapter.payPurchaseIntent(
                    configuration = configuration,
                    intent = purchase.intent,
                    purchaseSelection = purchase.selection,
                    paymentSelection = paymentSelection,
                )
                amountOrderId = result.session.id
                selectedPaymentMethodId = result.session.defaultMethodId
                val order = CheckoutOrder.from(
                    result.session,
                    CheckoutOrder.Status.REQUIRES_PAYMENT,
                )
                lifecycle.emit(CheckoutEvent.Type.ORDER_PREPARED, order = order)
                lifecycle.emit(CheckoutEvent.Type.PAYMENT_ATTEMPT_STARTED, order = order)
                val failure = result.failure
                if (failure != null) {
                    inlineFailure = failure
                    state = State.Ready(result.session)
                    telemetry.emit(
                        name = PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_FAILED,
                        errorType = PaymentSheetTelemetry.safeErrorType(failure.code),
                    )
                    lifecycle.emit(
                        type = CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                        order = order,
                        failure = failure.toCheckoutFailure(recoverable = true),
                    )
                    null
                } else {
                    handle(requireNotNull(result.outcome), result.session)
                }
            } catch (error: PaymentSheetException) {
                val failure = error.toPaymentSheetFailure()
                state = purchase.copy(isProcessing = false, failure = failure)
                telemetry.emit(
                    name = PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_FAILED,
                    errorType = PaymentSheetTelemetry.safeErrorType(error),
                )
                lifecycle.emit(
                    type = CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                    failure = failure.toCheckoutFailure(recoverable = true),
                )
                null
            } catch (_: Throwable) {
                val failure = PaymentSheetFailure(
                    code = "confirmation_failed",
                    message = "The payment could not be authorized.",
                )
                state = purchase.copy(isProcessing = false, failure = failure)
                telemetry.emit(
                    name = PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_FAILED,
                    errorType = "sdk_error",
                )
                lifecycle.emit(
                    type = CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                    failure = failure.toCheckoutFailure(recoverable = true),
                )
                null
            }
        }

        val current = state as? State.Ready ?: return null
        val selection = paymentSelection(current.session) ?: return null

        inlineFailure = null
        state = State.Processing(current.session)
        telemetry.emit(PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_STARTED)
        lifecycle.emit(
            type = CheckoutEvent.Type.PAYMENT_ATTEMPT_STARTED,
            order = CheckoutOrder.from(
                current.session,
                CheckoutOrder.Status.REQUIRES_PAYMENT,
            ),
        )
        return try {
            handle(adapter.pay(configuration, current.session, selection), current.session)
        } catch (error: PaymentSheetException) {
            inlineFailure = error.toPaymentSheetFailure()
            state = State.Ready(current.session)
            telemetry.emit(
                name = PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_FAILED,
                errorType = PaymentSheetTelemetry.safeErrorType(error),
            )
            lifecycle.emit(
                type = CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                order = CheckoutOrder.from(
                    current.session,
                    CheckoutOrder.Status.REQUIRES_PAYMENT,
                ),
                failure = inlineFailure!!.toCheckoutFailure(recoverable = true),
            )
            null
        } catch (_: Throwable) {
            inlineFailure = PaymentSheetFailure(
                code = "confirmation_failed",
                message = "The payment could not be authorized.",
            )
            state = State.Ready(current.session)
            telemetry.emit(
                name = PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_FAILED,
                errorType = "sdk_error",
            )
            lifecycle.emit(
                type = CheckoutEvent.Type.PAYMENT_ATTEMPT_FAILED,
                order = CheckoutOrder.from(
                    current.session,
                    CheckoutOrder.Status.REQUIRES_PAYMENT,
                ),
                failure = inlineFailure!!.toCheckoutFailure(recoverable = true),
            )
            null
        }
    }

    suspend fun requestNewCode(): PaymentSheetResult? {
        val current = state as? State.Confirmation ?: return null
        if (current.isProcessing) return null

        confirmationToken = ""
        validationMessages = validationMessages - Field.CONFIRMATION_TOKEN
        state = current.copy(isProcessing = true, failure = null)
        return try {
            handle(
                adapter.requestConfirmation(configuration, current.session, current.challenge),
                current.session,
            )
        } catch (error: PaymentSheetException) {
            state = current.copy(
                isProcessing = false,
                failure = error.toPaymentSheetFailure(),
            )
            null
        } catch (_: Throwable) {
            state = current.copy(
                isProcessing = false,
                failure = PaymentSheetFailure(
                    code = "confirmation_request_failed",
                    message = "We couldn't send a new code. Try again.",
                ),
            )
            null
        }
    }

    suspend fun submitConfirmation(): PaymentSheetResult? {
        val current = state as? State.Confirmation ?: return null
        if (current.isProcessing) return null

        val token = confirmationToken.trim()
        if (token.length != current.challenge.tokenSize || token.any { !it.isDigit() }) {
            validationMessages = validationMessages + (
                Field.CONFIRMATION_TOKEN to
                    "Enter the ${current.challenge.tokenSize}-digit code."
                )
            return null
        }

        validationMessages = validationMessages - Field.CONFIRMATION_TOKEN
        state = current.copy(isProcessing = true, failure = null)
        return try {
            handle(
                adapter.confirmPayment(
                    configuration,
                    current.session,
                    current.challenge,
                    token,
                ),
                current.session,
            )
        } catch (error: PaymentSheetException) {
            state = current.copy(
                isProcessing = false,
                failure = error.toPaymentSheetFailure(),
            )
            null
        } catch (_: Throwable) {
            state = current.copy(
                isProcessing = false,
                failure = PaymentSheetFailure(
                    code = "confirmation_failed",
                    message = "We couldn't check that code. Try again.",
                ),
            )
            null
        }
    }

    suspend fun refreshPayment(): PaymentSheetResult? {
        val current = state as? State.AwaitingResult ?: return null
        if (current.isRefreshing) return null

        telemetry.emit(PaymentSheetTelemetryEvent.Name.STATUS_POLLING)
        state = current.copy(isRefreshing = true, failure = null)
        return try {
            handle(
                adapter.refreshPayment(configuration, current.session),
                current.session,
            )
        } catch (error: PaymentSheetException) {
            state = current.copy(
                isRefreshing = false,
                failure = error.toPaymentSheetFailure(),
            )
            null
        } catch (_: Throwable) {
            state = current.copy(
                isRefreshing = false,
                failure = PaymentSheetFailure(
                    code = "checkout_unavailable",
                    message = "The payment status could not be refreshed.",
                ),
            )
            null
        }
    }

    private fun paymentSelection(
        session: PaymentSheetSession,
    ): PaymentSheetPaymentSelection? {
        validationMessages = emptyMap()
        val method = session.paymentMethods.firstOrNull {
            it.id == selectedPaymentMethodId
        } ?: return null
        if (method.kind == PaymentSheetSession.PaymentMethod.Kind.STRIPE) return null
        if (method.source == PaymentSheetSession.PaymentMethod.Source.SAVED) {
            return PaymentSheetPaymentSelection.Saved(method)
        }

        return mobileMoneySelection()
    }

    private fun mobileMoneySelection(): PaymentSheetPaymentSelection.MobileMoney? {
        validationMessages = emptyMap()

        val errors = mutableMapOf<Field, String>()
        val account = mobileMoneyAccountNumber.trim()
        val digitCount = account.count(Char::isDigit)
        if (digitCount != 10) {
            errors[Field.ACCOUNT_NUMBER] = "Enter the 10-digit mobile money number."
        }
        val network = mobileMoneyNetwork
        if (network == null) {
            errors[Field.NETWORK] = "Choose the current network for this account."
        }

        var billing: PaymentSheetMobileMoneyInput.BillingDetails? = null
        if (savePaymentMethod) {
            val name = billingName.trim()
            val country = billingCountry.trim().uppercase()
            if (name.isEmpty()) {
                errors[Field.BILLING_NAME] = "Enter your name to save this account."
            }
            if (billingLine1.isBlank()) {
                errors[Field.BILLING_LINE_1] = "Enter your street address."
            }
            if (billingCity.isBlank()) {
                errors[Field.BILLING_CITY] = "Enter your city."
            }
            if (billingRegion.isBlank()) {
                errors[Field.BILLING_REGION] = "Enter your region."
            }
            if (billingPostCode.isBlank()) {
                errors[Field.BILLING_POST_CODE] = "Enter your postal code."
            }
            if (!country.matches(Regex("^[A-Z]{2}$"))) {
                errors[Field.BILLING_COUNTRY] = "Use a two-letter country code."
            }
            billing = PaymentSheetMobileMoneyInput.BillingDetails(
                name = name,
                phoneNumber = billingPhoneNumber.trimmedOrNull(),
                address = PaymentSheetMobileMoneyInput.BillingDetails.Address(
                    line1 = billingLine1.trimmedOrNull(),
                    line2 = billingLine2.trimmedOrNull(),
                    city = billingCity.trimmedOrNull(),
                    region = billingRegion.trimmedOrNull(),
                    postCode = billingPostCode.trimmedOrNull(),
                    country = country,
                ),
            )
        }

        validationMessages = errors
        if (errors.isNotEmpty() || network == null) return null
        return PaymentSheetPaymentSelection.MobileMoney(
            PaymentSheetMobileMoneyInput(
                network = network,
                accountNumber = account,
                billingDetails = billing,
                savePaymentMethod = savePaymentMethod,
            ),
        )
    }

    private fun updateNetworkSuggestion() {
        val digits = mobileMoneyAccountNumber.filter(Char::isDigit)
        if (digits.length >= 3) {
            networkSelectorRevealed = true
        }
        if (networkSelectionSource == NetworkSelectionSource.MANUAL) return
        val inferredNetwork = inferMobileMoneyNetwork(digits)
        if (inferredNetwork != null) {
            mobileMoneyNetwork = inferredNetwork
            networkSelectionSource = NetworkSelectionSource.SUGGESTED
        } else if (networkSelectionSource == NetworkSelectionSource.SUGGESTED) {
            mobileMoneyNetwork = null
            networkSelectionSource = null
        }
    }

    private fun initializeSelectedAmount(product: PaymentSheetPurchaseIntent.Product?) {
        val selection = product?.amountSelection
        selectedAmountValue = selection?.suggestions?.firstOrNull { it.recommended }?.value
            ?: selection?.minimum
            ?: 0L
    }

    private fun emitChangeIfNeeded() {
        val complete: Boolean
        val paymentMethod: String?
        when (state) {
            is State.AmountSelection -> {
                complete = canSelectAmount
                paymentMethod = null
            }
            is State.PurchaseIntent -> {
                complete = canContinuePurchaseIntent
                paymentMethod = null
            }
            is State.PurchasePayment -> {
                complete = canPay
                paymentMethod = "mobile_money"
            }
            is State.Ready -> {
                complete = canPay
                paymentMethod = if (
                    selectedMethod?.kind == PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY
                ) {
                    "mobile_money"
                } else {
                    selectedMethod?.stripeType
                }
            }
            else -> return
        }
        if (
            complete == lastChangeComplete &&
            paymentMethod == lastChangePaymentMethod
        ) {
            return
        }
        lastChangeComplete = complete
        lastChangePaymentMethod = paymentMethod
        lifecycle.emit(
            type = CheckoutEvent.Type.CHANGE,
            complete = complete,
            paymentMethod = paymentMethod,
        )
    }

    private fun inferMobileMoneyNetwork(
        digits: String,
    ): PaymentSheetMobileMoneyInput.Network? {
        if (digits.length < 3) return null
        return when (digits.take(3)) {
            "020", "050" -> PaymentSheetMobileMoneyInput.Network.TELECEL
            "024", "025", "053", "054", "055", "059" ->
                PaymentSheetMobileMoneyInput.Network.MTN
            "026", "027", "056", "057" -> PaymentSheetMobileMoneyInput.Network.AIRTEL
            else -> null
        }
    }

    private fun handle(
        outcome: PaymentSheetPaymentOutcome,
        session: PaymentSheetSession,
    ): PaymentSheetResult? = when (outcome) {
        is PaymentSheetPaymentOutcome.Completed -> {
            val documents = session.documents.merging(outcome.documents)
            state = State.Completed(
                session = session,
                documents = documents,
            )
            val event = lifecycle.emit(
                type = CheckoutEvent.Type.COMPLETED,
                order = CheckoutOrder.from(
                    session,
                    CheckoutOrder.Status.PAID,
                    documents,
                ),
            )
            PaymentSheetResult.Completed(event).also { terminalResult = it }
        }
        is PaymentSheetPaymentOutcome.RequiresConfirmation -> {
            telemetry.emit(PaymentSheetTelemetryEvent.Name.CONFIRMATION_REQUIRED)
            confirmationToken = ""
            validationMessages = emptyMap()
            state = State.Confirmation(session, outcome.challenge)
            lifecycle.emit(
                type = CheckoutEvent.Type.PAYMENT_ACTION_REQUIRED,
                order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_ACTION),
                action = CheckoutAction(
                    CheckoutAction.Kind.CONFIRMATION,
                    outcome.challenge.expiresAt,
                ),
            )
            null
        }
        is PaymentSheetPaymentOutcome.Pending -> {
            telemetry.emit(PaymentSheetTelemetryEvent.Name.AUTHORIZATION_REQUIRED)
            state = State.AwaitingResult(session, outcome.action)
            val action = outcome.action?.toCheckoutAction()
            if (action == null) {
                lifecycle.emit(
                    type = CheckoutEvent.Type.PAYMENT_PROCESSING,
                    order = CheckoutOrder.from(session, CheckoutOrder.Status.PROCESSING),
                )
            } else {
                lifecycle.emit(
                    type = CheckoutEvent.Type.PAYMENT_ACTION_REQUIRED,
                    order = CheckoutOrder.from(session, CheckoutOrder.Status.REQUIRES_ACTION),
                    action = action,
                )
            }
            null
        }
    }

    private fun currentCheckoutOrder(): CheckoutOrder? {
        val current = state
        val session = when (current) {
            is State.Ready -> current.session
            is State.Processing -> current.session
            is State.Confirmation -> current.session
            is State.AwaitingResult -> current.session
            is State.Completed -> current.session
            State.Loading, is State.AmountSelection, is State.PurchaseIntent,
            is State.PurchasePayment,
            is State.Failed -> return null
        }
        val status = when (current) {
            is State.Ready -> CheckoutOrder.Status.REQUIRES_PAYMENT
            is State.Processing -> CheckoutOrder.Status.PROCESSING
            is State.Confirmation, is State.AwaitingResult ->
                CheckoutOrder.Status.REQUIRES_ACTION
            is State.Completed -> CheckoutOrder.Status.PAID
            State.Loading, is State.AmountSelection, is State.PurchaseIntent,
            is State.PurchasePayment,
            is State.Failed ->
                CheckoutOrder.Status.REQUIRES_PAYMENT
        }
        return CheckoutOrder.from(session, status)
    }
}

private fun PaymentSheetExternalAction.toCheckoutAction(): CheckoutAction = when (this) {
    is PaymentSheetExternalAction.Redirect -> CheckoutAction(
        CheckoutAction.Kind.REDIRECT,
        expiresAt,
    )
    is PaymentSheetExternalAction.Authorize -> CheckoutAction(
        CheckoutAction.Kind.AUTHORIZATION,
        expiresAt,
    )
}

private fun String.trimmedOrNull(): String? = trim().ifEmpty { null }

private fun PaymentSheetException.toPaymentSheetFailure() = PaymentSheetFailure(
    code = code,
    message = message,
    requestId = requestId,
    retryAfterSeconds = retryAfterSeconds,
)
