package com.inttegro.payments

import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Public Checkout transport used by the native payment sheet.
 *
 * The adapter never accepts a merchant API key. It loads merchant identity and
 * commercial terms from Checkout, keeps mutation retries idempotent, propagates
 * valid host trace context, and emits only privacy-safe diagnostics.
 *
 * @param transport HTTP boundary used to call public Checkout.
 * @param telemetry Optional host-owned diagnostic source.
 */
class CheckoutPaymentSheetAdapter internal constructor(
    private val transport: CheckoutTransport,
    private val telemetry: PaymentSheetTelemetry? = null,
    private val pages: CheckoutTransport? = null,
    private val retryDelay: suspend (Long) -> Unit = { seconds -> delay(seconds * 1_000) },
) : PaymentSheetAdapter {
    private val attemptKeys = ConcurrentHashMap<String, String>()

    /**
     * Creates a production Checkout adapter.
     *
     * Keep the default URL unless Inttegro supplied a sandbox or controlled test
     * environment. Payer details must never pass through an untrusted proxy.
     *
     * @param baseUrl Base URL for Inttegro's public Checkout API.
     * @param telemetry Optional host-owned diagnostic source.
     */
    @JvmOverloads
    constructor(
        baseUrl: String = "https://api.inttegro.com",
        telemetry: PaymentSheetTelemetry? = null,
    ) : this(
        HttpCheckoutTransport(baseUrl),
        telemetry,
        pages = HttpCheckoutTransport(if (baseUrl.trimEnd('/') == "https://api.inttegro.com")
            "https://pages.inttegro.com" else baseUrl),
    )

    /** Retrieves the client-safe Checkout projection for the finalized Order. */
    override suspend fun retrieve(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetSession {
        val orderId = configuration.orderId ?: throw PaymentSheetException(
            "invalid_configuration",
            "An Order ID is required for this checkout.",
        )
        val response = post(
            path = "checkout/lookup",
            body = mapOf("order_id" to orderId, "include_native_payment_methods" to true),
            idempotencyKey = null,
        )
        return try {
            val checkout = response.requireCheckout(telemetry, "checkout.lookup")
            checkout.order.requireMatchingOrder(orderId)
            checkout.order.toPaymentSheetSession()
        } catch (error: PaymentSheetException) {
            throw error.withMetadata(response)
        }
    }

    /** Retrieves the client-safe Buy-link choices without creating an Order. */
    override suspend fun retrievePurchaseIntent(
        configuration: PaymentSheetConfiguration,
    ): PaymentSheetPurchaseIntent {
        val purchaseIntentId = configuration.purchaseIntentId ?: throw PaymentSheetException(
            "invalid_configuration",
            "A Purchase Intent ID is required for this checkout.",
        )
        val response = post(
            path = "checkout/lookup",
            body = mapOf(
                "purchase_intent_id" to purchaseIntentId,
                "request_meta" to mapOf(
                    "response" to mapOf(
                        "projection" to mapOf(
                            "product" to mapOf("omit" to listOf("media")),
                        ),
                    ),
                ),
            ),
            idempotencyKey = null,
        )
        return response.requirePurchaseIntent(telemetry, "checkout.lookup")
            .toPaymentSheetPurchaseIntent()
    }

    // Finalize the selected variant and total before requesting country-specific rules.
    internal suspend fun preparePurchase(
        configuration: PaymentSheetConfiguration,
        selection: PaymentSheetPurchaseSelection,
    ): PaymentSheetSession {
        val id = configuration.purchaseIntentId?.takeIf { it.matches(Regex("sale_[A-Za-z0-9_-]+")) }
            ?: throw PaymentSheetException("invalid_configuration", "A Buy link is required.")
        val payload = mutableMapOf<String, Any>(
            "variant_product_id" to selection.productId,
            "quantity" to selection.quantity,
            "customer" to mutableMapOf<String, Any>("name" to selection.customer.name).apply {
                putIfPresent("email", selection.customer.emailAddress)
                putIfPresent("phone", selection.customer.phoneNumber)
            },
        )
        selection.selectedAmount?.let {
            payload["selected_amount"] = mapOf("currency" to it.currency.lowercase(), "value" to it.value)
        }
        val key = attemptKeys.computeIfAbsent(fingerprint("prepare#$id#" + JSONObject(payload).toString())) {
            "pages-buy-" + UUID.randomUUID()
        }
        val response = (pages ?: transport).post("buy/$id/intent", payload, key, emptyMap())
        val orderId = if (response.statusCode in 200..299) runCatching {
            JSONObject(response.body).getString("orderId").takeIf { it.matches(Regex("or_[a-zA-Z0-9_-]+")) }
        }.getOrNull() else null
        if (orderId == null) throw PaymentSheetException("checkout_unavailable", "Could not prepare your order. Please try again.")
        return retrieve(configuration.copy(orderId = orderId, purchaseIntentId = null))
    }

    /** Combines Order creation and payment for a single-request integration. The native sheet prepares the Order on Continue. */
    override suspend fun payPurchaseIntent(
        configuration: PaymentSheetConfiguration,
        intent: PaymentSheetPurchaseIntent,
        purchaseSelection: PaymentSheetPurchaseSelection,
        paymentSelection: PaymentSheetPaymentSelection,
    ): PaymentSheetPurchasePaymentResult {
        val purchaseIntentId = configuration.purchaseIntentId ?: throw PaymentSheetException(
            "invalid_configuration",
            "A Purchase Intent ID is required to pay this checkout.",
        )
        if (intent.id != purchaseIntentId) throw PaymentSheetException(
            "invalid_configuration",
            "The Purchase Intent selection does not match this checkout.",
        )
        val request = paymentRequest("purchase_intent_id", purchaseIntentId, paymentSelection)
        val body = request.body.toMutableMap().apply {
            put("variant_product_id", purchaseSelection.productId)
            put("quantity", purchaseSelection.quantity)
            put(
                "customer_data",
                buildMap {
                    put("name", purchaseSelection.customer.name)
                    purchaseSelection.customer.emailAddress?.takeIf(String::isNotBlank)?.let {
                        put("email_address", it)
                    }
                    purchaseSelection.customer.phoneNumber?.takeIf(String::isNotBlank)?.let {
                        put("phone_number", it)
                    }
                },
            )
            purchaseSelection.selectedAmount?.let { amount ->
                put(
                    "selected_amount",
                    mapOf(
                        "currency" to amount.currency.lowercase(),
                        "value" to amount.value,
                    ),
                )
            }
        }
        val attempt = fingerprint(
            listOf(
                "pay",
                request.fingerprint,
                purchaseSelection.productId,
                purchaseSelection.quantity.toString(),
                purchaseSelection.selectedAmount?.currency.orEmpty(),
                purchaseSelection.selectedAmount?.value?.toString().orEmpty(),
                purchaseSelection.customer.name,
                purchaseSelection.customer.emailAddress.orEmpty(),
                purchaseSelection.customer.phoneNumber.orEmpty(),
            ).joinToString("#"),
        )
        val idempotencyKey = attemptKeys.computeIfAbsent(attempt) {
            UUID.randomUUID().toString()
        }
        val response = post(
            path = "checkout/pay",
            body = body,
            idempotencyKey = idempotencyKey,
        )
        val projection = response.purchasePaymentProjection(telemetry, "checkout.pay")
        val session = projection.order.toPaymentSheetSession(requiresSelection = false)
        projection.failure?.let { failure ->
            return PaymentSheetPurchasePaymentResult(
                session = session,
                failure = PaymentSheetFailure(
                    code = failure.code,
                    message = failure.message,
                    requestId = failure.requestId,
                    retryAfterSeconds = failure.retryAfterSeconds,
                ),
            )
        }
        return PaymentSheetPurchasePaymentResult(
            session = session,
            outcome = projection.order.paymentOutcome(response),
        )
    }

    /** Updates a payer-selected amount while the Checkout Order is still pristine. */
    override suspend fun updateAmount(
        configuration: PaymentSheetConfiguration,
        orderId: String,
        lineItemId: String,
        amount: PaymentSheetSession.Money,
    ): PaymentSheetSession {
        val fingerprint = fingerprint(
            "select_amount#$orderId#${amount.currency}#${amount.value}",
        )
        val idempotencyKey = attemptKeys.computeIfAbsent(fingerprint) {
            UUID.randomUUID().toString()
        }
        val response = post(
            path = "checkout/select_amount",
            body = mapOf(
                "order_id" to orderId,
                "line_items" to listOf(
                    mapOf(
                        "id" to lineItemId,
                        "selected_amount" to mapOf(
                            "currency" to amount.currency.lowercase(),
                            "value" to amount.value,
                        ),
                    ),
                ),
            ),
            idempotencyKey = idempotencyKey,
        )
        val updated = response.requireOrder(telemetry, "checkout.select_amount")
        updated.requireMatchingOrder(orderId)
        val methods = updated.optJSONObject("payment")?.optJSONObject("payment_method_types")
        if (methods != null && methods.keys().asSequence().any {
                it != "mobile_money" && methods.optJSONObject(it)?.optBoolean("enabled") == true
            }) {
            return retrieve(configuration.copy(orderId = orderId, purchaseIntentId = null))
        }
        return updated.toPaymentSheetSession()
    }

    /** Starts or retries payment with a stable key for the exact selection. */
    override suspend fun pay(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        selection: PaymentSheetPaymentSelection,
    ): PaymentSheetPaymentOutcome {
        if (selection is PaymentSheetPaymentSelection.Saved &&
            (selection.paymentMethod.kind == PaymentSheetSession.PaymentMethod.Kind.STRIPE ||
            selection.paymentMethod !in session.paymentMethods)) {
            throw PaymentSheetException("unsupported_payment_method", "Choose an available payment method.")
        }
        val request = paymentRequest("order_id", session.id, selection)
        val quote = session.mobileMoneyQuote
        if (!session.amount.currency.equals("GHS", true) &&
            (quote == null || quote.original != session.amount || !quote.expiresAt.isAfter(Instant.now()))) {
            throw PaymentSheetException("mobile_money_quote_expired", "Refresh the exchange rate before paying.")
        }
        val attempt = fingerprint("pay#${request.fingerprint}#${quote?.id.orEmpty()}")
        val idempotencyKey = attemptKeys.computeIfAbsent(attempt) {
            UUID.randomUUID().toString()
        }
        val response = post(
            path = "checkout/pay",
            body = if (quote == null) request.body else request.body + ("mobile_money_quote_id" to quote.id),
            idempotencyKey = idempotencyKey,
        )
        return response.paymentOutcome("checkout.pay")
    }

    /** Requests a replacement confirmation code with replay protection. */
    override suspend fun requestConfirmation(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
    ): PaymentSheetPaymentOutcome {
        val requestFingerprint = "${session.id}#${challenge.confirmationId ?: "new"}"
        val attempt = fingerprint("request_confirmation#$requestFingerprint")
        val idempotencyKey = attemptKeys.computeIfAbsent(attempt) {
            UUID.randomUUID().toString()
        }
        return post(
            path = "checkout/request_confirmation",
            body = mapOf("order_id" to session.id),
            idempotencyKey = idempotencyKey,
        ).paymentOutcome("checkout.request_confirmation")
    }

    /** Submits the confirmation token for the current payment attempt. */
    override suspend fun confirmPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
        challenge: PaymentSheetConfirmationChallenge,
        token: String,
    ): PaymentSheetPaymentOutcome {
        val body = mutableMapOf<String, Any>(
            "order_id" to session.id,
            "token" to token,
        ).apply {
            challenge.paymentId?.let { put("payment_id", it) }
            challenge.confirmationId?.let { put("confirmation_id", it) }
        }
        val requestFingerprint = listOf(
            session.id,
            challenge.paymentId.orEmpty(),
            challenge.confirmationId.orEmpty(),
            token,
        ).joinToString("#")
        val attempt = fingerprint("confirm_payment#$requestFingerprint")
        val idempotencyKey = attemptKeys.computeIfAbsent(attempt) {
            UUID.randomUUID().toString()
        }
        return post(
            path = "checkout/confirm_payment",
            body = body,
            idempotencyKey = idempotencyKey,
        ).paymentOutcome("checkout.confirm_payment")
    }

    private fun JSONObject.requireMatchingOrder(orderId: String) {
        if (optString("id") != orderId) {
            throw PaymentSheetException("invalid_checkout_response", "The order did not match.")
        }
    }

    // StripeAttempt submits once. Transport retries reuse the same request, so neither
    // the proof nor the client secret needs to live in the adapter's attempt cache.
    internal suspend fun submitStripe(
        session: PaymentSheetSession,
        method: PaymentSheetSession.PaymentMethod,
        reference: String?,
        returnUrl: String,
    ): String? {
        val account = method.stripe
        val type = method.stripeType
        if (account == null || type == null || method !in session.paymentMethods ||
            method.kind != PaymentSheetSession.PaymentMethod.Kind.STRIPE || session.amount.value <= 0) {
            throw PaymentSheetException("unsupported_payment_method", "Choose an available payment method.")
        }
        val token = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val amount = session.amount
        val body = mutableMapOf<String, Any>(
            "order_id" to session.id,
            "authentication_token" to token,
            "expected_amount" to mapOf("value" to amount.value, "currency" to amount.currency.lowercase()),
        )
        if (method.source == PaymentSheetSession.PaymentMethod.Source.SAVED) {
            require(reference == null)
            body["payment_method_id"] = method.id
        } else {
            requireNotNull(reference)
            val field = if (reference.startsWith("pm_")) "payment_method_id" else "confirmation_token_id"
            body["payment_method_data"] = mapOf(
                "type" to type,
                "stripe" to mapOf(field to reference, "return_url" to returnUrl),
            )
        }
        val response = post("checkout/pay", body, UUID.randomUUID().toString())
        val order = response.requireOrder(telemetry, "checkout.pay")
        order.requireMatchingOrder(session.id)
        val payment = order.optJSONObject("payment")
        payment?.optJSONObject("latest_error")?.let {
            throw it.toPaymentSheetException("confirmation_failed", "The payment could not be authorized.")
                .withMetadata(response)
        }
        if (reference?.startsWith("ctoken_") != true &&
            payment?.optJSONObject("next_action")?.optString("type") != "authenticate_payment") return null

        val credentials = post(
            "checkout/payment_credentials",
            mapOf("order_id" to session.id, "authentication_token" to token),
            null,
        ).decodeEnvelope(telemetry, "checkout.payment_credentials").optJSONObject("payment_credentials")
        val stripe = credentials?.optJSONObject("stripe")
        val secret = stripe?.opt("client_secret") as? String
        if (credentials?.opt("provider") != "stripe" || NativeStripeAccount.parse(stripe) != account || secret == null ||
            !secret.startsWith("pi_") || "_secret_" !in secret) {
            throw PaymentSheetException("invalid_checkout_response", "Could not verify payment details.")
        }
        return secret
    }

    internal suspend fun stripeResult(session: PaymentSheetSession): PaymentSheetPaymentOutcome? {
        val response = post("checkout/lookup", mapOf("order_id" to session.id), null)
        val order = response.requireOrder(telemetry, "checkout.lookup")
        if (order.optString("id") != session.id) throw PaymentSheetException("invalid_checkout_response", "The order did not match.")
        val payment = order.optJSONObject("payment")
        if (order.optString("status") !in setOf("paid", "completed") && payment?.optString("status") != "paid") {
            if (payment?.optJSONObject("next_action")?.optString("type") == "authenticate_payment") return null
            if (payment?.optJSONObject("next_action")?.optString("type") in setOf(null, "execute") &&
                payment?.optJSONObject("latest_error") == null &&
                payment?.optString("status") !in setOf("processing", "pending", "submitted", "in_progress", "executed") &&
                order.optString("status") != "processing") return null
        }
        return order.paymentOutcome(response)
    }

    /** Retrieves the latest authoritative payment state from Checkout. */
    override suspend fun refreshPayment(
        configuration: PaymentSheetConfiguration,
        session: PaymentSheetSession,
    ): PaymentSheetPaymentOutcome = post(
        path = "checkout/lookup",
        body = mapOf("order_id" to session.id),
        idempotencyKey = null,
    ).paymentOutcome("checkout.lookup")

    private fun CheckoutHttpResponse.paymentOutcome(operation: String): PaymentSheetPaymentOutcome =
        try {
            requireOrder(telemetry, operation).paymentOutcome(this)
        } catch (error: PaymentSheetException) {
            throw error.withMetadata(this)
        }

    private fun paymentRequest(
        referenceName: String,
        referenceId: String,
        selection: PaymentSheetPaymentSelection,
    ): PaymentRequest = when (selection) {
        is PaymentSheetPaymentSelection.Saved -> PaymentRequest(
            body = mapOf(
                referenceName to referenceId,
                "payment_method_id" to selection.paymentMethod.id,
            ),
            fingerprint = "$referenceId#saved#${selection.paymentMethod.id}",
        )
        is PaymentSheetPaymentSelection.MobileMoney -> {
            val input = selection.input
            val methodData = mutableMapOf<String, Any>(
                "type" to "mobile_money",
                "mobile_money" to mapOf(
                    "network" to input.network.wireValue,
                    "account_number" to input.accountNumber,
                ),
            )
            val fingerprint = mutableListOf(
                referenceId,
                "mobile_money",
                input.network.wireValue,
                input.accountNumber,
                "save:${input.savePaymentMethod}",
            )
            input.billingDetails?.let { billing ->
                val address = mutableMapOf<String, Any>("country" to billing.address.country)
                    .apply {
                        putIfPresent("line1", billing.address.line1)
                        putIfPresent("line2", billing.address.line2)
                        putIfPresent("city", billing.address.city)
                        putIfPresent("region", billing.address.region)
                        putIfPresent("post_code", billing.address.postCode)
                    }
                methodData["billing_details"] = mutableMapOf<String, Any>(
                    "name" to billing.name,
                    "address" to address,
                ).apply {
                    putIfPresent("phone_number", billing.phoneNumber)
                }
                fingerprint += listOf(
                    billing.name,
                    billing.phoneNumber.orEmpty(),
                    billing.address.line1.orEmpty(),
                    billing.address.line2.orEmpty(),
                    billing.address.city.orEmpty(),
                    billing.address.region.orEmpty(),
                    billing.address.postCode.orEmpty(),
                    billing.address.country,
                )
            }
            PaymentRequest(
                body = mapOf(
                    referenceName to referenceId,
                    "payment_method_data" to methodData,
                    "save_payment_method" to input.savePaymentMethod,
                ),
                fingerprint = fingerprint.joinToString("#"),
            )
        }
    }

    private fun JSONObject.paymentOutcome(
        response: CheckoutHttpResponse,
    ): PaymentSheetPaymentOutcome {
        val payment = optJSONObject("payment")
        val orderStatus = stringOrNull("status")
        val paymentStatus = payment?.stringOrNull("status")

        if (orderStatus == "paid" || orderStatus == "completed" || paymentStatus == "paid") {
            return PaymentSheetPaymentOutcome.Completed(documents = paymentSheetDocuments())
        }
        payment?.optJSONObject("latest_error")?.let { error ->
            throw error.toPaymentSheetException(
                fallbackCode = "confirmation_failed",
                fallbackMessage = "The payment could not be authorized.",
            ).withMetadata(response)
        }
        confirmationChallenge()?.let {
            return PaymentSheetPaymentOutcome.RequiresConfirmation(it)
        }
        externalAction()?.let {
            return PaymentSheetPaymentOutcome.Pending(it)
        }
        if (payment?.optJSONObject("next_action")?.stringOrNull("type") in setOf("execute", "authenticate_payment") ||
            payment?.optJSONObject("next_action") == null
        ) {
            return PaymentSheetPaymentOutcome.Pending()
        }
        throw PaymentSheetException(
            code = "payment_requires_action",
            message =
                "This payment needs an authorization step that this SDK version does not support yet.",
        ).withMetadata(response)
    }

    private suspend fun post(
        path: String,
        body: Map<String, Any>,
        idempotencyKey: String?,
    ): CheckoutHttpResponse {
        val operation = path.replace('/', '.')
        telemetry?.emit(PaymentSheetTelemetryEvent.Name.REQUEST_PREPARED, operation)
        var attempt = 0
        while (true) {
            telemetry?.emit(PaymentSheetTelemetryEvent.Name.HTTP_ATTEMPT_STARTED, operation)
            val response = try {
                transport.post(
                    path = path,
                    body = body,
                    idempotencyKey = idempotencyKey,
                    headers = telemetry?.traceHeaders().orEmpty(),
                ).also { received ->
                    telemetry?.emit(
                        name = PaymentSheetTelemetryEvent.Name.RESPONSE_RECEIVED,
                        operation = operation,
                        httpStatusCode = received.statusCode,
                        requestId = received.requestId,
                        retryAfterSeconds = received.retryAfterSeconds,
                    )
                }
            } catch (error: Throwable) {
                telemetry?.emit(
                    name = PaymentSheetTelemetryEvent.Name.REQUEST_FAILED,
                    operation = operation,
                    errorType = PaymentSheetTelemetry.safeErrorType(error),
                )
                throw error
            }
            if (response.statusCode == 503 &&
                (idempotencyKey != null || path == "checkout/payment_credentials") &&
                attempt == 0 &&
                response.retryAfterSeconds != null
            ) {
                attempt += 1
                retryDelay(response.retryAfterSeconds.toLong())
                continue
            }
            return response
        }
    }
}

