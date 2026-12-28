package com.inttegro.payments

import android.content.Context
import android.content.pm.PackageManager
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.wallet.PaymentDataRequest
import com.google.android.gms.wallet.Wallet
import com.google.android.gms.wallet.WalletConstants
import com.google.android.gms.wallet.contract.TaskResultContracts
import com.inttegro.payments.PaymentSheetSession.PaymentMethod
import com.stripe.android.GooglePayConfig
import com.stripe.android.GooglePayJsonFactory
import com.stripe.android.PaymentConfiguration
import com.stripe.android.Stripe
import com.stripe.android.core.ApiConfiguration
import com.stripe.android.core.ApiConfigurationPreview
import com.stripe.android.createPaymentMethod
import com.stripe.android.model.PaymentMethodCreateParams
import com.stripe.android.paymentelement.CreateIntentWithConfirmationTokenCallback
import com.stripe.android.payments.paymentlauncher.PaymentResult
import com.stripe.android.payments.paymentlauncher.rememberPaymentLauncher
import com.stripe.android.paymentsheet.CreateIntentResult
import com.stripe.android.paymentsheet.PaymentSheet as StripeSheet
import com.stripe.android.paymentsheet.PaymentSheetResult as StripeResult
import com.stripe.android.view.CardInputWidget
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal typealias StripeCollection = (PaymentMethod, Boolean, PaymentMethodCreateParams?) -> Unit
internal enum class StripeCollectionResult { COMPLETED, CANCELED, FAILED }

internal class StripeAttempt(
    val session: PaymentSheetSession,
    val method: PaymentMethod,
    private val checkout: CheckoutPaymentSheetAdapter,
) {
    private val sent = AtomicBoolean()
    val submitted get() = sent.get()

    suspend fun submit(reference: String, returnUrl: String): String? {
        check(sent.compareAndSet(false, true))
        return checkout.submitStripe(session, method, reference, returnUrl)
    }
}

internal class StripeCardInput {
    private var widget: CardInputWidget? = null
    var valid by mutableStateOf(false)
        private set

    fun params() = widget?.paymentMethodCreateParams

    @Composable
    fun Field(account: NativeStripeAccount) {
        val colors = MaterialTheme.colorScheme
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { context ->
                // CardInputWidget reads the app configuration for card metadata on
                // attachment. Preserve host settings and never persist a connected
                // account as the app default. Payment calls use the order's account.
                try {
                    PaymentConfiguration.getInstance(context)
                } catch (_: IllegalStateException) {
                    PaymentConfiguration.init(context, account.publishableKey)
                }
                CardInputWidget(context).apply {
                    isSaveEnabled = false
                    isSaveFromParentEnabled = false
                    // The dialog's Android theme can differ from the Compose sheet.
                    descendants.filterIsInstance<EditText>().forEach { field ->
                        field.setTextColor(colors.onSurface.toArgb())
                        field.setHintTextColor(colors.onSurfaceVariant.toArgb())
                    }
                    setCardValidCallback { complete, _ -> valid = complete }
                    widget = this
                }
            },
        )
        DisposableEffect(Unit) { onDispose { widget = null } }
    }
}

@Suppress("DEPRECATION")
internal fun Context.walletCountry(): String? =
    packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData
        ?.getString("com.inttegro.payments.MERCHANT_COUNTRY_CODE")?.takeIf { it.matches(Regex("[A-Z]{2}")) }

internal fun NativeStripeAccount.walletClient(context: Context) = Wallet.getPaymentsClient(
    context, Wallet.WalletOptions.Builder().setEnvironment(
        if (publishableKey.startsWith("pk_test_")) WalletConstants.ENVIRONMENT_TEST else WalletConstants.ENVIRONMENT_PRODUCTION,
    ).build(),
)

internal fun NativeStripeAccount.googlePay() = GooglePayJsonFactory(GooglePayConfig(publishableKey, accountId))

