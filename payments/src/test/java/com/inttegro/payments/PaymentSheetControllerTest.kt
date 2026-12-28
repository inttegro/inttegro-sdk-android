package com.inttegro.payments

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentSheetControllerTest {
    @Test
    fun separatesTheCurrencyCodeFromTheAmount() {
        assertTrue(PaymentSheetSession.Money(5_000, "GHS").formatted().startsWith("GHS "))
    }

    @Test
    fun defersFixedPriceOrderCreationUntilThePayerPays() = runBlocking {
        val prepared = session()
        val adapter = ControllerAdapter(
            session = prepared,
            purchaseIntent = purchaseIntent(),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration(purchaseIntentId = "sale_fixed"),
            adapter,
        )

        controller.load()

        assertTrue(controller.state is PaymentSheetController.State.PurchaseIntent)
        assertEquals(0, adapter.purchasePayCalls)

        controller.purchaseCustomerName = "Ama Mensah"
        controller.purchaseCustomerEmail = "ama@example.com"
        controller.continueWithPurchaseIntent()

        assertTrue(controller.state is PaymentSheetController.State.PurchasePayment)
        assertEquals(0, adapter.purchasePayCalls)

        controller.mobileMoneyAccountNumber = "0244000042"
        val result = controller.pay()

        assertTrue(result is PaymentSheetResult.Completed)
        assertEquals(1, adapter.purchasePayCalls)
        assertEquals("prod_fixed", adapter.purchaseSelection?.productId)
    }

    @Test
    fun keepsTheCreatedOrderWhenTheFirstPurchasePaymentAttemptFails() = runBlocking {
        val adapter = ControllerAdapter(
            session = session(),
            purchaseIntent = purchaseIntent(),
            purchaseFailure = PaymentSheetFailure(
                code = "payment_failed",
                message = "The payment could not be completed.",
            ),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration(purchaseIntentId = "sale_fixed"),
            adapter,
        )

        controller.load()
        controller.purchaseCustomerName = "Ama Mensah"
        controller.purchaseCustomerEmail = "ama@example.com"
        controller.continueWithPurchaseIntent()
        controller.mobileMoneyAccountNumber = "0244000042"

        assertNull(controller.pay())
        assertTrue(controller.state is PaymentSheetController.State.Ready)
        assertEquals("payment_failed", controller.inlineFailure?.code)
        assertEquals(1, adapter.purchasePayCalls)
    }

    @Test
    fun submitsTheChosenAmountOnlyWhenThePayerPays() = runBlocking {
        val selection = PaymentSheetAmountSelection(
            purchaseIntentId = "sale_test",
            merchantName = "Field & Form",
            productName = "Community garden",
            currency = "GHS",
            minimum = 500,
            maximum = 5_000,
            suggestions = listOf(
                PaymentSheetAmountSelection.Suggestion(
                    id = "recommended",
                    value = 1_000,
                    recommended = true,
                ),
            ),
        )
        val editableSelection = selection.copy(
            purchaseIntentId = null,
            orderId = "or_test",
            lineItemId = "li_selected",
        )
        val intent = PaymentSheetPurchaseIntent(
            id = "sale_test",
            merchantName = selection.merchantName,
            products = listOf(
                PaymentSheetPurchaseIntent.Product(
                    id = "prod_test",
                    name = selection.productName,
                    amountSelection = selection,
                ),
            ),
            defaultProductId = "prod_test",
        )
        val adapter = ControllerAdapter(editableSession(editableSelection), purchaseIntent = intent)
        val controller = PaymentSheetController(
            PaymentSheetConfiguration(purchaseIntentId = "sale_test"),
            adapter,
        )

        controller.load()
        assertTrue(controller.state is PaymentSheetController.State.PurchaseIntent)
        assertEquals(1_000L, controller.selectedAmountValue)

        controller.chooseAmount(1_250)
        controller.purchaseCustomerName = "Ama Mensah"
        controller.purchaseCustomerPhone = "0244000042"
        controller.continueWithPurchaseIntent()

        assertTrue(controller.state is PaymentSheetController.State.PurchasePayment)
        assertEquals(0, adapter.purchasePayCalls)
        controller.mobileMoneyAccountNumber = "0244000042"
        controller.pay()

        assertEquals(1, adapter.purchasePayCalls)
        assertEquals(1_250L, adapter.purchaseSelection?.selectedAmount?.value)
    }

    @Test
    fun editsCustomerSelectedAmountOnAMerchantCreatedOrder() = runBlocking {
        val selection = PaymentSheetAmountSelection(
            orderId = "or_test",
            lineItemId = "li_selected",
            merchantName = "Field & Form",
            productName = "Community garden",
            currency = "GHS",
            minimum = 500,
            maximum = 5_000,
        )
        val adapter = ControllerAdapter(editableSession(selection))
        val controller = PaymentSheetController(
            PaymentSheetConfiguration(orderId = "or_test"),
            adapter,
        )

        controller.load()
        assertTrue(controller.state is PaymentSheetController.State.Ready)
        assertTrue(controller.canChangeAmount)

        controller.editAmount("li_selected")
        controller.chooseAmount(2_500)
        controller.continueWithSelectedAmount()

        assertTrue(controller.state is PaymentSheetController.State.Ready)
        assertEquals(2_500L, adapter.updatedAmount?.value)
        assertNull(adapter.purchaseSelection)
    }

    @Test
    fun suggestsANetworkAndPreservesAPortedNumberOverride() = runBlocking {
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            ControllerAdapter(session()),
        )
        controller.load()

        controller.mobileMoneyAccountNumber = "024"

        assertTrue(controller.networkSelectorRevealed)
        assertEquals(PaymentSheetMobileMoneyInput.Network.MTN, controller.mobileMoneyNetwork)
        assertEquals(
            "Suggested MTN from prefix 024. Change it if this number has been ported.",
            controller.networkSuggestionHint,
        )

        controller.selectMobileMoneyNetwork(PaymentSheetMobileMoneyInput.Network.TELECEL)
        assertEquals(
            "This number is usually associated with MTN, but you can continue with " +
                "Telecel if this number was moved.",
            controller.networkSuggestionHint,
        )

        controller.mobileMoneyAccountNumber = ""
        assertTrue(controller.networkSelectorRevealed)
        assertEquals(PaymentSheetMobileMoneyInput.Network.TELECEL, controller.mobileMoneyNetwork)
    }

    @Test
    fun requiresANetworkWhenTheAccountPrefixIsUnknown() = runBlocking {
        val adapter = ControllerAdapter(session())
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            adapter,
        )
        controller.load()

        controller.mobileMoneyAccountNumber = "0991234567"

        assertNull(controller.mobileMoneyNetwork)
        assertTrue(!controller.canPay)
        assertEquals(
            "We could not match that prefix. Choose the current network for this account.",
            controller.networkSuggestionHint,
        )
        assertNull(controller.pay())
        assertEquals(
            "Choose the current network for this account.",
            controller.validationMessage(PaymentSheetController.Field.NETWORK),
        )
        assertEquals(0, adapter.payCalls)
    }

    @Test
    fun validatesPayerInputWithoutClearingIt() = runBlocking {
        val adapter = ControllerAdapter(session())
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            adapter,
        )
        controller.load()
        controller.mobileMoneyAccountNumber = "12"
        controller.savePaymentMethod = true
        controller.billingName = ""
        controller.billingCountry = "Ireland"

        val result = controller.pay()

        assertNull(result)
        assertTrue(controller.state is PaymentSheetController.State.Ready)
        assertEquals("12", controller.mobileMoneyAccountNumber)
        assertEquals(
            "Enter the 10-digit mobile money number.",
            controller.validationMessage(PaymentSheetController.Field.ACCOUNT_NUMBER),
        )
        assertEquals(
            "Enter your name to save this account.",
            controller.validationMessage(PaymentSheetController.Field.BILLING_NAME),
        )
        assertEquals(
            "Enter your street address.",
            controller.validationMessage(PaymentSheetController.Field.BILLING_LINE_1),
        )
        assertEquals(
            "Enter your city.",
            controller.validationMessage(PaymentSheetController.Field.BILLING_CITY),
        )
        assertEquals(
            "Enter your region.",
            controller.validationMessage(PaymentSheetController.Field.BILLING_REGION),
        )
        assertEquals(
            "Enter your postal code.",
            controller.validationMessage(PaymentSheetController.Field.BILLING_POST_CODE),
        )
        assertEquals(0, adapter.payCalls)
    }

    @Test
    fun requiresCompleteBillingAddressWhenSavingPaymentMethod() = runBlocking {
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            ControllerAdapter(session()),
        )
        controller.load()
        controller.mobileMoneyAccountNumber = "0244000042"
        controller.savePaymentMethod = true
        controller.billingName = "Ama Mensah"
        controller.billingLine1 = "14 Independence Avenue"
        controller.billingCity = "Accra"
        controller.billingRegion = "Greater Accra"

        assertTrue(!controller.canPay)

        controller.billingPostCode = "GA-184-8164"

        assertTrue(controller.canPay)
    }

    @Test
    fun entersConfirmationAndValidatesTheExactTokenSize() = runBlocking {
        val challenge = PaymentSheetConfirmationChallenge(
            paymentId = "py_test",
            confirmationId = "sc_test",
            tokenSize = 6,
        )
        val adapter = ControllerAdapter(
            session = session(),
            payOutcome = PaymentSheetPaymentOutcome.RequiresConfirmation(challenge),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            adapter,
        )
        controller.load()
        controller.mobileMoneyAccountNumber = "0244000042"

        assertNull(controller.pay())
        assertTrue(controller.state is PaymentSheetController.State.Confirmation)

        controller.confirmationToken = "123"
        assertNull(controller.submitConfirmation())
        assertEquals(
            "Enter the 6-digit code.",
            controller.validationMessage(PaymentSheetController.Field.CONFIRMATION_TOKEN),
        )
        assertEquals("123", controller.confirmationToken)
        assertEquals(0, adapter.confirmCalls)
    }

    @Test
    fun awaitsProviderAuthorizationAndCompletesAfterRefresh() = runBlocking {
        val action = PaymentSheetExternalAction.Authorize(scheme = "mobile_money")
        val adapter = ControllerAdapter(
            session = session(),
            payOutcome = PaymentSheetPaymentOutcome.Pending(action),
            refreshOutcome = PaymentSheetPaymentOutcome.Completed(),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            adapter,
        )
        controller.load()
        controller.mobileMoneyAccountNumber = "0244000042"

        assertNull(controller.pay())
        val awaiting = controller.state as PaymentSheetController.State.AwaitingResult
        assertEquals(action, awaiting.action)
        val result = controller.refreshPayment()
        assertTrue(result is PaymentSheetResult.Completed)
        val completed = controller.state as PaymentSheetController.State.Completed
        assertEquals("or_test", completed.session.id)
        assertEquals("or_test", controller.completedResult?.event?.order?.id)
        assertEquals(
            CheckoutEvent.Type.COMPLETED,
            controller.completedResult?.event?.type,
        )
        assertEquals(1, adapter.refreshCalls)
    }

    @Test
    fun emitsConfirmationAndProviderAuthorizationLifecycleEvents() = runBlocking {
        val challenge = PaymentSheetConfirmationChallenge(
            paymentId = "py_test",
            confirmationId = "sc_test",
            tokenSize = 6,
        )
        val events = mutableListOf<PaymentSheetTelemetryEvent>()
        val telemetry = PaymentSheetTelemetry(
            listener = events::add,
            flowId = "550e8400-e29b-41d4-a716-446655440000",
        )
        val adapter = ControllerAdapter(
            session = session(),
            payOutcome = PaymentSheetPaymentOutcome.RequiresConfirmation(challenge),
            confirmOutcome = PaymentSheetPaymentOutcome.Pending(
                PaymentSheetExternalAction.Authorize(scheme = "mtn"),
            ),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            adapter,
            telemetry,
        )

        controller.load()
        controller.mobileMoneyAccountNumber = "0244000042"
        assertNull(controller.pay())
        controller.confirmationToken = "123456"
        assertNull(controller.submitConfirmation())

        assertEquals(
            listOf(
                PaymentSheetTelemetryEvent.Name.CHECKOUT_LOAD_STARTED,
                PaymentSheetTelemetryEvent.Name.CHECKOUT_LOAD_SUCCEEDED,
                PaymentSheetTelemetryEvent.Name.PAYMENT_ATTEMPT_STARTED,
                PaymentSheetTelemetryEvent.Name.CONFIRMATION_REQUIRED,
                PaymentSheetTelemetryEvent.Name.AUTHORIZATION_REQUIRED,
            ),
            events.map { it.name },
        )
    }

    @Test
    fun emitsCanonicalLifecycleWhenTelemetryIsDisabled() = runBlocking {
        val events = mutableListOf<CheckoutEvent>()
        val telemetry = PaymentSheetTelemetry(
            configuration = PaymentSheetConfiguration.Telemetry(enabled = false),
        )
        val lifecycle = CheckoutLifecycle(
            flowId = "550e8400-e29b-41d4-a716-446655440000",
            listener = events::add,
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"),
            ControllerAdapter(session()),
            telemetry,
            lifecycle,
        )

        controller.load()
        controller.mobileMoneyAccountNumber = "0244000042"
        val result = controller.pay()

        assertTrue(result is PaymentSheetResult.Completed)
        assertEquals(
            listOf(
                CheckoutEvent.Type.READY,
                CheckoutEvent.Type.CHANGE,
                CheckoutEvent.Type.CHANGE,
                CheckoutEvent.Type.PAYMENT_ATTEMPT_STARTED,
                CheckoutEvent.Type.COMPLETED,
            ),
            events.map { it.type },
        )
        assertEquals(listOf(1, 2, 3, 4, 5), events.map { it.sequence })
        assertEquals("or_test", events.last().order?.id)
    }

    private fun session() = PaymentSheetSession(
        id = "or_test",
        merchant = PaymentSheetSession.Merchant("Field & Form"),
        amount = PaymentSheetSession.Money(12_500, "GHS"),
        paymentMethods = listOf(
            PaymentSheetSession.PaymentMethod(
                id = "new_mobile_money",
                kind = PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY,
                source = PaymentSheetSession.PaymentMethod.Source.NEW,
                label = "Mobile money",
            ),
        ),
        expiresAt = Instant.MAX,
    )

    private fun purchaseIntent() = PaymentSheetPurchaseIntent(
        id = "sale_fixed",
        merchantName = "Field & Form",
        products = listOf(
            PaymentSheetPurchaseIntent.Product(
                id = "prod_fixed",
                name = "Woven basket",
                fixedAmount = PaymentSheetSession.Money(12_500, "GHS"),
            ),
        ),
        defaultProductId = "prod_fixed",
    )

    private fun editableSession(selection: PaymentSheetAmountSelection) = session().copy(
        lineItems = listOf(
            PaymentSheetSession.LineItem(
                id = "li_selected",
                name = "Community garden",
                total = PaymentSheetSession.Money(1_000, "GHS"),
                amountSelection = selection,
            ),
        ),
    )
}