private data class PaymentRequest(
    val body: Map<String, Any>,
    val fingerprint: String,
)

internal data class CheckoutHttpResponse(
    val statusCode: Int,
    val body: String,
    val requestId: String? = null,
    val retryAfterSeconds: Int? = null,
) {
    data class CheckoutProjection(
        val order: JSONObject,
    )

    data class PurchasePaymentProjection(
        val order: JSONObject,
        val failure: PaymentSheetException?,
    )

    fun requireCheckout(
        telemetry: PaymentSheetTelemetry? = null,
        operation: String? = null,
    ): CheckoutProjection {
        val envelope = decodeEnvelope(telemetry, operation)
        val order = envelope.optJSONObject("order") ?: throw PaymentSheetException(
            code = "invalid_checkout_response",
            message = "Inttegro returned an invalid checkout response.",
            requestId = requestId,
            retryAfterSeconds = retryAfterSeconds,
        )
        return CheckoutProjection(
            order = order,
        )
    }

    fun requireOrder(
        telemetry: PaymentSheetTelemetry? = null,
        operation: String? = null,
    ): JSONObject {
        return requireCheckout(telemetry, operation).order
    }

    fun requirePurchaseIntent(
        telemetry: PaymentSheetTelemetry? = null,
        operation: String? = null,
    ): JSONObject {
        val envelope = decodeEnvelope(telemetry, operation)
        return envelope.optJSONObject("purchase_intent") ?: throw PaymentSheetException(
            code = "invalid_checkout_response",
            message = "Inttegro returned an invalid Purchase Intent response.",
            requestId = requestId,
            retryAfterSeconds = retryAfterSeconds,
        )
    }

    fun purchasePaymentProjection(
        telemetry: PaymentSheetTelemetry? = null,
        operation: String? = null,
    ): PurchasePaymentProjection {
        val envelope = decodeEnvelope(telemetry, operation, allowOrderWithError = true)
        val order = envelope.optJSONObject("order") ?: throw PaymentSheetException(
            code = "invalid_checkout_response",
            message = "Inttegro did not return the checkout Order.",
            requestId = requestId,
            retryAfterSeconds = retryAfterSeconds,
        )
        val error = envelope.optJSONObject("error")
        if (error != null) {
            return PurchasePaymentProjection(
                order = order,
                failure = error.toPaymentSheetException(
                    fallbackCode = "payment_failed",
                    fallbackMessage = "The payment could not be completed.",
                ).withMetadata(this),
            )
        }
        return PurchasePaymentProjection(order = order, failure = null)
    }

    internal fun decodeEnvelope(
        telemetry: PaymentSheetTelemetry?,
        operation: String?,
        allowOrderWithError: Boolean = false,
    ): JSONObject {
        val envelope = runCatching { JSONObject(body) }.getOrElse {
            telemetry?.emit(
                name = PaymentSheetTelemetryEvent.Name.REQUEST_FAILED,
                operation = operation,
                httpStatusCode = statusCode,
                requestId = requestId,
                retryAfterSeconds = retryAfterSeconds,
                errorType = "decode_error",
            )
            throw PaymentSheetException(
                code = "invalid_checkout_response",
                message = "Inttegro returned an invalid checkout response.",
                requestId = requestId,
                retryAfterSeconds = retryAfterSeconds,
            )
        }
        telemetry?.emit(
            name = PaymentSheetTelemetryEvent.Name.RESPONSE_DECODED,
            operation = operation,
            httpStatusCode = statusCode,
            requestId = requestId,
            retryAfterSeconds = retryAfterSeconds,
        )
        envelope.optJSONObject("error")?.takeUnless {
            allowOrderWithError && envelope.optJSONObject("order") != null
        }?.let { error ->
            throw error.toPaymentSheetException(
                fallbackCode = "checkout_unavailable",
                fallbackMessage = "The checkout could not be loaded.",
            ).withMetadata(this)
        }
        if (statusCode !in 200..299 &&
            !(allowOrderWithError && envelope.optJSONObject("order") != null)
        ) {
            throw PaymentSheetException(
                code = "checkout_http_$statusCode",
                message = "Inttegro could not complete the checkout request.",
                requestId = requestId,
                retryAfterSeconds = retryAfterSeconds,
            )
        }
        return envelope
    }
}

