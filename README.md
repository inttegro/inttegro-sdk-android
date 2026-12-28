# Inttegro SDK for Android

[Studio guide](https://studio.inttegro.dev/mobile/android)

## Install 0.5.0

Download [the Maven repository ZIP](https://github.com/inttegro/inttegro-sdk-android/releases/download/v0.5.0/inttegro-android-0.5.0-maven.zip)
and verify its checksum against the signed `SHA256SUMS` on the
[release page](https://github.com/inttegro/inttegro-sdk-android/releases/tag/v0.5.0).
Extract the ZIP into the root of your Android project. It creates an
`inttegro-maven` directory. Keep both modules there.

Add the local repository to `dependencyResolutionManagement` in `settings.gradle.kts`.
Keep Google and Maven Central enabled for dependencies.

```kotlin
dependencyResolutionManagement {
    repositories {
        maven {
            url = rootDir.resolve("inttegro-maven").toURI()
            content { includeGroup("com.inttegro") }
        }
        google()
        mavenCentral()
    }
}
```

For a Compose app, add the following dependency in `app/build.gradle.kts`.
Use Android API 26 or later and compile against API 37 or later.

```kotlin
dependencies {
    implementation("com.inttegro:inttegro-payments:0.5.0")
}
```

For a framework adapter, use `com.inttegro:inttegro-android:0.5.0` instead.
It includes the payments library transitively.

## Present checkout

The `payments` Android library provides the Compose-native
`InttegroPaymentSheet` bottom sheet. Give it a `PaymentSheetConfiguration` with
either the public Checkout Order ID created by your backend or a public
Purchase Intent from a Buy link; never put an `INTTEGRO_API_KEY` in an Android
application.

Android now exposes two dependency boundaries:

- `com.inttegro:inttegro-payments` contains the Compose payment sheet, public
  Checkout adapter, result contract, and host-owned telemetry APIs used by
  native applications.
- `com.inttegro:inttegro-android` is the compatibility and framework bridge. It
  depends on `inttegro-payments` and adds the non-exported Activity launcher
  used by React Native and Flutter.

Native Compose applications should prefer `inttegro-payments`; framework
wrappers keep using `inttegro-android`. Both paths reach the same native state
machine and payment UI.

## Native payment flow

Rebuild your app with version `0.5.0` to offer cards, wallets and eligible local methods.

### Test card payment

The Android emulator shows a Merchant of Record payment before and after
3D Secure. The protected bank challenge could not be captured.

<table>
  <tr>
    <td><img src="https://studio.inttegro.dev/img/sdk/mobile/payment-sheet-android-card.png" alt="Android card entry for a EUR 12.50 Merchant of Record payment" width="270"></td>
    <td><img src="https://studio.inttegro.dev/img/sdk/mobile/payment-sheet-android-paid.png" alt="The Android sheet confirms payment of EUR 12.50 to Inttegro MoR" width="270"></td>
  </tr>
</table>

### Mobile Money demo

These screens show number entry and provider approval with sample data.
For a foreign invoice, the payer also reviews the rate and exact GHS debit.

<table>
  <tr>
    <td><img src="https://studio.inttegro.dev/img/sdk/mobile/payment-sheet-android-methods.png" alt="Enter a Ghanaian Mobile Money account number" width="270"></td>
    <td><img src="https://studio.inttegro.dev/img/sdk/mobile/payment-sheet-android-authorization.png" alt="Approve a Mobile Money payment on the phone" width="270"></td>
  </tr>
</table>

### Order and payment lifecycle

For a Buy link, **Continue** prepares the finalized Order from the selected
variant, quantity, amount and customer details. The sheet can then offer
eligible methods for the actual total. **Pay** submits the selected method.

The default adapter retrieves the Order from
`/checkout/lookup` and submits the selected method to `/checkout/pay` with
a stable idempotency key. Mobile Money includes GHS quote review for foreign
invoices. Customers enter card details inside the sheet or use Google Pay
on a supported device. Other methods open a native form. If a bank asks
the customer to switch apps or open a browser, the sheet checks the Order
when they return and reports success only after payment is confirmed.

## Configure Google Pay

The SDK handles returns from banking apps and browsers automatically.
It derives the callback from the application ID.

For Google Pay, set the merchant’s two-letter uppercase country code under
`<application>` in the host manifest. An Irish merchant would use this entry.

```xml
<meta-data android:name="com.inttegro.payments.MERCHANT_COUNTRY_CODE" android:value="IE" />
```

Google Pay appears when the device is ready and the Order accepts cards.
The SDK selects the test or production environment automatically. Complete
Google Pay production setup before accepting live payments.

## Sheet options

Use `PaymentSheetConfiguration.Features` to opt into line-item presentation or
invoice and receipt downloads on the completed sheet. Those three capabilities
default to off. `allowPaymentMethodChange` defaults to `true`; set it to `false`
when an attached payment method must not be replaced. Orders without an
attached method still collect one.

Set `title` to replace the default `Payment` heading. Appearance theme accepts
`LIGHT`, `DARK`, or `SYSTEM`; `SYSTEM` follows the device setting and is the
default.

For a Buy link, set `purchaseIntentId` instead of `orderId`. The native sheet
retrieves the authoritative product choices and lets the payer choose the
variant, quantity, customer identity, and—when supported—amount. Continue prepares the finalized Order with an idempotency key, then
shows eligible methods for the confirmed amount.

The native sheet supports payer-supplied mobile-money and billing-detail forms,
plus confirmation-code request and submission. HTTPS provider redirects open
in an Android Custom Tab; provider or device approval keeps the sheet in a
waiting state while it refreshes the public Checkout projection. A response
that needs an unsupported action or is still processing is never reported as a
completed payment.

## Checkout lifecycle

Use `eventListener` for application behavior and `onResult` for the one terminal
event. The lifecycle matches Inttegro's web, iOS, React Native, and Flutter
SDKs; a completed result contains the full client-safe Order snapshot rather
than a Payment ID.

```kotlin
InttegroPaymentSheet(
    configuration = configuration,
    eventListener = CheckoutEventListener(::handleCheckoutEvent),
    onResult = { result ->
        if (result is PaymentSheetResult.Completed) {
            verifyOrderFromBackend(result.event.order!!.id)
        }
    },
    onDismissRequest = ::hidePaymentSheet,
)
```

Each event includes `occurredAt`, `flowId`, and a monotonic `sequence` for the
presentation. Order-backed events include a client-safe `order`; action and
failure events add sanitized `action` or `failure` values. Lifecycle delivery
does not depend on telemetry being enabled.

## Telemetry

Compose hosts can pass an application-owned recorder to the sheet and its
default Checkout adapter:

```kotlin
val telemetry = PaymentSheetTelemetry(
    configuration = configuration.telemetry,
    listener = PaymentSheetTelemetryListener(::recordInttegroEvent),
)

InttegroPaymentSheet(
    configuration = configuration,
    telemetry = telemetry,
    onResult = ::handlePaymentResult,
    onDismissRequest = ::hidePaymentSheet,
)
```

Set `traceParent` and optional `traceState` on
`PaymentSheetConfiguration.Telemetry` to propagate the host's W3C trace context
on Checkout requests. Inttegro does not install an exporter; the host maps
events into its own OpenTelemetry provider, logs, or diagnostics. Events never
contain Order or Payment IDs, customer or payer data, payment-method details,
bodies, redirect URLs, or raw error messages.

Checkout mutations honor a valid `Retry-After` response once while preserving
the original idempotency key. Diagnostic events can include `requestId` and
`retryAfterSeconds` for support correlation and retry UX.

## Build from source

Use JDK 17, Gradle 9.6.1 and Android SDK Platform 37. Set `ANDROID_HOME`
to your Android SDK directory. From the repository root, run the unit tests
and generate both release publications in a project-local Maven repository.

```sh
gradle :payments:testDebugUnitTest :bridge:testDebugUnitTest
gradle -Dmaven.repo.local="$PWD/build/inttegro-maven" \
    :payments:publishReleasePublicationToMavenLocal \
    :bridge:publishReleasePublicationToMavenLocal
```

Generate the API reference with
`gradle :payments:dokkaGeneratePublicationHtml :bridge:dokkaGeneratePublicationHtml`.
The HTML for each module is under its `build/dokka/html` directory.