// Keep launchers alive while the controller transitions between Ready and Processing.
// Always scope payment operations to the account supplied by Checkout.
@OptIn(ApiConfigurationPreview::class)
@Composable
internal fun rememberStripeCollection(
    controller: PaymentSheetController,
    report: (PaymentSheetResult) -> Unit,
): StripeCollection {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val returnUrl = "stripesdk://payment_return_url/" + context.packageName
    val session = when (val state = controller.state) {
        is PaymentSheetController.State.Ready -> state.session
        is PaymentSheetController.State.Processing -> state.session
        else -> null
    }
    val account = controller.stripeAttempt?.method?.stripe ?: controller.selectedMethod?.stripe
        ?: session?.paymentMethods?.firstOrNull { it.stripeType == "card" && it.source == PaymentMethod.Source.NEW }?.stripe

    fun finish(attempt: StripeAttempt, result: StripeCollectionResult) {
        scope.launch { controller.finishStripe(attempt, result)?.let(report) }
    }
    val launcher = account?.let {
        rememberPaymentLauncher(it.publishableKey, it.accountId) { result ->
            controller.stripeAttempt?.let { attempt ->
                finish(attempt, when (result) {
                    PaymentResult.Completed -> StripeCollectionResult.COMPLETED
                    PaymentResult.Canceled -> StripeCollectionResult.CANCELED
                    is PaymentResult.Failed -> StripeCollectionResult.FAILED
                })
            }
        }
    }

    fun submitCard(attempt: StripeAttempt, params: PaymentMethodCreateParams?) {
        scope.launch {
            try {
                check(attempt.method.stripe == account && account != null && launcher != null)
                val reference = if (attempt.method.source == PaymentMethod.Source.SAVED) {
                    ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
                } else {
                    val stripe = Stripe(context, account.publishableKey, account.accountId)
                    requireNotNull(stripe.createPaymentMethod(requireNotNull(params)).id)
                }
                val secret = attempt.submit(reference, returnUrl)
                if (secret == null) finish(attempt, StripeCollectionResult.COMPLETED)
                else launcher.handleNextActionForPaymentIntent(secret)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                finish(attempt, StripeCollectionResult.FAILED)
            }
        }
    }

    val wallet = rememberLauncherForActivityResult(TaskResultContracts.GetPaymentDataResult()) { result ->
        val attempt = controller.stripeAttempt ?: return@rememberLauncherForActivityResult
        val data = result.result
        when {
            result.status.isSuccess && data != null -> {
                val params = runCatching { PaymentMethodCreateParams.createFromGooglePay(JSONObject(data.toJson())) }
                    .getOrNull()
                submitCard(attempt, params)
            }
            result.status.statusCode == CommonStatusCodes.CANCELED -> finish(attempt, StripeCollectionResult.CANCELED)
            else -> finish(attempt, StripeCollectionResult.FAILED)
        }
    }
    val sheet = remember(controller) {
        StripeSheet.Builder { result ->
            controller.stripeAttempt?.let { attempt ->
                finish(attempt, when (result) {
                    is StripeResult.Completed -> StripeCollectionResult.COMPLETED
                    is StripeResult.Canceled -> StripeCollectionResult.CANCELED
                    is StripeResult.Failed -> StripeCollectionResult.FAILED
                })
            }
        }.createIntentCallback(CreateIntentWithConfirmationTokenCallback { token ->
            try {
                val attempt = requireNotNull(controller.stripeAttempt)
                CreateIntentResult.Success(requireNotNull(attempt.submit(token.id, returnUrl)))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                CreateIntentResult.Failure(IllegalStateException("Payment could not be verified."),
                    "Return to checkout and try again.")
            }
        })
    }.build()

    return collect@{ method, useWallet, params ->
        val attempt = controller.beginStripe(method, useWallet) ?: return@collect
        try {
            val stripe = requireNotNull(method.stripe)
            val type = requireNotNull(method.stripeType)
            val amount = attempt.session.amount
            val name = attempt.session.merchant.displayName
            when {
                useWallet -> {
                    val request = stripe.googlePay().createPaymentDataRequest(
                        transactionInfo = GooglePayJsonFactory.TransactionInfo(
                            currencyCode = amount.currency.uppercase(),
                            totalPriceStatus = GooglePayJsonFactory.TransactionInfo.TotalPriceStatus.Final,
                            countryCode = requireNotNull(context.walletCountry()),
                            totalPrice = Math.toIntExact(amount.value),
                        ),
                        merchantInfo = GooglePayJsonFactory.MerchantInfo(name),
                    )
                    wallet.launch(stripe.walletClient(context).loadPaymentData(PaymentDataRequest.fromJson(request.toString())))
                }
                type == "card" || method.source == PaymentMethod.Source.SAVED -> submitCard(attempt, params)
                else -> {
                    val config = StripeSheet.Configuration.Builder(name)
                        .apiConfiguration(ApiConfiguration(stripe.publishableKey).stripeAccountId(stripe.accountId))
                        .allowsDelayedPaymentMethods(true)
                    if (type != "link") {
                        config.link(StripeSheet.LinkConfiguration.Builder()
                            .display(StripeSheet.LinkConfiguration.Display.Never).build())
                    }
                    val intent = StripeSheet.IntentConfiguration(
                        StripeSheet.IntentConfiguration.Mode.Payment(amount.value, amount.currency.lowercase(),
                            StripeSheet.IntentConfiguration.CaptureMethod.Automatic),
                    ).allowedPaymentMethodTypes(listOf(type))
                    sheet.presentWithIntentConfiguration(intent, config.build())
                }
            }
        } catch (_: Exception) {
            finish(attempt, StripeCollectionResult.FAILED)
        }
    }
}