internal fun interface CheckoutTransport {
    suspend fun post(
        path: String,
        body: Map<String, Any>,
        idempotencyKey: String?,
        headers: Map<String, String>,
    ): CheckoutHttpResponse
}

private class HttpCheckoutTransport(baseUrl: String) : CheckoutTransport {
    private val baseUrl = baseUrl.trimEnd('/')

    override suspend fun post(
        path: String,
        body: Map<String, Any>,
        idempotencyKey: String?,
        headers: Map<String, String>,
    ): CheckoutHttpResponse = withContext(Dispatchers.IO) {
        val connection = try {
            (URI.create("$baseUrl/${path.trimStart('/')}").toURL().openConnection()
                as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "inttegro-sdk-android/0.5.1")
                idempotencyKey?.let { setRequestProperty("Idempotency-Key", it) }
                headers.forEach { (name, value) -> setRequestProperty(name, value) }
            }
        } catch (_: Exception) {
            throw PaymentSheetException(
                code = "checkout_unavailable",
                message = "The checkout could not be loaded.",
            )
        }

        try {
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(JSONObject(body).toString())
            }
            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            CheckoutHttpResponse(
                statusCode = statusCode,
                body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty(),
                requestId = connection.getHeaderField("x-request-id"),
                retryAfterSeconds = connection.getHeaderField("Retry-After")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in 0..300 },
            )
        } catch (error: PaymentSheetException) {
            throw error
        } catch (_: Exception) {
            throw PaymentSheetException(
                code = "checkout_unavailable",
                message = "The checkout could not be loaded.",
            )
        } finally {
            connection.disconnect()
        }
    }
}

