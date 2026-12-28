# Module Inttegro SDK for Android

Collect payment with a native Android experience backed by Inttegro Checkout.

The Inttegro SDK renders the same payment journey used by hosted Checkout,
adapted to Material 3 bottom sheets, Android accessibility services, system
keyboard behavior, configuration changes, and secure Custom Tabs. Checkout
supplies merchant identity, amount, payment-method choices, and optional line
items. Supply a finalized public Order ID or a Buy link's Purchase Intent ID.
For a Buy link, **Continue** prepares the finalized Order before the sheet
loads eligible methods. **Pay** submits the chosen method.

> Never place an Inttegro merchant API key in an Android application. A
> completed sheet is client experience state, not permission to fulfill an
> Order. Retrieve the owner-scoped Order from your backend first.

## Choose the right surface

Native Compose applications render `InttegroPaymentSheet` while they want the
modal visible. The function owns retrieval, collection, confirmation, provider
authorization, polling, and terminal reporting.

React Native and Flutter use `PaymentSheetLauncher`. It launches the same native
sheet in a non-exported Activity and converts only configuration, terminal
results, and privacy-safe diagnostic events across the framework boundary.

`CheckoutPaymentSheetAdapter` is the production public Checkout transport.
`PaymentSheetAdapter` exists for deterministic previews, tests, and explicitly
controlled environments; it is not a hook for trusting client-supplied Order
amounts or merchant identity.

## Present Checkout from Compose

Keep modal visibility in the host and remove the sheet from composition when it
requests dismissal:

```kotlin
if (showPaymentSheet) {
    InttegroPaymentSheet(
        configuration = PaymentSheetConfiguration(
            orderId = checkout.orderId,
            returnUrl = "merchant-app://inttegro-return",
            features = PaymentSheetConfiguration.Features(
                showLineItems = true,
                showInvoiceDownload = true,
                showReceiptDownload = true,
            ),
        ),
        eventListener = CheckoutEventListener { event ->
            checkoutState.consume(event)
        },
        onResult = { result ->
            when (result) {
                is PaymentSheetResult.Completed ->
                    verifyOrderFromBackend(result.event.order!!.id)
                is PaymentSheetResult.Canceled -> restoreCheckoutControls()
                is PaymentSheetResult.Failed -> {
                    recordFailure(result.event.failure!!.code)
                    showPaymentUnavailable()
                }
            }
        },
        onDismissRequest = { showPaymentSheet = false },
    )
}
```

Recoverable attempt failures do not invoke `onResult`. The customer can correct
their details or try again without leaving the native sheet.

`eventListener` receives the same ordered Checkout lifecycle as web, iOS,
React Native, and Flutter. Every event has `occurredAt`, `flowId`, and a
monotonic `sequence` for one presentation. Once an Order exists, subsequent
events include its client-safe snapshot.

| Event | Additional payload |
| --- | --- |
| `presented`, `ready` | Envelope only |
| `change` | `complete`, optional `paymentMethod` |
| `orderPrepared`, `paymentAttemptStarted`, `paymentProcessing`, `completed`, `canceled` | `order` when one exists |
| `paymentActionRequired` | `order`, sanitized `action` |
| `paymentAttemptFailed` | `order`, recoverable `failure` |
| `failed` | terminal `failure`, plus `order` when one exists |

## Collect a payment

When Google Pay is ready, it appears first. The sheet shows the preferred
and local methods next, using the next distinct eligible type if they match.
In Ghana, Mobile Money precedes Card. **More payment methods** reveals the
remaining options. A payer abroad can still use an eligible Ghanaian wallet.
For a foreign invoice, the customer reviews the rate and GHS debit before
paying. The invoice keeps its original currency.

Customers enter card details inside the sheet. Other payment methods can
open a native form. If authentication takes the customer to a banking app
or browser, the SDK handles the return automatically. Keep the merchant
return URL separate.

For Google Pay, put the merchant's two-letter uppercase country code inside
`<application>` in the host manifest. For example, an Irish merchant uses `IE`.

```xml
<meta-data android:name="com.inttegro.payments.MERCHANT_COUNTRY_CODE" android:value="IE" />
```

Google Pay requires a ready device and an Order that accepts cards. The SDK
selects the wallet environment automatically. See the [Android payment screens](https://studio.inttegro.dev/mobile/android#native-payment-sheet).

## Understand payment state

The native state machine follows Checkout rather than assuming that a provider
handoff succeeded:

1. It retrieves the client-safe Checkout projection and rejects expiration.
2. It starts payment with an idempotency key bound to the exact mutation.
3. It collects and submits confirmation codes when required.
4. It handles native 3D Secure challenges, bank app switches, HTTPS redirects
   and device authorization. A callback can precede settlement.
5. It polls Checkout until the server reports completion or a safe failure.

`PaymentSheetResult.Completed` contains the same `completed` event delivered to
the lifecycle listener, including its Order snapshot. Send `event.order.id` to
your backend, retrieve the owner-scoped Order with server credentials, verify
the expected amount and successful payment state, and make fulfillment
idempotent.

## Configure optional content

`PaymentSheetConfiguration.Features` preserves the default experience:

- Line items remain unavailable unless explicitly enabled. When enabled, the
  Order summary starts collapsed; opening it expands the sheet as the items are
  revealed.
- Invoice and receipt actions appear only when enabled and Checkout returns a
  secure document URL after completion.
- Replacing an attached payment method is allowed by default.

Turning payment-method replacement off does not prevent collection when an
Order has no attached method.

## Observe diagnostics without exposing payer data

Pass a `PaymentSheetTelemetry` source to receive diagnostic and Checkout
transport events separately from the application lifecycle above:

```kotlin
val telemetry = PaymentSheetTelemetry(
    configuration = configuration.telemetry,
    listener = PaymentSheetTelemetryListener { event ->
        diagnostics.record(
            name = event.name.wireValue,
            flowId = event.flowId,
            sequence = event.sequence,
            operation = event.operation,
            statusCode = event.httpStatusCode,
            requestId = event.requestId,
            retryAfterSeconds = event.retryAfterSeconds,
            errorType = event.errorType,
        )
    },
)
```

Inttegro installs no exporter. Events exclude Order and Payment IDs, customer
and payer fields, payment-method details, billing and shipping addresses,
request and response bodies, redirect URLs, and raw error messages. Treat flow
and request IDs as correlation values rather than metric dimensions.

For an idempotent Checkout mutation that receives `503` with a valid
`Retry-After` header, the adapter waits and retries once with the original
idempotency key. `PaymentSheetTelemetryEvent.retryAfterSeconds` records the
bounded delay. A terminal `PaymentSheetFailure` preserves the request ID and
retry delay when they are available.

A valid W3C `traceParent` and optional `traceState` can be supplied through
`PaymentSheetConfiguration.Telemetry`. Disabling telemetry prevents diagnostic
event emission and trace-header propagation; it does not disable Checkout
lifecycle events.

Never log card details, payment method IDs, confirmation or authentication
tokens, secrets or challenge responses.

## Framework adapter boundary

One framework module or engine owns one native presentation flow. Official
adapters validate their typed input, create a launcher Intent, decode the single
terminal result, and subscribe to bridge-safe diagnostics. Payment UI,
validation, network requests, confirmation, authorization, accessibility,
dismissal behavior, and retry semantics remain in this native artifact.
