# Module Inttegro framework bridge for Android

Launch Inttegro's native Android payment sheet from a cross-platform framework.

This artifact is intended for Inttegro's official React Native and Flutter
packages and for framework authors building an equivalent typed adapter. Native
Compose applications should depend on `com.inttegro:inttegro-payments` and call
`InttegroPaymentSheet` directly.

`PaymentSheetLauncher` validates versioned framework configuration before
creating an Intent for a non-exported Activity. One random flow identifier binds
the presentation, terminal result, and privacy-safe diagnostic stream. Listener
state is released when the framework decodes or abandons the Activity result.

A framework adapter should only validate typed input, launch the native surface,
decode its single terminal result, and forward diagnostics. Payment collection,
Checkout transport, confirmation, provider authorization, accessibility,
dismissal behavior, and retries remain inside the native payments artifact.

Pass one Order ID or Purchase Intent ID. Configure Google Pay in the native
host manifest with `com.inttegro.payments.MERCHANT_COUNTRY_CODE`. The bridge
rejects a `wallets` dictionary. The native SDK handles bank returns and 3D Secure.
Keep payment details, payment references, authentication tokens and secrets
out of JavaScript, Dart and diagnostic events.