private fun JSONObject.toPaymentSheetSession(requiresSelection: Boolean = true): PaymentSheetSession {
    val payment = optJSONObject("payment")
    val amount = payment?.optJSONObject("amount")
        ?: optJSONObject("line_item_group")?.optJSONObject("total")
        ?: throw PaymentSheetException(
            code = "invalid_checkout_response",
            message = "The checkout does not include a payable amount.",
        )
    val attachedMethod = payment?.optJSONObject("payment_method")
    // The map governs both saved and new methods. Legacy arrays listed new methods only.
    val options = CheckoutMethods(payment?.opt("payment_method_types"))
    val total = PaymentSheetSession.Money(amount.getLong("value"), amount.getString("currency"))
    val quote = payment?.reviewableQuote(total)?.takeIf {
        val invoice = optJSONObject("line_item_group")?.optJSONObject("total") ?: amount
        options.enabled("mobile_money") && invoice.optLong("value") == total.value &&
            invoice.optString("currency").equals(total.currency, true)
    }
    val needsQuote = !total.currency.equals("GHS", true) && quote == null &&
        (options.enabled("mobile_money") || (options.legacy && attachedMethod?.optString("type") == "mobile_money"))
    val saved = attachedMethod?.takeIf {
        !it.optBoolean("historical") && it.optBoolean("active", true) &&
            (options.legacy || options.enabled(it.optString("type")))
    }?.let {
        val type = it.getString("type")
        if (type == "mobile_money" || !options.enabled(type)) it.toPaymentSheetMethod()
        else options.saved(it, type)
    }
    val methods = options.choices(saved, !needsQuote)
    if (requiresSelection && methods.isEmpty()) {
        if (needsQuote) {
            throw PaymentSheetException(
                code = "unsupported_payment_method",
                message = "A current GHS quote is unavailable. Refresh checkout and try again.",
            )
        }
        if (payment?.optBoolean("method_lookup_failed") == true) {
            throw PaymentSheetException(
                code = "checkout_unavailable",
                message = "Payment methods could not be loaded. Please try again.",
            )
        }
        throw PaymentSheetException(
            code = if (attachedMethod == null) {
                "payment_method_required"
            } else {
                "unsupported_payment_method"
            },
            message = if (attachedMethod == null) {
                "This checkout does not have an available payment method."
            } else {
                "This SDK version does not support the attached payment method."
            },
        )
    }
    val beneficiary = optJSONObject("invoice")?.optJSONObject("beneficiary")
    val displayName = beneficiary?.stringOrNull("name")
        ?: beneficiary?.stringOrNull("alias")
        ?: "Inttegro checkout"
    val expiry = sequenceOf(
        stringOrNull("expires_at"),
        stringOrNull("payment_due_at"),
        payment?.stringOrNull("due_at"),
    ).filterNotNull().mapNotNull { runCatching { Instant.parse(it) }.getOrNull() }.firstOrNull()
        ?: Instant.MAX
    val lineItems = optJSONObject("line_item_group")
        ?.optJSONArray("line_items")
        ?.let { items ->
            (0 until items.length()).mapNotNull { index ->
                items.optJSONObject(index)?.toPaymentSheetLineItem()
            }
        }.orEmpty()
        .map { item ->
            item.copy(
                amountSelection = item.amountSelection?.copy(
                    orderId = getString("id"),
                    merchantName = displayName,
                    expiresAt = expiry,
                ),
            )
        }

    return PaymentSheetSession(
        id = getString("id"),
        merchant = PaymentSheetSession.Merchant(
            displayName = displayName,
            supportText = beneficiary?.stringOrNull("invoice_support_line"),
        ),
        amount = PaymentSheetSession.Money(
            value = amount.getLong("value"),
            currency = amount.getString("currency"),
        ),
        paymentMethods = methods,
        mobileMoneyQuote = quote,
        expiresAt = expiry,
        lineItems = lineItems,
        documents = paymentSheetDocuments(),
    )
}

