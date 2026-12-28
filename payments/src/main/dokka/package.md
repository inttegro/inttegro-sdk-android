# Package com.inttegro.payments

Native Checkout payment collection for Android applications and Inttegro's
official cross-platform adapters.

Use `InttegroPaymentSheet` for Compose presentation,
`PaymentSheetConfiguration` for client-owned options, `PaymentSheetResult` for
terminal application behavior, `CheckoutEventListener` for the canonical public
lifecycle, and `PaymentSheetTelemetry` for separate host-owned diagnostics.
`CheckoutPaymentSheetAdapter` supplies the production public
Checkout transport; custom `PaymentSheetAdapter` implementations are intended
for previews, tests, and controlled environments.

The native sheet collects Mobile Money, cards, Google Pay and other eligible
payment methods. Configure wallet country metadata in the host manifest.
The SDK handles 3D Secure and checks the Order before reporting completion.
See the [integration guide](https://studio.inttegro.dev/mobile/android).