private class ControllerAdapter(
    private val session: PaymentSheetSession,
    private val purchaseIntent: PaymentSheetPurchaseIntent? = null,
    private val payOutcome: PaymentSheetPaymentOutcome =
        PaymentSheetPaymentOutcome.Completed(),
    private val confirmOutcome: PaymentSheetPaymentOutcome =
        PaymentSheetPaymentOutcome.Completed(),
    private val refreshOutcome: PaymentSheetPaymentOutcome =
        PaymentSheetPaymentOutcome.Completed(),
    private val purchaseFailure: PaymentSheetFailure? = null,
) : PaymentSheetAdapter {
    var payCalls = 0
        private set
    var confirmCalls = 0
        private set
    var refreshCalls = 0
        private set
    var purchasePayCalls = 0
        private set
    var purchaseSelection: PaymentSheetPurchaseSelection? = null
        private set

    override suspend fun retrieve(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetSession = session

    override suspend fun retrievePurchaseIntent(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetPurchaseIntent = requireNotNull(purchaseIntent)

    var updatedAmount: PaymentSheetSession.Money? = null
        private set

    override suspend fun payPurchaseIntent(
        configuration: PaymentSheetConfiguration,
        intent: PaymentSheetPurchaseIntent,
        purchaseSelection: PaymentSheetPurchaseSelection,
        paymentSelection: PaymentSheetPaymentSelection,
    ): PaymentSheetPurchasePaymentResult {
        purchasePayCalls += 1
        this.purchaseSelection = purchaseSelection
        return PaymentSheetPurchasePaymentResult(
            session = session,
            outcome = payOutcome.takeIf { purchaseFailure == null },
            failure = purchaseFailure,
        )
    }

    override suspend fun updateAmount(
        configuration: PaymentSheetConfiguration,
        orderId: String,
        lineItemId: String,
        amount: PaymentSheetSession.Money,
    ): PaymentSheetSession {
        updatedAmount = amount
        return session
    }

    override suspend fun pay(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        selection: PaymentSheetPaymentSelection,
    ): PaymentSheetPaymentOutcome {
        payCalls += 1
        return payOutcome
    }

    override suspend fun requestConfirmation(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
    ): PaymentSheetPaymentOutcome = PaymentSheetPaymentOutcome.RequiresConfirmation(challenge)

    override suspend fun confirmPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
        token: String,
    ): PaymentSheetPaymentOutcome {
        confirmCalls += 1
        return confirmOutcome
    }

    override suspend fun refreshPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
    ): PaymentSheetPaymentOutcome {
        refreshCalls += 1
        return refreshOutcome
    }
}