private fun JSONObject.toPaymentSheetPurchaseIntent(): PaymentSheetPurchaseIntent {
    val primaryProduct = optJSONObject("product") ?: throw PaymentSheetException(
        code = "invalid_checkout_response",
        message = "The Purchase Intent does not include a product.",
    )
    val primaryPrice = optJSONObject("price") ?: throw PaymentSheetException(
        code = "invalid_checkout_response",
        message = "The Purchase Intent does not include a price.",
    )
    val merchant = optJSONObject("merchant")
    val merchantName = merchant?.stringOrNull("app_name") ?: "Inttegro merchant"
    val purchaseIntentId = getString("id")
    val primary = primaryProduct.toPaymentSheetPurchaseProduct(
        purchaseIntentId = purchaseIntentId,
        merchantName = merchantName,
        price = primaryPrice,
    )
    val variantSet = optJSONObject("variant_set")
    val variants = variantSet?.optJSONArray("variants")?.let { values ->
        (0 until values.length()).mapNotNull { index ->
            val variant = values.optJSONObject(index) ?: return@mapNotNull null
            if (!variant.optBoolean("active", false)) return@mapNotNull null
            val product = variant.optJSONObject("product") ?: return@mapNotNull null
            val price = variant.optJSONObject("price") ?: return@mapNotNull null
            product.toPaymentSheetPurchaseProduct(
                purchaseIntentId = purchaseIntentId,
                merchantName = merchantName,
                price = price,
                variantValues = variant.optJSONObject("variant_values").stringMap(),
            ) to variant.optInt("position", Int.MAX_VALUE)
        }.sortedBy { it.second }.map { it.first }
    }.orEmpty()
    val products = variants.ifEmpty { listOf(primary) }
    val quantity = getJSONObject("quantity")
    val requestedDefaultId = variantSet?.stringOrNull("default_product_id")
        ?: primaryProduct.getString("id")
    return PaymentSheetPurchaseIntent(
        id = purchaseIntentId,
        merchantName = merchantName,
        products = products,
        defaultProductId = requestedDefaultId.takeIf { id -> products.any { it.id == id } }
            ?: products.first().id,
        variantAxes = variantSet?.optJSONArray("variant_axes")?.let { values ->
            (0 until values.length()).mapNotNull { index ->
                values.optJSONObject(index)?.let { axis ->
                    PaymentSheetPurchaseIntent.VariantAxis(
                        key = axis.stringOrNull("key") ?: return@let null,
                        label = axis.stringOrNull("label") ?: return@let null,
                    ) to axis.optInt("position", Int.MAX_VALUE)
                }
            }.sortedBy { it.second }.map { it.first }
        }.orEmpty(),
        minimumQuantity = quantity.optInt("min", 1).coerceAtLeast(1),
        maximumQuantity = quantity.takeIf { it.has("max") && !it.isNull("max") }
            ?.getInt("max"),
        expiresAt = instantOrNull("expires_at"),
    )
}

