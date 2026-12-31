package com.inttegro.payments

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.json.JSONObject

class CheckoutPaymentSheetAdapterTest {
    @Test
    fun loadsThenPaysFixedPricePurchaseIntent() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "purchase_intent": {
                        "id": "sale_fixed",
                        "merchant": {"app_name": "Field & Form"},
                        "quantity": {"min": 1, "max": 4},
                        "product": {"id": "prod_fixed", "name": "Woven basket"},
                        "price": {
                          "type": "fixed_amount",
                          "nominal": {"value": 1250, "currency": "ghs"}
                        }
                      }
                    }
                """.trimIndent(),
                "checkout/pay" to paidCheckout(),
            ),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val configuration = PaymentSheetConfiguration(purchaseIntentId = "sale_fixed")

        val intent = adapter.retrievePurchaseIntent(configuration)

        assertEquals(1_250L, intent.products.first().fixedAmount?.value)
        assertEquals(4, intent.maximumQuantity)
        assertEquals(
            mapOf(
                "purchase_intent_id" to "sale_fixed",
                "request_meta" to mapOf(
                    "response" to mapOf(
                        "projection" to mapOf(
                            "product" to mapOf("omit" to listOf("media")),
                        ),
                    ),
                ),
            ),
            transport.lastBody,
        )
        assertNull(transport.lastIdempotencyKey)

        val result = adapter.payPurchaseIntent(
            configuration,
            intent,
            PaymentSheetPurchaseSelection(
                productId = "prod_fixed",
                quantity = 2,
                customer = PaymentSheetPurchaseSelection.Customer(
                    name = "Ama Mensah",
                    emailAddress = "ama@example.com",
                ),
            ),
            mobileMoneySelection(),
        )

        assertEquals("or_test", result.session.id)
        assertEquals(PaymentSheetPaymentOutcome.Completed(), result.outcome)
        val body = requireNotNull(transport.lastBody)
        assertEquals("sale_fixed", body["purchase_intent_id"])
        assertEquals("prod_fixed", body["variant_product_id"])
        assertEquals(2, body["quantity"])
        assertEquals(
            mapOf("name" to "Ama Mensah", "email_address" to "ama@example.com"),
            body["customer_data"],
        )
        assertNotNull(body["payment_method_data"])
        assertNotNull(transport.lastIdempotencyKey)
    }

    @Test
    fun mapsAndPaysCustomerSelectedAmount() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "purchase_intent": {
                        "id": "sale_test",
                        "merchant": {"app_name": "Field & Form"},
                        "quantity": {"min": 1},
                        "product": {"id": "prod_test", "name": "Community garden"},
                        "price": {
                          "id": "pr_test",
                          "type": "customer_selected_amount",
                          "customer_selected_amount": {
                            "currency": "ghs",
                            "minimum": 500,
                            "maximum": 5000,
                            "suggested_amounts": [
                              {"id": "recommended", "value": 1000, "recommended": true}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent(),
                "checkout/pay" to paidCheckout(),
            ),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val configuration = PaymentSheetConfiguration(purchaseIntentId = "sale_test")

        val intent = adapter.retrievePurchaseIntent(configuration)
        val product = intent.products.single()
        val selection = requireNotNull(product.amountSelection)
        val result = adapter.payPurchaseIntent(
            configuration,
            intent,
            PaymentSheetPurchaseSelection(
                productId = product.id,
                quantity = 1,
                selectedAmount = PaymentSheetSession.Money(1_250, "GHS"),
                customer = PaymentSheetPurchaseSelection.Customer(
                    name = "Ama Mensah",
                    phoneNumber = "0244000042",
                ),
            ),
            mobileMoneySelection(),
        )

        assertEquals("sale_test", selection.purchaseIntentId)
        assertEquals(500L, selection.minimum)
        assertEquals(1_000L, selection.suggestions.single().value)
        assertEquals("or_test", result.session.id)
        val body = requireNotNull(transport.lastBody)
        assertEquals(mapOf("currency" to "ghs", "value" to 1_250L), body["selected_amount"])
        assertEquals(
            mapOf("name" to "Ama Mensah", "phone_number" to "0244000042"),
            body["customer_data"],
        )
        assertNotNull(transport.lastIdempotencyKey)
    }

    @Test
    fun returnsTheCreatedOrderWhenPurchaseIntentPaymentFails() = runBlocking {
        val transport = SequencedCheckoutTransport(
            mutableListOf(
                CheckoutHttpResponse(
                    statusCode = 402,
                    requestId = "req_failed_payment",
                    body = """
                        {
                          "order": {
                            "id": "or_retry",
                            "status": "requires_payment",
                            "expires_at": "2030-01-02T03:04:05Z",
                            "payment": {
                              "status": "failed",
                              "amount": {"value": 1250, "currency": "ghs"},
                              "payment_method_types": ["mobile_money"]
                            },
                            "invoice": {"beneficiary": {"name": "Field & Form"}}
                          },
                          "error": {
                            "code": "payment_failed",
                            "message": "The payment could not be completed."
                          }
                        }
                    """.trimIndent(),
                ),
            ),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val intent = PaymentSheetPurchaseIntent(
            id = "sale_fixed",
            merchantName = "Field & Form",
            products = listOf(
                PaymentSheetPurchaseIntent.Product(
                    id = "prod_fixed",
                    name = "Woven basket",
                    fixedAmount = PaymentSheetSession.Money(1_250, "ghs"),
                ),
            ),
            defaultProductId = "prod_fixed",
        )

        val result = adapter.payPurchaseIntent(
            PaymentSheetConfiguration(purchaseIntentId = "sale_fixed"),
            intent,
            PaymentSheetPurchaseSelection(
                productId = "prod_fixed",
                quantity = 1,
                customer = PaymentSheetPurchaseSelection.Customer(name = "Ama Mensah"),
            ),
            mobileMoneySelection(),
        )

        assertEquals("or_retry", result.session.id)
        assertNull(result.outcome)
        assertEquals("payment_failed", result.failure?.code)
        assertEquals("req_failed_payment", result.failure?.requestId)
    }

    @Test
    fun updatesSelectedAmountOnTheExistingOrder() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/select_amount" to checkoutWithAttachedMethod()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val configuration = PaymentSheetConfiguration(orderId = "or_test")

        adapter.updateAmount(
            configuration,
            "or_test",
            "li_customer_selected",
            PaymentSheetSession.Money(2_500, "GHS"),
        )

        assertEquals(
            mapOf(
                "order_id" to "or_test",
                "line_items" to listOf(
                    mapOf(
                        "id" to "li_customer_selected",
                        "selected_amount" to mapOf("currency" to "ghs", "value" to 2_500L),
                    ),
                ),
            ),
            transport.lastBody,
        )
        assertNotNull(transport.lastIdempotencyKey)
    }

    @Test
    fun mapsEditableAmountPolicyFromOrderLookup() = runBlocking {
        val response = JSONObject(checkoutWithAttachedMethod()).apply {
            getJSONObject("order").put(
                "line_item_group",
                JSONObject(
                    """
                    {
                      "line_items": [{
                        "type": "product",
                        "product": {
                          "id": "li_customer_selected",
                          "product_id": "prod_test",
                          "name": "Community garden",
                          "quantity": 1,
                          "price": {
                            "id": "pr_test",
                            "type": "customer_selected_amount",
                            "selected_amount": {"currency": "ghs", "value": 12500},
                            "customer_selected_amount": {
                              "currency": "ghs",
                              "minimum": 500,
                              "maximum": 5000
                            }
                          }
                        }
                      }],
                      "total": {"currency": "ghs", "value": 12500}
                    }
                    """.trimIndent(),
                ),
            )
        }.toString()
        val adapter = CheckoutPaymentSheetAdapter(
            StubCheckoutTransport(responses = mapOf("checkout/lookup" to response)),
        )

        val checkout = adapter.retrieve(PaymentSheetConfiguration(orderId = "or_test"))

        val selection = checkout.lineItems.single().amountSelection
        assertEquals("or_test", selection?.orderId)
        assertEquals("li_customer_selected", selection?.lineItemId)
        assertNull(selection?.purchaseIntentId)
        assertEquals(500L, selection?.minimum)
    }

    @Test
    fun mapsPublicCheckoutWithoutCustomerDetails() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/lookup" to checkoutWithAttachedMethod()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)

        val checkout = adapter.retrieve(PaymentSheetConfiguration("or_test"))

        assertEquals("or_test", checkout.id)
        assertEquals("Field & Form", checkout.merchant.displayName)
        assertEquals(PaymentSheetSession.Money(12_500, "ghs"), checkout.amount)
        assertEquals(
            PaymentSheetSession.PaymentMethod(
                id = "pm_test",
                kind = PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY,
                label = "MTN Mobile Money",
                detail = "Account ending in 0042",
            ),
            checkout.paymentMethods.single(),
        )
        assertEquals(mapOf("order_id" to "or_test", "include_native_payment_methods" to true), transport.lastBody)
        assertNull(transport.lastIdempotencyKey)
    }

    @Test
    fun mapsLineItemsAndDocumentLinks() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "expires_at": "2030-01-02T03:04:05Z",
                        "line_item_group": {
                          "line_items": [
                            {
                              "type": "product",
                              "product": {
                                "id": "li_product",
                                "name": "Woven basket",
                                "price": {
                                  "type": "fixed_amount",
                                  "fixed_amount": {"value": 5000, "currency": "GHS"}
                                },
                                "quantity": 2
                              }
                            },
                            {
                              "type": "shipping",
                              "shipping": {
                                "id": "li_shipping",
                                "label": "Delivery",
                                "fee": {"value": 2500, "currency": "GHS"}
                              }
                            }
                          ],
                          "total": {"value": 12500, "currency": "GHS"}
                        },
                        "payment": {
                          "status": "initiated",
                          "amount": {"value": 12500, "currency": "GHS"},
                          "payment_method_types": ["mobile_money"]
                        },
                        "invoice": {
                          "format": {
                            "pdf": {"url": "https://pages.inttegro.com/invoices/or_test/pdf"}
                          },
                          "beneficiary": {"name": "Field & Form"}
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val session = CheckoutPaymentSheetAdapter(transport).retrieve(
            PaymentSheetConfiguration("or_test"),
        )

        assertEquals(
            listOf(
                PaymentSheetSession.LineItem(
                    id = "li_product",
                    name = "Woven basket",
                    quantity = 2,
                    total = PaymentSheetSession.Money(10_000, "GHS"),
                ),
                PaymentSheetSession.LineItem(
                    id = "li_shipping",
                    name = "Delivery",
                    total = PaymentSheetSession.Money(2_500, "GHS"),
                ),
            ),
            session.lineItems,
        )
        assertEquals(
            "https://pages.inttegro.com/invoices/or_test/pdf",
            session.documents.invoiceUrl,
        )
        assertNull(session.documents.receiptUrl)
    }

    @Test
    fun returnsPaidDocumentLinksWithCompletion() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/pay" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "paid",
                        "payment": {
                          "id": "py_test",
                          "status": "paid",
                          "receipt": {
                            "format": {
                              "pdf": {"url": "https://pages.inttegro.com/invoices/or_test/receipt"}
                            }
                          }
                        },
                        "invoice": {
                          "format": {
                            "pdf": {"url": "https://pages.inttegro.com/invoices/or_test/pdf"}
                          }
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )
        val method = method()

        val outcome = CheckoutPaymentSheetAdapter(transport).pay(
            PaymentSheetConfiguration("or_test"),
            session(method),
            PaymentSheetPaymentSelection.Saved(method),
        )

        assertEquals(
            PaymentSheetPaymentOutcome.Completed(
                documents = PaymentSheetSession.Documents(
                    invoiceUrl = "https://pages.inttegro.com/invoices/or_test/pdf",
                    receiptUrl = "https://pages.inttegro.com/invoices/or_test/receipt",
                ),
            ),
            outcome,
        )
    }

    @Test
    fun rejectsAttachedCardMethodUntilCardPaymentsAreSupported() {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "expires_at": "2030-01-02T03:04:05Z",
                        "payment": {
                          "id": "py_test",
                          "status": "initiated",
                          "amount": {"value": 12500, "currency": "GHS"},
                          "payment_method_types": ["mobile_money"],
                          "payment_method": {
                            "id": "pm_card",
                            "type": "card",
                            "card": {"brand": "visa"}
                          }
                        },
                        "invoice": {"beneficiary": {"name": "Field & Form"}}
                      }
                    }
                """.trimIndent(),
            ),
        )

        val error = assertThrows(PaymentSheetException::class.java) {
            runBlocking {
                CheckoutPaymentSheetAdapter(transport).retrieve(
                    PaymentSheetConfiguration("or_test"),
                )
            }
        }

        assertEquals("unsupported_payment_method", error.code)
    }

    @Test
    fun sharedMethodEligibilityForSavedAndNewMethods() {
        fun lookup(rules: String, failed: Boolean = false, currency: String = "GHS"): PaymentSheetSession = runBlocking {
            val transport = StubCheckoutTransport(
                responses = mapOf(
                    "checkout/lookup" to """
                        {"order":{"id":"or_test","status":"requires_payment","payment":{
                          "amount":{"value":12500,"currency":"$currency"},
                          "payment_method_types":$rules,
                          "method_lookup_failed":$failed,
                          "payment_method":{"id":"pm_test","type":"mobile_money"}
                        }}}
                    """.trimIndent(),
                ),
            )
            CheckoutPaymentSheetAdapter(transport).retrieve(PaymentSheetConfiguration("or_test"))
        }

        val session = lookup(
            """{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"},"preferred":true},"mobile_money":{"enabled":true,"rank":2,"local":true}}""",
        )
        assertEquals(listOf("pm_test", "stripe_card", "new_mobile_money"), session.paymentMethods.map { it.id })
        assertEquals(listOf(false, false, true), session.paymentMethods.map { it.isAdditional })
        assertNull(session.defaultMethodId)
        val card = lookup("""{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"}}}""")
        assertEquals("acct_merchant", card.paymentMethods.single().stripe?.accountId)
        val quoteRequired = assertThrows(PaymentSheetException::class.java) {
            lookup("""{"mobile_money":{"enabled":true}}""", currency = "EUR")
        }
        assertEquals("unsupported_payment_method", quoteRequired.code)
        for (rules in listOf("{}", """{"mobile_money":{"enabled":false}}""")) {
            val error = assertThrows(PaymentSheetException::class.java) { lookup(rules) }
            assertEquals("unsupported_payment_method", error.code)
        }
        val error = assertThrows(PaymentSheetException::class.java) { lookup("{}", failed = true) }
        assertEquals("checkout_unavailable", error.code)
    }

    @Test
    fun mapsNewMobileMoneyOptionWithoutAttachedMethod() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "initiated",
                          "amount": {"value": 12500, "currency": "GHS"},
                          "payment_method_types": ["mobile_money"]
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val checkout = CheckoutPaymentSheetAdapter(transport).retrieve(
            PaymentSheetConfiguration("or_test"),
        )

        assertEquals(
            PaymentSheetSession.PaymentMethod.Source.NEW,
            checkout.paymentMethods.single().source,
        )
    }

    @Test
    fun paysWithAttachedMethodAndStableIdempotencyKey() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/pay" to paidCheckout()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val method = method()

        val result = adapter.pay(
            configuration = PaymentSheetConfiguration("or_test"),
            session = session(method),
            selection = PaymentSheetPaymentSelection.Saved(method),
        )
        adapter.pay(
            configuration = PaymentSheetConfiguration("or_test"),
            session = session(method),
            selection = PaymentSheetPaymentSelection.Saved(method),
        )

        assertEquals(PaymentSheetPaymentOutcome.Completed(), result)
        assertEquals(
            mapOf("order_id" to "or_test", "payment_method_id" to "pm_test"),
            transport.lastBody,
        )
        assertNotNull(transport.lastIdempotencyKey)
        assertEquals(2, transport.idempotencyKeys.size)
        assertEquals(transport.idempotencyKeys[0], transport.idempotencyKeys[1])
    }

    @Test
    fun savesNewMobileMoneyWithoutSendingShipping() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/pay" to paidCheckout()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val selection = PaymentSheetPaymentSelection.MobileMoney(
            PaymentSheetMobileMoneyInput(
                network = PaymentSheetMobileMoneyInput.Network.MTN,
                accountNumber = "+233244000042",
                billingDetails = PaymentSheetMobileMoneyInput.BillingDetails(
                    name = "A Payer",
                    phoneNumber = "+353850000042",
                    address = PaymentSheetMobileMoneyInput.BillingDetails.Address(
                        line1 = "1 Main Street",
                        city = "Dublin",
                        country = "IE",
                    ),
                ),
                savePaymentMethod = true,
            ),
        )

        val result = adapter.pay(
            PaymentSheetConfiguration("or_test"),
            session(),
            selection,
        )

        assertEquals(PaymentSheetPaymentOutcome.Completed(), result)
        val body = requireNotNull(transport.lastBody)
        assertEquals(true, body["save_payment_method"])
        assertFalse(body.containsKey("shipping"))
        val paymentMethodData = body["payment_method_data"] as Map<*, *>
        assertEquals("mobile_money", paymentMethodData["type"])
        val mobileMoney = paymentMethodData["mobile_money"] as Map<*, *>
        assertEquals("mtn", mobileMoney["network"])
        assertEquals("+233244000042", mobileMoney["account_number"])
        val billing = paymentMethodData["billing_details"] as Map<*, *>
        assertEquals("A Payer", billing["name"])
        val address = billing["address"] as Map<*, *>
        assertEquals("IE", address["country"])
    }

    @Test
    fun returnsMaskedNativeConfirmationChallenge() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/pay" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "requires_action",
                          "amount": {"value": 12500, "currency": "GHS"},
                          "next_action": {
                            "type": "confirm_payment",
                            "confirm_payment": {
                              "expires_at": "2030-01-02T03:04:05Z",
                              "request": {
                                "id": "sc_test",
                                "recipient": "+233244000042",
                                "sent_via": "sms",
                                "token_size": 6
                              }
                            }
                          }
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )
        val method = method()

        val outcome = CheckoutPaymentSheetAdapter(transport).pay(
            PaymentSheetConfiguration("or_test"),
            session(method),
            PaymentSheetPaymentSelection.Saved(method),
        ) as PaymentSheetPaymentOutcome.RequiresConfirmation

        assertEquals("py_test", outcome.challenge.paymentId)
        assertEquals("sc_test", outcome.challenge.confirmationId)
        assertEquals("••• ••• 0042", outcome.challenge.recipient)
        assertEquals("sms", outcome.challenge.sentVia)
        assertEquals(6, outcome.challenge.tokenSize)
    }

    @Test
    fun requestsANewConfirmationCode() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/request_confirmation" to confirmationCheckout()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)

        val outcome = adapter.requestConfirmation(
            PaymentSheetConfiguration("or_test"),
            session(),
            PaymentSheetConfirmationChallenge(
                confirmationId = "sc_previous",
                requiresNewCode = true,
            ),
        ) as PaymentSheetPaymentOutcome.RequiresConfirmation

        assertEquals("sc_test", outcome.challenge.confirmationId)
        assertEquals(mapOf("order_id" to "or_test"), transport.lastBody)
        assertNotNull(transport.lastIdempotencyKey)
    }

    @Test
    fun confirmsPaymentWithChallengeIdentifiers() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/confirm_payment" to paidCheckout()),
        )
        val adapter = CheckoutPaymentSheetAdapter(transport)

        val outcome = adapter.confirmPayment(
            PaymentSheetConfiguration("or_test"),
            session(),
            PaymentSheetConfirmationChallenge(
                paymentId = "py_test",
                confirmationId = "sc_test",
            ),
            "123456",
        )

        assertEquals(PaymentSheetPaymentOutcome.Completed(), outcome)
        assertEquals(
            mapOf(
                "order_id" to "or_test",
                "payment_id" to "py_test",
                "confirmation_id" to "sc_test",
                "token" to "123456",
            ),
            transport.lastBody,
        )
        assertNotNull(transport.lastIdempotencyKey)
    }

    @Test
    fun returnsSecureProviderRedirect() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "requires_action",
                          "next_action": {
                            "type": "redirect",
                            "redirect": {
                              "redirect_url": "https://pay.example.test/authorize",
                              "valid_until": "2030-01-02T03:04:05Z",
                              "latest_visit": {"ip_address": "192.0.2.42"}
                            }
                          }
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val outcome = CheckoutPaymentSheetAdapter(transport).refreshPayment(
            PaymentSheetConfiguration("or_test"),
            session(),
        ) as PaymentSheetPaymentOutcome.Pending
        val redirect = outcome.action as PaymentSheetExternalAction.Redirect

        assertEquals("https://pay.example.test/authorize", redirect.url)
        assertEquals(Instant.parse("2030-01-02T03:04:05Z"), redirect.expiresAt)
        assertNull(transport.lastIdempotencyKey)
    }

    @Test
    fun returnsProviderAuthorizationWithoutBeneficiary() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "requires_action",
                          "next_action": {
                            "type": "authorize_payment",
                            "authorize": {
                              "scheme": "mobile_money",
                              "expires_at": "2030-01-02T03:04:05Z",
                              "beneficiary": "Private provider reference"
                            }
                          }
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val outcome = CheckoutPaymentSheetAdapter(transport).refreshPayment(
            PaymentSheetConfiguration("or_test"),
            session(),
        ) as PaymentSheetPaymentOutcome.Pending
        val authorize = outcome.action as PaymentSheetExternalAction.Authorize

        assertEquals("mobile_money", authorize.scheme)
        assertEquals(Instant.parse("2030-01-02T03:04:05Z"), authorize.expiresAt)
        assertNull(transport.lastIdempotencyKey)
    }

    @Test
    fun rejectsNonHttpsProviderRedirect() {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "requires_action",
                          "next_action": {
                            "type": "redirect",
                            "redirect": {
                              "redirect_url": "http://pay.example.test/authorize"
                            }
                          }
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val error = assertThrows(PaymentSheetException::class.java) {
            runBlocking {
                CheckoutPaymentSheetAdapter(transport).refreshPayment(
                    PaymentSheetConfiguration("or_test"),
                    session(),
                )
            }
        }

        assertEquals("invalid_redirect_url", error.code)
    }

    @Test
    fun refreshesPaidCheckoutWithoutIdempotencyKey() = runBlocking {
        val transport = StubCheckoutTransport(
            responses = mapOf("checkout/lookup" to paidCheckout()),
        )

        val outcome = CheckoutPaymentSheetAdapter(transport).refreshPayment(
            PaymentSheetConfiguration("or_test"),
            session(),
        )

        assertEquals(PaymentSheetPaymentOutcome.Completed(), outcome)
        assertEquals(mapOf("order_id" to "or_test"), transport.lastBody)
        assertNull(transport.lastIdempotencyKey)
    }

    @Test
    fun explainsWhenNoSupportedMethodIsAvailable() {
        val transport = StubCheckoutTransport(
            responses = mapOf(
                "checkout/lookup" to """
                    {
                      "order": {
                        "id": "or_test",
                        "status": "requires_payment",
                        "payment": {
                          "id": "py_test",
                          "status": "initiated",
                          "amount": {"value": 12500, "currency": "GHS"}
                        }
                      }
                    }
                """.trimIndent(),
            ),
        )

        val error = assertThrows(PaymentSheetException::class.java) {
            runBlocking {
                CheckoutPaymentSheetAdapter(transport).retrieve(
                    PaymentSheetConfiguration("or_test"),
                )
            }
        }

        assertEquals("payment_method_required", error.code)
    }

    @Test
    fun retriesTransientMutationOnceWithTheSameIdempotencyKey() = runBlocking {
        val transport = SequencedCheckoutTransport(
            mutableListOf(
                CheckoutHttpResponse(
                    statusCode = 503,
                    body = """{"error":{"code":"temporarily_unavailable","message":"Try again."}}""",
                    requestId = "req_first",
                    retryAfterSeconds = 2,
                ),
                CheckoutHttpResponse(
                    statusCode = 200,
                    body = paidCheckout(),
                    requestId = "req_second",
                ),
            ),
        )
        val adapter = CheckoutPaymentSheetAdapter(
            transport = transport,
            retryDelay = {},
        )
        val method = method()

        val result = adapter.pay(
            PaymentSheetConfiguration("or_test"),
            session(method),
            PaymentSheetPaymentSelection.Saved(method),
        )

        assertEquals(PaymentSheetPaymentOutcome.Completed(), result)
        assertEquals(2, transport.idempotencyKeys.size)
        assertEquals(transport.idempotencyKeys[0], transport.idempotencyKeys[1])
    }

    @Test
    fun preservesRequestMetadataAfterBoundedRetryIsExhausted() {
        val unavailable = CheckoutHttpResponse(
            statusCode = 503,
            body = """{"error":{"code":"temporarily_unavailable","message":"Try again."}}""",
            requestId = "req_retry",
            retryAfterSeconds = 30,
        )
        val transport = SequencedCheckoutTransport(mutableListOf(unavailable, unavailable))
        val adapter = CheckoutPaymentSheetAdapter(
            transport = transport,
            retryDelay = {},
        )

        val error = assertThrows(PaymentSheetException::class.java) {
            runBlocking {
                val method = method()
                adapter.pay(
                    PaymentSheetConfiguration("or_test"),
                    session(method),
                    PaymentSheetPaymentSelection.Saved(method),
                )
            }
        }

        assertEquals("temporarily_unavailable", error.code)
        assertEquals("req_retry", error.requestId)
        assertEquals(30, error.retryAfterSeconds)
    }

    private fun method() = PaymentSheetSession.PaymentMethod(
        id = "pm_test",
        kind = PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY,
        label = "MTN Mobile Money",
    )

    private fun mobileMoneySelection() = PaymentSheetPaymentSelection.MobileMoney(
        PaymentSheetMobileMoneyInput(
            network = PaymentSheetMobileMoneyInput.Network.MTN,
            accountNumber = "0244000042",
        ),
    )

    private fun session(
        method: PaymentSheetSession.PaymentMethod? = null,
    ) = PaymentSheetSession(
        id = "or_test",
        merchant = PaymentSheetSession.Merchant("Field & Form"),
        amount = PaymentSheetSession.Money(12_500, "GHS"),
        paymentMethods = listOfNotNull(method),
        expiresAt = Instant.MAX,
    )

    private fun checkoutWithAttachedMethod() = """
        {
          "order": {
            "id": "or_test",
            "status": "requires_payment",
            "expires_at": "2030-01-02T03:04:05Z",
            "customer": {
              "id": "cus_private",
              "name": "Private Customer",
              "email_address": "private@example.com"
            },
            "payment": {
              "id": "py_test",
              "status": "initiated",
              "amount": {"value": 12500, "currency": "ghs"},
              "payment_method": {
                "id": "pm_test",
                "type": "mobile_money",
                "mobile_money": {
                  "network": "mtn",
                  "account_number": "****0042",
                  "last4": "0042"
                }
              }
            },
            "invoice": {
              "beneficiary": {
                "name": "Field & Form",
                "invoice_support_line": "Questions? Contact the merchant."
              }
            }
          }
        }
    """.trimIndent()

    @Test
    fun preparesBuyOrderAndRanksDistinctTypesBeforeBrowserHandoff() = runBlocking {
        val response = """
            {"order":{"id":"or_test","status":"requires_payment","payment":{
              "amount":{"value":1000,"currency":"GHS"},
              "next_action":{"type":"execute"},
              "payment_method":{"id":"pm_1","type":"card","card":{"last4":"4242"}},
              "payment_method_types":{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"},"rank":2},
                "link":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"},"rank":3},"ideal":{"enabled":false},
                "mobile_money":{"enabled":true,"local":true,"preferred":true}}
            }}}
        """
        val transport = StubCheckoutTransport(mapOf(
            "buy/sale_test/intent" to """{"orderId":"or_test"}""", "checkout/lookup" to response,
        ))
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val configuration = PaymentSheetConfiguration(purchaseIntentId = "sale_test")
        val selection = PaymentSheetPurchaseSelection(productId = "prod_1", quantity = 2,
            selectedAmount = null, customer = PaymentSheetPurchaseSelection.Customer("Ama", null, null))
        val session = adapter.preparePurchase(configuration, selection)
        adapter.preparePurchase(configuration, selection)
        assertEquals(2, transport.idempotencyKeys.size)
        assertEquals(1, transport.idempotencyKeys.distinct().size)
        assertEquals(listOf("new_mobile_money", "pm_1", "stripe_card", "stripe_link"), session.paymentMethods.map { it.id })
        assertEquals(listOf("stripe_card", "stripe_link"), session.paymentMethods.filter { it.isAdditional }.map { it.id })
        assertEquals(listOf("pm_1"), session.pickerMethods(allowChange = false).map { it.id })
        assertEquals("•••• 4242", session.paymentMethods[1].detail)
        val oneTime = JSONObject(response)
        oneTime.getJSONObject("order").getJSONObject("payment").getJSONObject("payment_method").put("ephemeral", true)
        val retry = CheckoutPaymentSheetAdapter(StubCheckoutTransport(mapOf("checkout/lookup" to oneTime.toString())))
        val fresh = retry.retrieve(PaymentSheetConfiguration("or_test"))
        assertEquals(listOf("new_mobile_money", "stripe_card", "stripe_link"), fresh.paymentMethods.map { it.id })
        assertEquals(session.paymentMethods[1].stripe, session.paymentMethods[2].stripe)
        assertNull(adapter.stripeResult(session))
        val paid = CheckoutPaymentSheetAdapter(StubCheckoutTransport(mapOf(
            "checkout/lookup" to """{"order":{"id":"or_test","status":"paid"}}""",
        )))
        assertEquals(true, paid.stripeResult(session) is PaymentSheetPaymentOutcome.Completed)
    }

    @Test
    fun checksNativeAttemptAndCompletesOnlyOnce() = runBlocking {
        val unpaid = """
            {"order":{"id":"or_test","status":"requires_payment","payment":{
              "amount":{"value":12500,"currency":"GHS"},"next_action":{"type":"execute"},
              "payment_method_types":{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"},"preferred":true},
                "mobile_money":{"enabled":true,"local":true}}
            }}}
        """
        val transport = SequencedCheckoutTransport(
            listOf(unpaid, unpaid, paidCheckout()).map {
                CheckoutHttpResponse(statusCode = 200, body = it)
            }.toMutableList(),
        )
        val controller = PaymentSheetController(
            PaymentSheetConfiguration("or_test"), CheckoutPaymentSheetAdapter(transport),
        )
        controller.load()
        val methods = (controller.state as PaymentSheetController.State.Ready).session.paymentMethods
        assertEquals(listOf("new_mobile_money", "stripe_card"), methods.map { it.id })
        assertFalse(controller.canPay)
        val canceled = requireNotNull(controller.beginStripe(methods[1], false))
        assertNull(controller.beginStripe(methods[1], false))
        assertNull(controller.finishStripe(canceled, StripeCollectionResult.CANCELED))
        assertFalse(controller.isProcessing)
        assertFalse(controller.canPay)
        assertEquals(0, transport.idempotencyKeys.size)
        val next = requireNotNull(controller.beginStripe(methods[1], false))
        next.submit("pm_retry", "stripesdk://payment_return_url/org.example")
        assertEquals(true, controller.finishStripe(next, StripeCollectionResult.COMPLETED) is PaymentSheetResult.Completed)
        assertNull(controller.finishStripe(next, StripeCollectionResult.COMPLETED))
        assertEquals(1, transport.idempotencyKeys.size)
    }

    @Test
    fun quotesForeignMobileMoneyAndKeepsInvoiceCurrency() = runBlocking {
        val id = "mq_" + "a".repeat(64)
        val response = """
            {"order":{"id":"or_test","status":"requires_payment","payment":{
              "amount":{"value":1000,"currency":"EUR"},"payment_method":{"id":"pm_1","type":"mobile_money"},
              "payment_method_types":{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"}},"mobile_money":{"enabled":true,"local":true}},
              "mobile_money_quote":{"id":"$id","invoice_amount":{"value":1000,"currency":"EUR"},
                "amount":{"value":12000,"currency":"GHS"},"rate":"12.00","expires_at":"2099-01-01T00:00:00Z"}
            }}}
        """
        val configuration = PaymentSheetConfiguration("or_test")
        val transport = StubCheckoutTransport(mapOf("checkout/lookup" to response, "checkout/pay" to paidCheckout()))
        val adapter = CheckoutPaymentSheetAdapter(transport)
        val session = adapter.retrieve(configuration)
        assertEquals("EUR", session.amount.currency)
        assertEquals(12000L, session.mobileMoneyQuote?.converted?.value)
        adapter.pay(configuration, session, PaymentSheetPaymentSelection.Saved(session.paymentMethods.first()))
        assertEquals(id, transport.lastBody?.get("mobile_money_quote_id"))
        assertEquals("pm_1", transport.lastBody?.get("payment_method_id"))
        for (invalid in listOf(response.replace("2099-", "2001-"), response.replace("12000", "0"),
            response.replace("12000", "12000.2"), response.replace("invoice_amount", "missing"))) {
            val stale = CheckoutPaymentSheetAdapter(StubCheckoutTransport(mapOf("checkout/lookup" to invalid)))
            assertEquals(listOf("stripe_card"), stale.retrieve(configuration).paymentMethods.map { it.id })
        }
    }

    @Test
    fun bindsNativeReferencesToInvoiceAndAccount() = runBlocking {
        for (direct in listOf(true, false)) {
            val suffix = if (direct) ""","account_id":"acct_merchant"""" else ""
            val type = if (direct) "card" else "ideal"
            val field = if (direct) "payment_method_id" else "confirmation_token_id"
            val ref = if (direct) "pm_card123" else "ctoken_ideal123"
            val callback = "stripesdk://payment_return_url/org.example"
            for (mismatch in listOf("none", "account", "provider", "key")) {
                val changed = if (mismatch != "account") suffix else if (direct) "" else ""","account_id":"acct_unrelated""""
                val provider = if (mismatch == "provider") "unknown" else "stripe"
                val key = if (mismatch == "key") "pk_test_other" else "pk_test_example"
                val transport = StubCheckoutTransport(mapOf(
                    "checkout/lookup" to """
                        {"order":{"id":"or_test","status":"requires_payment","payment":{
                          "amount":{"value":1250,"currency":"EUR"},"payment_method_types":{
                            "$type":{"enabled":true,"stripe":{"publishable_key":"pk_test_example"$suffix}},
                            "eps":{"enabled":true}
                          }
                        }}}
                    """,
                    "checkout/pay" to """
                        {"order":{"id":"or_test","status":"requires_payment","payment":{"status":"requires_action","next_action":{"type":"authenticate_payment"}}}}
                    """,
                    "checkout/payment_credentials" to """
                        {"payment_credentials":{"provider":"$provider","stripe":{"client_secret":"pi_test_secret_example","publishable_key":"$key"$changed}}}
                    """,
                ))
                val adapter = CheckoutPaymentSheetAdapter(transport)
                val session = adapter.retrieve(PaymentSheetConfiguration("or_test"))
                val method = session.paymentMethods.single()
                assertEquals(type, method.stripeType)
                val result = runCatching { adapter.submitStripe(session, method, ref, callback) }
                if (mismatch != "none") assertEquals(true, result.exceptionOrNull() is PaymentSheetException)
                else assertEquals("pi_test_secret_example", result.getOrThrow())
                val token = transport.payBody?.get("authentication_token") as String
                assertEquals(true, token.matches(Regex("[0-9a-f]{64}")))
                assertEquals(mapOf("order_id" to "or_test", "authentication_token" to token), transport.lastBody)
                assertNull(transport.lastIdempotencyKey)
                assertEquals(mapOf(
                    "order_id" to "or_test",
                    "authentication_token" to token,
                    "expected_amount" to mapOf("value" to 1250L, "currency" to "eur"),
                    "payment_method_data" to mapOf("type" to type, "stripe" to mapOf(field to ref, "return_url" to callback)),
                ), transport.payBody)
                assertEquals(1, transport.idempotencyKeys.size)
            }
        }
    }

    @Test
    fun attachedCardKeepsProofAcrossTransportRetryAndRotatesOnNewAttempt() = runBlocking {
        val lookup = """
            {"order":{"id":"or_test","status":"requires_payment","payment":{
              "amount":{"value":1250,"currency":"EUR"},"payment_method":{"id":"pm_1","type":"card","card":{"last4":"4242"}},
              "payment_method_types":{"card":{"enabled":true,"stripe":{"publishable_key":"pk_test_example","account_id":"acct_merchant"}}}
            }}}
        """
        val challenge = """
            {"order":{"id":"or_test","status":"requires_payment","payment":{"next_action":{"type":"authenticate_payment"}}}}
        """
        val credentials = """
            {"payment_credentials":{"provider":"stripe","stripe":{
              "client_secret":"pi_test_secret_example","publishable_key":"pk_test_example","account_id":"acct_merchant"
            }}}
        """
        val transport = SequencedCheckoutTransport(mutableListOf(
            CheckoutHttpResponse(200, lookup),
            CheckoutHttpResponse(503, "{}", retryAfterSeconds = 1),
            CheckoutHttpResponse(200, challenge),
            CheckoutHttpResponse(503, "{}", retryAfterSeconds = 1),
            CheckoutHttpResponse(200, credentials),
            CheckoutHttpResponse(200, paidCheckout()),
        ))
        val adapter = CheckoutPaymentSheetAdapter(transport, retryDelay = {})
        val session = adapter.retrieve(PaymentSheetConfiguration("or_test"))
        val saved = session.paymentMethods.single { it.id == "pm_1" }
        val callback = "stripesdk://payment_return_url/org.example"
        assertEquals("pi_test_secret_example", adapter.submitStripe(session, saved, null, callback))
        assertNull(adapter.submitStripe(session, saved, null, callback))
        assertEquals(listOf("checkout/lookup", "checkout/pay", "checkout/pay",
            "checkout/payment_credentials", "checkout/payment_credentials", "checkout/pay"), transport.paths)
        val keys = transport.idempotencyKeys
        assertEquals(3, keys.size)
        assertEquals(keys[0], keys[1])
        assertFalse(keys[1] == keys[2])
        val bodies = transport.bodies
        assertEquals(bodies[1], bodies[2])
        val token = bodies[1]["authentication_token"] as String
        assertEquals("pm_1", bodies[1]["payment_method_id"])
        assertEquals(mapOf("order_id" to "or_test", "authentication_token" to token), bodies[3])
        assertEquals(bodies[3], bodies[4])
        assertFalse(bodies[5]["authentication_token"] as String == token)
    }

    private fun paidCheckout() = """
        {
          "order": {
            "id": "or_test",
            "status": "paid",
            "expires_at": "2030-01-02T03:04:05Z",
            "payment": {
              "id": "py_test",
              "status": "paid",
              "amount": {"value": 12500, "currency": "ghs"},
              "payment_method_types": {}
            },
            "invoice": {"beneficiary": {"name": "Field & Form"}}
          }
        }
    """.trimIndent()

    private fun confirmationCheckout() = """
        {
          "order": {
            "id": "or_test",
            "status": "requires_payment",
            "payment": {
              "id": "py_test",
              "status": "requires_action",
              "next_action": {
                "type": "confirm_payment",
                "confirm_payment": {
                  "expires_at": "2030-01-02T03:04:05Z",
                  "request": {
                    "id": "sc_test",
                    "recipient": "****0042",
                    "sent_via": "sms",
                    "token_size": 6
                  }
                }
              }
            }
          }
        }
    """.trimIndent()
}