private fun JSONObject.toPaymentSheetPurchaseProduct(
    purchaseIntentId: String,
    merchantName: String,
    price: JSONObject,
    variantValues: Map<String, String> = emptyMap(),
): PaymentSheetPurchaseIntent.Product {
    val productName = getString("name")
    val policy = price.optJSONObject("customer_selected_amount")
    val amountSelection = policy?.let {
        PaymentSheetAmountSelection(
            purchaseIntentId = purchaseIntentId,
            merchantName = merchantName,
            productName = productName,
            productAbout = stringOrNull("about") ?: stringOrNull("description"),
            currency = it.getString("currency").uppercase(),
            minimum = it.getLong("minimum"),
            maximum = it.takeIf { value -> value.has("maximum") && !value.isNull("maximum") }
                ?.getLong("maximum"),
            suggestions = it.paymentSheetSuggestions(),
        )
    }
    val fixedAmount = price.optJSONObject("nominal")?.let {
        PaymentSheetSession.Money(
            value = it.getLong("value"),
            currency = it.getString("currency"),
        )
    }
    if (fixedAmount == null && amountSelection == null) throw PaymentSheetException(
        code = "invalid_checkout_response",
        message = "The Purchase Intent includes an unsupported price.",
    )
    return PaymentSheetPurchaseIntent.Product(
        id = getString("id"),
        name = productName,
        about = stringOrNull("about") ?: stringOrNull("description"),
        variantValues = variantValues,
        fixedAmount = fixedAmount,
        amountSelection = amountSelection,
    )
}

private fun JSONObject?.stringMap(): Map<String, String> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        stringOrNull(key)?.let { key to it }
    }.toMap()
}

private fun JSONObject.paymentSheetSuggestions(): List<PaymentSheetAmountSelection.Suggestion> =
    optJSONArray("suggested_amounts")?.let { values ->
        (0 until values.length()).mapNotNull { index ->
            values.optJSONObject(index)?.let { suggestion ->
                PaymentSheetAmountSelection.Suggestion(
                    id = suggestion.stringOrNull("id") ?: return@let null,
                    value = suggestion.optLong("value"),
                    recommended = suggestion.optBoolean("recommended", false),
                )
            }
        }
    }.orEmpty()

private fun JSONObject.toPaymentSheetLineItem(): PaymentSheetSession.LineItem? = when (
    stringOrNull("type")
) {
    "product" -> optJSONObject("product")?.let { product ->
        val price = product.optJSONObject("price") ?: return@let null
        val quantity = product.optInt("quantity", 1)
        val selectedAmount = if (price.stringOrNull("type") == "customer_selected_amount") {
            price.optJSONObject("selected_amount")
        } else {
            price.optJSONObject("fixed_amount")
        } ?: return@let null
        val lineItemId = product.stringOrNull("id") ?: return@let null
        val amountSelection = price.optJSONObject("customer_selected_amount")?.let { policy ->
            PaymentSheetAmountSelection(
                lineItemId = lineItemId,
                merchantName = "Inttegro merchant",
                productName = product.stringOrNull("name") ?: return@let null,
                productAbout = product.stringOrNull("about"),
                currency = policy.getString("currency").uppercase(),
                minimum = policy.getLong("minimum"),
                maximum = policy.takeIf { it.has("maximum") && !it.isNull("maximum") }
                    ?.getLong("maximum"),
                suggestions = policy.paymentSheetSuggestions(),
            )
        }
        PaymentSheetSession.LineItem(
            id = lineItemId,
            name = product.stringOrNull("name") ?: return@let null,
            quantity = quantity,
            total = PaymentSheetSession.Money(
                value = selectedAmount.getLong("value") * quantity,
                currency = selectedAmount.getString("currency"),
            ),
            amountSelection = amountSelection,
        )
    }
    "fee" -> optJSONObject("fee")?.let { fee ->
        val amount = fee.optJSONObject("amount") ?: return@let null
        PaymentSheetSession.LineItem(
            id = fee.stringOrNull("id") ?: return@let null,
            name = fee.stringOrNull("label") ?: return@let null,
            total = PaymentSheetSession.Money(
                value = amount.getLong("value"),
                currency = amount.getString("currency"),
            ),
        )
    }
    "shipping" -> optJSONObject("shipping")?.let { shipping ->
        val amount = shipping.optJSONObject("fee") ?: return@let null
        PaymentSheetSession.LineItem(
            id = shipping.stringOrNull("id") ?: return@let null,
            name = shipping.stringOrNull("label") ?: "Shipping",
            total = PaymentSheetSession.Money(
                value = amount.getLong("value"),
                currency = amount.getString("currency"),
            ),
        )
    }
    else -> null
}

private fun JSONObject.paymentSheetDocuments(): PaymentSheetSession.Documents {
    val invoiceFormat = optJSONObject("invoice")?.optJSONObject("format")
    val receiptFormat = optJSONObject("payment")
        ?.optJSONObject("receipt")
        ?.optJSONObject("format")
    return PaymentSheetSession.Documents(
        invoiceUrl = invoiceFormat?.documentUrl("pdf"),
        receiptUrl = receiptFormat?.documentUrl("pdf"),
    )
}