private class SequencedCheckoutTransport(
    private val responses: MutableList<CheckoutHttpResponse>,
) : CheckoutTransport {
    val idempotencyKeys = mutableListOf<String>()
    val paths = mutableListOf<String>()
    val bodies = mutableListOf<Map<String, Any>>()

    override suspend fun post(
        path: String,
        body: Map<String, Any>,
        idempotencyKey: String?,
        headers: Map<String, String>,
    ): CheckoutHttpResponse {
        idempotencyKey?.let(idempotencyKeys::add)
        paths.add(path)
        bodies.add(body)
        return responses.removeFirst()
    }
}

private class StubCheckoutTransport(
    private val responses: Map<String, String>,
) : CheckoutTransport {
    var payBody: Map<String, Any>? = null
        private set
    var lastBody: Map<String, Any>? = null
        private set
    var lastIdempotencyKey: String? = null
        private set
    var lastHeaders: Map<String, String> = emptyMap()
        private set
    val idempotencyKeys = mutableListOf<String>()

    override suspend fun post(
        path: String,
        body: Map<String, Any>,
        idempotencyKey: String?,
        headers: Map<String, String>,
    ): CheckoutHttpResponse {
        if (path == "checkout/pay") payBody = body
        lastBody = body
        lastIdempotencyKey = idempotencyKey
        lastHeaders = headers
        idempotencyKey?.let(idempotencyKeys::add)
        return CheckoutHttpResponse(
            statusCode = 200,
            body = requireNotNull(responses[path]) { "No stub response for $path" },
        )
    }
}