private fun JSONObject.documentUrl(name: String): String? = optJSONObject(name)
    ?.stringOrNull("url")
    ?.takeIf { value ->
        runCatching { URI.create(value) }.getOrNull()?.let { url ->
            url.scheme.equals("https", ignoreCase = true) && !url.host.isNullOrEmpty()
        } == true
    }

private fun JSONObject.confirmationChallenge(): PaymentSheetConfirmationChallenge? {
    val payment = optJSONObject("payment") ?: return null
    val action = payment.optJSONObject("next_action") ?: return null
    return when (action.stringOrNull("type")) {
        "confirm_payment" -> {
            val confirmation = action.optJSONObject("confirm_payment")
            val request = confirmation?.optJSONObject("request")
            PaymentSheetConfirmationChallenge(
                paymentId = payment.stringOrNull("id"),
                confirmationId = request?.stringOrNull("id"),
                recipient = request?.stringOrNull("recipient")?.maskedRecipient(),
                sentVia = request?.stringOrNull("sent_via"),
                tokenSize = request?.optInt("token_size")?.takeIf { it > 0 } ?: 6,
                expiresAt = confirmation?.instantOrNull("expires_at"),
            )
        }
        "request_confirmation" -> {
            val confirmation = action.optJSONObject("request_confirmation")
            val request = confirmation?.optJSONObject("last_request")
            PaymentSheetConfirmationChallenge(
                paymentId = payment.stringOrNull("id"),
                confirmationId = request?.stringOrNull("id"),
                recipient = request?.stringOrNull("recipient")?.maskedRecipient(),
                sentVia = request?.stringOrNull("sent_via"),
                tokenSize = request?.optInt("token_size")?.takeIf { it > 0 } ?: 6,
                requestAfter = confirmation?.instantOrNull("after"),
                requiresNewCode = true,
            )
        }
        else -> null
    }
}

private fun JSONObject.externalAction(): PaymentSheetExternalAction? {
    val action = optJSONObject("payment")?.optJSONObject("next_action") ?: return null
    return when (action.stringOrNull("type")) {
        "redirect" -> {
            val redirect = action.optJSONObject("redirect")
            val url = redirect?.stringOrNull("redirect_url") ?: throw PaymentSheetException(
                code = "invalid_redirect_url",
                message = "Inttegro returned an invalid payment-provider URL.",
            )
            val validURL = runCatching { URI.create(url) }.getOrNull()
            if (validURL?.scheme?.lowercase() != "https" || validURL.host.isNullOrEmpty()) {
                throw PaymentSheetException(
                    code = "invalid_redirect_url",
                    message = "Inttegro returned an invalid payment-provider URL.",
                )
            }
            PaymentSheetExternalAction.Redirect(
                url = url,
                expiresAt = redirect.instantOrNull("valid_until"),
            )
        }
        "authorize_payment", "authorize" -> {
            val authorize = action.optJSONObject("authorize")
            PaymentSheetExternalAction.Authorize(
                scheme = authorize?.stringOrNull("scheme"),
                expiresAt = authorize?.instantOrNull("expires_at"),
            )
        }
        else -> null
    }
}

private fun JSONObject.toPaymentSheetMethod(): PaymentSheetSession.PaymentMethod {
    val id = getString("id")
    return when (getString("type")) {
        "mobile_money" -> {
            val mobileMoney = optJSONObject("mobile_money")
            val network = mobileMoney?.stringOrNull("network")
            val label = network?.let { "${it.networkDisplayName()} Mobile Money" }
                ?: "Mobile money"
            val last4 = mobileMoney?.stringOrNull("last4")
                ?: mobileMoney?.stringOrNull("account_number")?.takeLast(4)
            PaymentSheetSession.PaymentMethod(
                id = id,
                kind = PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY,
                label = label,
                detail = last4?.let { "Account ending in $it" },
            )
        }
        else -> throw PaymentSheetException(
            code = "unsupported_payment_method",
            message = "This SDK version does not support the attached payment method.",
        )
    }
}

private fun JSONObject.toPaymentSheetException(
    fallbackCode: String,
    fallbackMessage: String,
): PaymentSheetException = PaymentSheetException(
    code = stringOrNull("code") ?: fallbackCode,
    message = stringOrNull("message") ?: stringOrNull("detail") ?: fallbackMessage,
)

private fun PaymentSheetException.withMetadata(
    response: CheckoutHttpResponse,
): PaymentSheetException = if (
    requestId == response.requestId && retryAfterSeconds == response.retryAfterSeconds
) {
    this
} else {
    PaymentSheetException(
        code = code,
        message = message,
        requestId = requestId ?: response.requestId,
        retryAfterSeconds = retryAfterSeconds ?: response.retryAfterSeconds,
    )
}

private fun JSONObject.stringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf(String::isNotEmpty) else null

private fun JSONObject.instantOrNull(name: String): Instant? =
    stringOrNull(name)?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun org.json.JSONArray.containsString(value: String): Boolean =
    (0 until length()).any { optString(it) == value }

private fun MutableMap<String, Any>.putIfPresent(key: String, value: String?) {
    if (!value.isNullOrEmpty()) put(key, value)
}

private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

private fun String.networkDisplayName(): String = when (lowercase()) {
    "mtn" -> "MTN"
    "airteltigo" -> "AirtelTigo"
    else -> replace('_', ' ').replaceFirstChar(Char::uppercase)
}

private fun String.maskedRecipient(): String {
    val at = indexOf('@')
    if (at >= 0) return "••••${substring(at)}"
    val digits = filter(Char::isDigit)
    return if (digits.isEmpty()) "your payment method" else "••• ••• ${digits.takeLast(4)}"
}
