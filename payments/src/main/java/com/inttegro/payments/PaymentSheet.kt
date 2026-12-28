package com.inttegro.payments

import android.content.res.Configuration
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.util.Currency
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Renders Inttegro Checkout in a Material 3 modal bottom sheet.
 *
 * The composable retrieves merchant and Order display data from Checkout,
 * collects a supported method, handles confirmation and provider authorization,
 * and reports exactly one terminal result. Recoverable attempt failures remain
 * inside the sheet.
 *
 * The host controls whether this composable is in composition. When
 * [onDismissRequest] is called, remove it from composition. A completed result
 * is client state only; verify the owner-scoped Order from the backend before
 * fulfillment.
 *
 * @param configuration Validated Checkout and presentation options.
 * @param onResult Called once for completion, cancellation, or terminal failure.
 * @param onDismissRequest Called when the host should remove the modal.
 * @param modifier Modifier applied to the Material sheet.
 * @param adapter Optional custom adapter for previews or controlled tests.
 * @param telemetry Optional host-owned diagnostic source shared with the adapter.
 * @param eventListener Optional application-facing Checkout lifecycle receiver.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InttegroPaymentSheet(
    configuration: PaymentSheetConfiguration,
    onResult: (PaymentSheetResult) -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    adapter: PaymentSheetAdapter? = null,
    telemetry: PaymentSheetTelemetry? = null,
    eventListener: CheckoutEventListener? = null,
) {
    val resolvedTelemetry = remember(configuration, telemetry) {
        telemetry ?: PaymentSheetTelemetry(configuration.telemetry)
    }
    val defaultAdapter = remember(resolvedTelemetry) {
        CheckoutPaymentSheetAdapter(telemetry = resolvedTelemetry)
    }
    val resolvedAdapter = adapter ?: defaultAdapter
    val lifecycle = remember(configuration, resolvedTelemetry, eventListener) {
        CheckoutLifecycle(resolvedTelemetry.flowId, eventListener)
    }
    val controller = remember(configuration, resolvedAdapter, resolvedTelemetry, lifecycle) {
        PaymentSheetController(configuration, resolvedAdapter, resolvedTelemetry, lifecycle)
    }
    val terminalReported = remember(resolvedTelemetry) { AtomicBoolean(false) }
    val reportResult: (PaymentSheetResult) -> Unit = { result ->
        if (terminalReported.compareAndSet(false, true)) {
            when (result) {
                is PaymentSheetResult.Completed -> resolvedTelemetry.emit(
                    PaymentSheetTelemetryEvent.Name.SHEET_COMPLETED,
                )
                is PaymentSheetResult.Canceled -> resolvedTelemetry.emit(
                    PaymentSheetTelemetryEvent.Name.SHEET_CANCELED,
                )
                is PaymentSheetResult.Failed -> resolvedTelemetry.emit(
                    name = PaymentSheetTelemetryEvent.Name.SHEET_FAILED,
                    errorType = PaymentSheetTelemetry.safeErrorType(
                        result.event.failure?.code ?: "payment_sheet_failed",
                    ),
                )
            }
            onResult(result)
        }
    }
    val scope = rememberCoroutineScope()
    val openMethod = rememberStripeCollection(controller, reportResult)
    var lineItemsExpanded by remember(configuration.orderId, configuration.purchaseIntentId) {
        mutableStateOf(false)
    }
    var amountSuggestionsExpanded by rememberSaveable(
        configuration.orderId,
        configuration.purchaseIntentId,
    ) {
        mutableStateOf(false)
    }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = false,
        confirmValueChange = { !controller.isProcessing },
    )
    val lineItemsAvailable = when (val state = controller.state) {
        is PaymentSheetController.State.Ready ->
            state.session.lineItems.isNotEmpty() &&
                (configuration.features.showLineItems ||
                    state.session.lineItems.any { it.amountSelection != null })
        is PaymentSheetController.State.Processing ->
            state.session.lineItems.isNotEmpty() &&
                (configuration.features.showLineItems ||
                    state.session.lineItems.any { it.amountSelection != null })
        else -> false
    }
    val newPaymentMethodSelected = controller.selectedMethod?.source ==
        PaymentSheetSession.PaymentMethod.Source.NEW
    val prefersExpandedSheet = when (controller.state) {
        is PaymentSheetController.State.AmountSelection -> amountSuggestionsExpanded
        is PaymentSheetController.State.PurchaseIntent -> true
        is PaymentSheetController.State.PurchasePayment -> true
        is PaymentSheetController.State.Confirmation,
        is PaymentSheetController.State.Completed,
        is PaymentSheetController.State.AwaitingResult -> true
        is PaymentSheetController.State.Ready,
        is PaymentSheetController.State.Processing -> {
            !lineItemsAvailable ||
                lineItemsExpanded ||
                newPaymentMethodSelected ||
                controller.savePaymentMethod
        }
        else -> false
    }
    LaunchedEffect(controller.state, prefersExpandedSheet) {
        if (controller.state is PaymentSheetController.State.Loading) return@LaunchedEffect
        delay(150)
        if (prefersExpandedSheet) {
            sheetState.expand()
        } else if (sheetState.hasPartiallyExpandedState) {
            sheetState.partialExpand()
        }
    }
    val baseColors = when (configuration.appearance.theme) {
        PaymentSheetConfiguration.Appearance.Theme.LIGHT -> lightColorScheme()
        PaymentSheetConfiguration.Appearance.Theme.DARK -> darkColorScheme()
        PaymentSheetConfiguration.Appearance.Theme.SYSTEM -> if (isSystemInDarkTheme()) {
            darkColorScheme()
        } else {
            lightColorScheme()
        }
    }
    val primary = configuration.appearance.primaryColor.toComposeColor() ?: baseColors.primary
    val background =
        configuration.appearance.backgroundColor.toComposeColor() ?: baseColors.surface
    val text = configuration.appearance.textColor.toComposeColor() ?: baseColors.onSurface
    val colors = baseColors.copy(
        primary = primary,
        onPrimary = primary.contrastingForeground(),
        surface = background,
        onSurface = text,
    )
    val cornerRadius = configuration.appearance.cornerRadius ?: 28f

    LaunchedEffect(controller) {
        lifecycle.emit(CheckoutEvent.Type.PRESENTED)
        resolvedTelemetry.emit(PaymentSheetTelemetryEvent.Name.SHEET_PRESENTED)
        controller.load()
    }
    val awaitingResult = controller.state is PaymentSheetController.State.AwaitingResult
    LaunchedEffect(controller, awaitingResult) {
        if (!awaitingResult) return@LaunchedEffect
        delay(2_500)
        while (controller.state is PaymentSheetController.State.AwaitingResult) {
            controller.refreshPayment()?.let(reportResult)
            delay(4_000)
        }
    }

    MaterialTheme(
        colorScheme = colors,
        typography = MaterialTheme.typography.withRegularWeights(),
    ) {
        ModalBottomSheet(
            onDismissRequest = {
                if (!controller.isProcessing) {
                    reportResult(controller.dismissalResult())
                    onDismissRequest()
                }
            },
            sheetState = sheetState,
            modifier = modifier,
            sheetMaxWidth = 640.dp,
            shape = RoundedCornerShape(topStart = cornerRadius.dp, topEnd = cornerRadius.dp),
            containerColor = background,
            contentColor = text,
        ) {
            PaymentSheetContent(
                openMethod = openMethod,
                controller = controller,
                cornerRadius = cornerRadius,
                title = configuration.title.trim(),
                features = configuration.features,
                lineItemsExpanded = lineItemsExpanded,
                onLineItemsExpandedChange = { lineItemsExpanded = it },
                amountSuggestionsExpanded = amountSuggestionsExpanded,
                onAmountSuggestionsExpandedChange = { amountSuggestionsExpanded = it },
                onClose = {
                    if (!controller.isProcessing) {
                        reportResult(controller.dismissalResult())
                        onDismissRequest()
                    }
                },
                onConfirm = {
                    scope.launch {
                        controller.pay()?.let(reportResult)
                    }
                },
                onSelectAmount = {
                    scope.launch { controller.continueWithSelectedAmount() }
                },
                onContinuePurchaseIntent = {
                    scope.launch { controller.continueWithPurchaseIntent() }
                },
                onEditPurchaseIntent = controller::editPurchaseIntent,
                onEditAmount = { lineItemId ->
                    amountSuggestionsExpanded = false
                    controller.editAmount(lineItemId)
                },
                onRequestNewCode = {
                    scope.launch { controller.requestNewCode()?.let(reportResult) }
                },
                onSubmitConfirmation = {
                    scope.launch { controller.submitConfirmation()?.let(reportResult) }
                },
                onRefreshPayment = {
                    scope.launch { controller.refreshPayment()?.let(reportResult) }
                },
                onFinishCompleted = {
                    controller.completedResult?.let(reportResult)
                },
                onRetry = { scope.launch { controller.load() } },
            )
        }
    }
}

@Composable
private fun PaymentSheetContent(
    openMethod: StripeCollection,
    controller: PaymentSheetController,
    cornerRadius: Float,
    title: String,
    features: PaymentSheetConfiguration.Features,
    lineItemsExpanded: Boolean,
    onLineItemsExpandedChange: (Boolean) -> Unit,
    amountSuggestionsExpanded: Boolean,
    onAmountSuggestionsExpandedChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    onSelectAmount: () -> Unit,
    onContinuePurchaseIntent: () -> Unit,
    onEditPurchaseIntent: () -> Unit,
    onEditAmount: (String) -> Unit,
    onRequestNewCode: () -> Unit,
    onSubmitConfirmation: () -> Unit,
    onRefreshPayment: () -> Unit,
    onFinishCompleted: () -> Unit,
    onRetry: () -> Unit,
) {
    val state = controller.state
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.align(Alignment.Center),
            )
            IconButton(
                onClick = if (state is PaymentSheetController.State.Completed) {
                    onFinishCompleted
                } else {
                    onClose
                },
                enabled = !controller.isProcessing,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp),
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close payment sheet")
            }
        }

        Box(modifier = Modifier.weight(1f, fill = state !is PaymentSheetController.State.Completed)) {
            when (state) {
                PaymentSheetController.State.Loading -> LoadingContent()
                is PaymentSheetController.State.AmountSelection -> AmountSelectionContent(
                    state = state,
                    controller = controller,
                    cornerRadius = cornerRadius,
                    suggestionsExpanded = amountSuggestionsExpanded,
                    onSuggestionsExpandedChange = onAmountSuggestionsExpandedChange,
                    onContinue = onSelectAmount,
                )
                is PaymentSheetController.State.PurchaseIntent -> PurchaseIntentContent(
                    state = state,
                    controller = controller,
                    cornerRadius = cornerRadius,
                    onContinue = onContinuePurchaseIntent,
                )
                is PaymentSheetController.State.PurchasePayment -> PurchasePaymentContent(
                    state = state,
                    controller = controller,
                    cornerRadius = cornerRadius,
                    onBack = onEditPurchaseIntent,
                    onConfirm = onConfirm,
                )
                is PaymentSheetController.State.Ready -> CheckoutContent(
                    session = state.session,
                    selectedPaymentMethodId = controller.selectedPaymentMethodId,
                    isProcessing = false,
                    controller = controller,
                    onSelect = controller::selectPaymentMethod,
                    openMethod = openMethod,
                    onConfirm = onConfirm,
                    onEditAmount = onEditAmount,
                    cornerRadius = cornerRadius,
                    features = features,
                    lineItemsExpanded = lineItemsExpanded,
                    onLineItemsExpandedChange = onLineItemsExpandedChange,
                )
                is PaymentSheetController.State.Processing -> CheckoutContent(
                    session = state.session,
                    selectedPaymentMethodId = controller.selectedPaymentMethodId,
                    isProcessing = true,
                    controller = controller,
                    onSelect = {},
                    openMethod = openMethod,
                    onConfirm = onConfirm,
                    onEditAmount = {},
                    cornerRadius = cornerRadius,
                    features = features,
                    lineItemsExpanded = lineItemsExpanded,
                    onLineItemsExpandedChange = onLineItemsExpandedChange,
                )
                is PaymentSheetController.State.Confirmation -> ConfirmationContent(
                    state = state,
                    controller = controller,
                    cornerRadius = cornerRadius,
                    onRequestNewCode = onRequestNewCode,
                    onSubmitConfirmation = onSubmitConfirmation,
                )
                is PaymentSheetController.State.AwaitingResult -> AwaitingResultContent(
                    state = state,
                    cornerRadius = cornerRadius,
                    onRefreshPayment = onRefreshPayment,
                )
                is PaymentSheetController.State.Completed -> CompletedContent(
                    session = state.session,
                    documents = state.documents,
                    features = features,
                    cornerRadius = cornerRadius,
                    onDone = onFinishCompleted,
                )
                is PaymentSheetController.State.Failed -> FailureContent(
                    message = state.failure.message,
                    onRetry = onRetry,
                )
            }
        }

        if (state !is PaymentSheetController.State.AmountSelection) {
            PoweredByFooter()
        }
    }
}

@Composable
private fun PurchasePaymentContent(
    state: PaymentSheetController.State.PurchasePayment,
    controller: PaymentSheetController,
    cornerRadius: Float,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    val amount = controller.purchasePaymentAmount
    Column {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    state.intent.merchantName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                amount?.let {
                    Text(it.formatted(), style = MaterialTheme.typography.headlineLarge)
                }
            }
            TextButton(
                onClick = onBack,
                enabled = !state.isProcessing,
                modifier = Modifier.align(Alignment.Start),
            ) {
                Text("Change order details")
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Pay with Mobile Money", style = MaterialTheme.typography.titleMedium)
                MobileMoneyForm(controller, state.intent.merchantName)
            }
            state.failure?.let { InlineFailure(it.message) }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PaymentConsent(mobileMoney = true)
            Button(
                onClick = onConfirm,
                enabled = !state.isProcessing && controller.canPay,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(cornerRadius.dp),
            ) {
                if (state.isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Text(
                    if (state.isProcessing) {
                        "Starting payment"
                    } else {
                        "Pay ${amount?.formatted().orEmpty()}".trim()
                    },
                )
            }
        }
    }
}

@Composable
private fun PoweredByFooter() {
    val context = LocalContext.current
    val openLegalPage: (String) -> Unit = { url ->
        runCatching {
            CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
                .launchUrl(context, Uri.parse(url))
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "Secured by Inttegro",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { openLegalPage("https://inttegro.com/terms") }) {
            Text("Terms", style = MaterialTheme.typography.labelSmall)
        }
        TextButton(onClick = { openLegalPage("https://inttegro.com/privacy") }) {
            Text("Privacy", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun LoadingContent() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CircularProgressIndicator()
        Text("Loading secure payment", style = MaterialTheme.typography.titleMedium)
        Text(
            "Confirming the merchant and amount with Inttegro.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PurchaseIntentContent(
    state: PaymentSheetController.State.PurchaseIntent,
    controller: PaymentSheetController,
    cornerRadius: Float,
    onContinue: () -> Unit,
) {
    val intent = state.intent
    val product = controller.selectedPurchaseProduct

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                intent.merchantName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            product?.let {
                Text(it.name, style = MaterialTheme.typography.headlineSmall)
                it.about?.let { about ->
                    Text(
                        about,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        intent.variantAxes.forEach { axis ->
            val values = intent.products.mapNotNull { it.variantValues[axis.key] }.distinct()
            val selectedValue = product?.variantValues?.get(axis.key)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(axis.label, style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    values.forEach { value ->
                        if (selectedValue == value) {
                            Button(
                                onClick = {
                                    controller.selectPurchaseVariantValue(axis.key, value)
                                },
                            ) { Text(value) }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    controller.selectPurchaseVariantValue(axis.key, value)
                                },
                            ) { Text(value) }
                        }
                    }
                }
            }
        }

        product?.amountSelection?.let { selection ->
            PurchaseAmountField(selection, controller, cornerRadius)
        } ?: product?.fixedAmount?.let { amount ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Price", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(amount.formatted(), style = MaterialTheme.typography.titleLarge)
            }
        }

        if (
            product?.amountSelection == null &&
            intent.maximumQuantity != intent.minimumQuantity
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Quantity", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { controller.changePurchaseQuantity(-1) },
                        enabled = controller.selectedPurchaseQuantity > intent.minimumQuantity,
                    ) { Text("−") }
                    Text(
                        controller.selectedPurchaseQuantity.toString(),
                        modifier = Modifier.padding(horizontal = 14.dp),
                        fontFamily = FontFamily.Monospace,
                    )
                    OutlinedButton(
                        onClick = { controller.changePurchaseQuantity(1) },
                        enabled = intent.maximumQuantity?.let {
                            controller.selectedPurchaseQuantity < it
                        } ?: true,
                    ) { Text("+") }
                }
            }
        }

        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Your details", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The merchant uses these details for this order.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = controller.purchaseCustomerName,
                onValueChange = { controller.purchaseCustomerName = it },
                label = { Text("Full name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = controller.purchaseCustomerEmail,
                onValueChange = { controller.purchaseCustomerEmail = it },
                label = { Text("Email address") },
                supportingText = { Text("Email or phone required") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = controller.purchaseCustomerPhone,
                onValueChange = { controller.purchaseCustomerPhone = it },
                label = { Text("Phone number") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        state.failure?.let {
            Text(
                it.message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Button(
            onClick = onContinue,
            enabled = controller.canContinuePurchaseIntent && !state.isProcessing,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text(purchaseContinueLabel(controller))
        }
    }
}

@Composable
private fun PurchaseAmountField(
    selection: PaymentSheetAmountSelection,
    controller: PaymentSheetController,
    cornerRadius: Float,
) {
    val fractionDigits = currencyFractionDigits(selection.currency)
    var amountText by remember(selection.purchaseIntentId, controller.selectedPurchaseProductId) {
        mutableStateOf(amountText(controller.selectedAmountValue, fractionDigits))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Amount", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = amountText,
            onValueChange = { value ->
                if (value.matches(amountPattern(fractionDigits))) {
                    amountText = value
                    val minorValue = runCatching {
                        value.toBigDecimalOrNull()
                            ?.movePointRight(fractionDigits)
                            ?.longValueExact() ?: 0L
                    }.getOrDefault(0L)
                    controller.chooseAmount(minorValue)
                }
            },
            prefix = { Text(selection.currency.uppercase()) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            textStyle = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Normal,
            ),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().height(76.dp),
            shape = RoundedCornerShape(cornerRadius.coerceAtMost(16f).dp),
        )
        Text(
            amountRangeText(selection),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (selection.suggestions.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                selection.suggestions.forEach { suggestion ->
                    val selected = controller.selectedAmountValue == suggestion.value
                    val onClick = {
                        controller.chooseAmount(suggestion.value)
                        amountText = amountText(suggestion.value, fractionDigits)
                    }
                    if (selected) {
                        Button(onClick = onClick) {
                            AmountSuggestionLabel(suggestion, selection.currency, true)
                        }
                    } else {
                        OutlinedButton(onClick = onClick) {
                            AmountSuggestionLabel(suggestion, selection.currency, false)
                        }
                    }
                }
            }
        }
    }
}

private fun purchaseContinueLabel(controller: PaymentSheetController): String {
    val product = controller.selectedPurchaseProduct ?: return "Continue"
    product.amountSelection?.let { selection ->
        return "Continue with " + PaymentSheetSession.Money(
            controller.selectedAmountValue,
            selection.currency,
        ).formatted()
    }
    val amount = product.fixedAmount ?: return "Continue"
    return "Continue with " + amount.copy(
        value = amount.value * controller.selectedPurchaseQuantity,
    ).formatted()
}

@Composable
private fun AmountSelectionContent(
    state: PaymentSheetController.State.AmountSelection,
    controller: PaymentSheetController,
    cornerRadius: Float,
    suggestionsExpanded: Boolean,
    onSuggestionsExpandedChange: (Boolean) -> Unit,
    onContinue: () -> Unit,
) {
    val selection = state.selection
    val fractionDigits = currencyFractionDigits(selection.currency)
    var amountText by remember(selection.purchaseIntentId, selection.orderId) {
        mutableStateOf(amountText(controller.selectedAmountValue, fractionDigits))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Choose how much to pay.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = amountText,
            onValueChange = { value ->
                if (value.matches(amountPattern(fractionDigits))) {
                    amountText = value
                    val minorValue = runCatching {
                        value.toBigDecimalOrNull()
                            ?.movePointRight(fractionDigits)
                            ?.longValueExact() ?: 0L
                    }.getOrDefault(0L)
                    controller.chooseAmount(minorValue)
                }
            },
            prefix = { Text(selection.currency.uppercase()) },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            textStyle = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Normal,
            ),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
                .semantics { contentDescription = "Amount" },
            shape = RoundedCornerShape(cornerRadius.coerceAtMost(16f).dp),
        )

        Text(
            amountRangeText(selection),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (selection.suggestions.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onSuggestionsExpandedChange(!suggestionsExpanded)
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Suggestions",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (suggestionsExpanded) {
                            Icons.Default.KeyboardArrowUp
                        } else {
                            Icons.Default.KeyboardArrowDown
                        },
                        contentDescription = if (suggestionsExpanded) {
                            "Hide suggestions"
                        } else {
                            "Show suggestions"
                        },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (suggestionsExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        selection.suggestions.forEach { suggestion ->
                            val selected = controller.selectedAmountValue == suggestion.value
                            val onClick = {
                                controller.chooseAmount(suggestion.value)
                                amountText = amountText(suggestion.value, fractionDigits)
                            }
                            if (selected) {
                                Button(onClick = onClick) {
                                    AmountSuggestionLabel(
                                        suggestion = suggestion,
                                        currency = selection.currency,
                                        selected = true,
                                    )
                                }
                            } else {
                                OutlinedButton(onClick = onClick) {
                                    AmountSuggestionLabel(
                                        suggestion = suggestion,
                                        currency = selection.currency,
                                        selected = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        state.failure?.let {
            Text(
                it.message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Button(
            onClick = onContinue,
            enabled = controller.canSelectAmount && !state.isProcessing,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .semantics {
                    contentDescription = if (state.isProcessing) {
                        "Preparing checkout"
                    } else {
                        "Continue with ${PaymentSheetSession.Money(
                            controller.selectedAmountValue,
                            selection.currency,
                        ).formatted()}"
                    }
                },
            shape = RoundedCornerShape(999.dp),
        ) {
            if (state.isProcessing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                if (state.isProcessing) {
                    "Preparing checkout…"
                } else {
                    "Continue"
                },
            )
        }

        PoweredByFooter()
    }
}

@Composable
private fun AmountSuggestionLabel(
    suggestion: PaymentSheetAmountSelection.Suggestion,
    currency: String,
    selected: Boolean,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(PaymentSheetSession.Money(suggestion.value, currency).formatted())
        }
        if (suggestion.recommended) {
            Text(
                "Recommended",
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.72f)
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
    }
}

private fun amountRangeText(selection: PaymentSheetAmountSelection): String {
    val minimum = PaymentSheetSession.Money(selection.minimum, selection.currency).formatted()
    val maximum = selection.maximum ?: return "Minimum $minimum"
    val fractionDigits = currencyFractionDigits(selection.currency)
    val maximumText = NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = fractionDigits
        maximumFractionDigits = fractionDigits
    }.format(BigDecimal.valueOf(maximum).movePointLeft(fractionDigits))
    return "$minimum–$maximumText"
}

private fun currencyFractionDigits(currency: String): Int = runCatching {
    Currency.getInstance(currency.uppercase()).defaultFractionDigits.coerceAtLeast(0)
}.getOrDefault(2)

private fun amountText(minorValue: Long, fractionDigits: Int): String =
    BigDecimal.valueOf(minorValue).movePointLeft(fractionDigits).toPlainString()

private fun amountPattern(fractionDigits: Int): Regex = when (fractionDigits) {
    0 -> Regex("^\\d{0,9}$")
    else -> Regex("^\\d{0,9}([.]\\d{0,$fractionDigits})?$")
}

@Composable
private fun FailureContent(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Payment unavailable", style = MaterialTheme.typography.titleLarge)
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onRetry) { Text("Try again") }
    }
}

@Composable
private fun CompletedContent(
    session: PaymentSheetSession,
    documents: PaymentSheetSession.Documents,
    features: PaymentSheetConfiguration.Features,
    cornerRadius: Float,
    onDone: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val showsInvoice = features.showInvoiceDownload && documents.invoiceUrl != null
    val showsReceipt = features.showReceiptDownload && documents.receiptUrl != null
    val showsDocuments = showsInvoice || showsReceipt
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(if (showsDocuments) 8.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (showsDocuments) 6.dp else 18.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (showsDocuments) 44.dp else 88.dp)
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    RoundedCornerShape(999.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(if (showsDocuments) 22.dp else 42.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (showsDocuments) 2.dp else 6.dp),
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription =
                    "Payment complete. Paid ${session.amount.formatted()} " +
                    "to ${session.merchant.displayName}."
            },
        ) {
            Text(
                "Payment complete",
                style = if (showsDocuments) {
                    MaterialTheme.typography.titleLarge
                } else {
                    MaterialTheme.typography.headlineSmall
                },
            )
            Text(
                session.amount.formatted(),
                style = if (showsDocuments) {
                    MaterialTheme.typography.headlineMedium
                } else {
                    MaterialTheme.typography.headlineLarge
                },
            )
            Text(
                "Paid to ${session.merchant.displayName}",
                style = if (showsDocuments) {
                    MaterialTheme.typography.bodyMedium
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!showsDocuments) {
            Text(
                "Your payment was completed successfully.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showsInvoice) {
            OutlinedButton(
                onClick = { uriHandler.openUri(requireNotNull(documents.invoiceUrl)) },
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) {
                Text("Download invoice")
            }
        }
        if (showsReceipt) {
            OutlinedButton(
                onClick = { uriHandler.openUri(requireNotNull(documents.receiptUrl)) },
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) {
                Text("Download receipt")
            }
        }
        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .height(if (showsDocuments) 44.dp else 52.dp),
            shape = RoundedCornerShape(cornerRadius.dp),
        ) {
            Text("Done")
        }
    }
}

@Composable
private fun CheckoutContent(
    openMethod: StripeCollection,
    session: PaymentSheetSession,
    selectedPaymentMethodId: String?,
    isProcessing: Boolean,
    controller: PaymentSheetController,
    onSelect: (String) -> Unit,
    onConfirm: () -> Unit,
    onEditAmount: (String) -> Unit,
    cornerRadius: Float,
    features: PaymentSheetConfiguration.Features,
    lineItemsExpanded: Boolean,
    onLineItemsExpandedChange: (Boolean) -> Unit,
) {
    val selectedMethod = session.paymentMethods.firstOrNull { it.id == selectedPaymentMethodId }
    val choosing = session.needsPicker && selectedMethod == null
    val isStripe = selectedMethod?.kind == PaymentSheetSession.PaymentMethod.Kind.STRIPE
    val card = remember(session, selectedMethod) { StripeCardInput() }
    LaunchedEffect(card, card.valid) { controller.cardValidityChanged(card.valid) }
    val quote = session.mobileMoneyQuote.takeIf { selectedMethod?.kind == PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY }
    val scope = rememberCoroutineScope()
    var stale by remember(quote) { mutableStateOf(false) }
    LaunchedEffect(quote) {
        quote ?: return@LaunchedEffect
        delay(java.time.Duration.between(java.time.Instant.now(), quote.expiresAt).toMillis().coerceAtLeast(0))
        stale = true
    }
    val usesCompactPresentation = features.showLineItems &&
        !lineItemsExpanded &&
        !features.allowPaymentMethodChange &&
        selectedMethod?.source == PaymentSheetSession.PaymentMethod.Source.SAVED
    Column {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = 20.dp,
                    vertical = if (usesCompactPresentation) 2.dp else 18.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(
                if (usesCompactPresentation) 10.dp else 20.dp,
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    session.merchant.displayName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    session.amount.formatted(),
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics {
                        contentDescription =
                            "Pay ${session.amount.formatted()} to " +
                            session.merchant.displayName
                    },
                )
                session.merchant.supportText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (
                session.lineItems.isNotEmpty() &&
                (features.showLineItems || session.lineItems.any { it.amountSelection != null })
            ) {
                LineItems(
                    items = session.lineItems,
                    expanded = lineItemsExpanded,
                    enabled = !isProcessing,
                    onExpandedChange = onLineItemsExpandedChange,
                    onEditAmount = onEditAmount,
                )
            }

            if (choosing) {
                CheckoutPicker(session, features.allowPaymentMethodChange, !isProcessing) { method, wallet ->
                    if (method.kind == PaymentSheetSession.PaymentMethod.Kind.STRIPE &&
                        (wallet || method.stripeType != "card" && method.source == PaymentSheetSession.PaymentMethod.Source.NEW)
                    ) openMethod(method, wallet, null)
                    else onSelect(method.id)
                }
            } else {
                if (session.needsPicker && (features.allowPaymentMethodChange || selectedMethod?.source != PaymentSheetSession.PaymentMethod.Source.SAVED)) {
                    TextButton(onClick = controller::chooseMethod, enabled = !isProcessing) { Text("Change payment method") }
                }
                if (quote != null) {
                    Text("You pay ${quote.converted.formatted()}", style = MaterialTheme.typography.titleMedium)
                    Text("1 ${session.amount.currency.uppercase()} = ${quote.rate} GHS", style = MaterialTheme.typography.bodyMedium)
                }
                if (isStripe) {
                    Text(selectedMethod.label, style = MaterialTheme.typography.titleMedium)
                    if (selectedMethod.source == PaymentSheetSession.PaymentMethod.Source.NEW) {
                        if (!isProcessing) selectedMethod.stripe?.let { card.Field(it) }
                    } else {
                        selectedMethod.detail?.let { Text(it) }
                    }
                } else PaymentMethodSection(
                    session = session,
                    selectedPaymentMethodId = selectedPaymentMethodId,
                    enabled = !isProcessing,
                    controller = controller,
                    onSelect = onSelect,
                    allowPaymentMethodChange = features.allowPaymentMethodChange && !session.needsPicker,
                    showTitle = !usesCompactPresentation,
                )
            }

            controller.inlineFailure?.let { InlineFailure(it.message) }
        }

        if (choosing) return@Column
        if (quote != null && (stale || controller.inlineFailure?.code?.startsWith("mobile_money_quote_") == true)) {
            Button(onClick = { scope.launch { controller.refreshQuote() } }, enabled = !isProcessing,
                modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Refresh exchange rate") }
            return@Column
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 16.dp,
                    vertical = if (usesCompactPresentation) 0.dp else 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(
                if (usesCompactPresentation) 6.dp else 10.dp,
            ),
        ) {
            PaymentConsent(mobileMoney = selectedMethod?.kind == PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY)
            Button(
                onClick = {
                    if (isStripe) openMethod(selectedMethod, false, card.params())
                    else onConfirm()
                },
                enabled = !isProcessing && if (isStripe) {
                    selectedMethod.source == PaymentSheetSession.PaymentMethod.Source.SAVED || card.valid
                } else controller.canPay,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(cornerRadius.dp),
                contentPadding = ButtonDefaults.ContentPadding,
                colors = ButtonDefaults.buttonColors(
                    disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f),
                    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                ),
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Text(if (isProcessing) "Starting payment" else "Pay ${(quote?.converted ?: session.amount).formatted()}")
            }
        }
    }
}

@Composable
private fun PaymentMethodSection(
    session: PaymentSheetSession,
    selectedPaymentMethodId: String?,
    enabled: Boolean,
    controller: PaymentSheetController,
    onSelect: (String) -> Unit,
    allowPaymentMethodChange: Boolean,
    showTitle: Boolean,
) {
    val selectedMethod = session.paymentMethods.firstOrNull { it.id == selectedPaymentMethodId }
    val attachedMethod = session.paymentMethods.firstOrNull {
        it.kind == PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY && it.source == PaymentSheetSession.PaymentMethod.Source.SAVED
    }
    val newMethod = session.paymentMethods.firstOrNull {
        it.kind == PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY && it.source == PaymentSheetSession.PaymentMethod.Source.NEW
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showTitle) {
            Text("Pay with Mobile Money", style = MaterialTheme.typography.titleMedium)
        }

        if (selectedMethod?.source == PaymentSheetSession.PaymentMethod.Source.SAVED) {
            Surface(
                shape = MaterialTheme.shapes.large,
                tonalElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 16.dp,
                            vertical = if (allowPaymentMethodChange) 16.dp else 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PaymentMethodSummary(selectedMethod, modifier = Modifier.weight(1f))
                    if (allowPaymentMethodChange) {
                        newMethod?.let { method ->
                            IconButton(
                                onClick = { onSelect(method.id) },
                                enabled = enabled,
                            ) {
                                Icon(
                                    Icons.Default.SwapHoriz,
                                    contentDescription = "Change payment method",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            attachedMethod?.let { method ->
                OutlinedButton(
                    onClick = { onSelect(method.id) },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Use", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.size(12.dp))
                    PaymentMethodSummary(method, modifier = Modifier.weight(1f))
                }

                Text(
                    "Use another Mobile Money account",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            MobileMoneyForm(
                controller = controller,
                merchantName = session.merchant.displayName,
            )
        }
    }
}

@Composable
private fun LineItems(
    items: List<PaymentSheetSession.LineItem>,
    expanded: Boolean,
    enabled: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onEditAmount: (String) -> Unit,
) {
    val itemCountLabel = if (items.size == 1) "1 item" else "${items.size} items"
    Surface(
        shape = MaterialTheme.shapes.large,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClick = { onExpandedChange(!expanded) },
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription =
                            "${if (expanded) "Hide" else "Show"} order items, $itemCountLabel"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Order summary", style = MaterialTheme.typography.titleMedium)
                    Text(
                        itemCountLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) {
                        Icons.Default.KeyboardArrowUp
                    } else {
                        Icons.Default.KeyboardArrowDown
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                items.forEach { item ->
                    val amountIsEditable = item.amountSelection != null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (amountIsEditable) {
                                    Modifier
                                        .clickable(
                                            enabled = enabled,
                                            role = Role.Button,
                                            onClick = { onEditAmount(item.id) },
                                        )
                                        .semantics(mergeDescendants = true) {
                                            contentDescription =
                                                "Change amount for ${item.name}, " +
                                                    item.total.formatted()
                                        }
                                } else {
                                    Modifier.semantics(mergeDescendants = true) {}
                                },
                            ),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium)
                            item.quantity?.takeIf { it > 1 }?.let { quantity ->
                                Text(
                                    "Quantity $quantity",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (amountIsEditable) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    Icons.Default.UnfoldMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    item.total.formatted(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            Text(
                                item.total.formatted(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaymentMethodSummary(
    method: PaymentSheetSession.PaymentMethod,
    modifier: Modifier = Modifier,
) {
    val icon = when (method.kind) {
        PaymentSheetSession.PaymentMethod.Kind.STRIPE,
        PaymentSheetSession.PaymentMethod.Kind.ZEBO_WALLET -> Icons.Default.AccountBalanceWallet
        PaymentSheetSession.PaymentMethod.Kind.MOBILE_MONEY -> Icons.Default.PhoneAndroid
    }
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(method.label, style = MaterialTheme.typography.bodyLarge)
            method.detail?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PaymentConsent(mobileMoney: Boolean) {
    val message = if (mobileMoney) {
        "By paying, you authorize this Mobile Money request. " +
            "Approval on your phone may be required."
    } else {
        "By paying, you authorize the amount shown above. " +
            "Your bank may ask you to verify the payment."
    }
    Text(
        message,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = "Payment consent. $message"
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MobileMoneyForm(
    controller: PaymentSheetController,
    merchantName: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MobileMoneyAccountField(
            value = controller.mobileMoneyAccountNumber,
            onValueChange = { value ->
                controller.mobileMoneyAccountNumber = value.filter(Char::isDigit).take(10)
            },
            error = controller.validationMessage(PaymentSheetController.Field.ACCOUNT_NUMBER),
        )

        if (controller.networkSelectorRevealed) {
            MobileMoneyNetworkSelector(controller)
        }

        HorizontalDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Switch) {
                    controller.savePaymentMethod = !controller.savePaymentMethod
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Save for next time", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Pay faster at $merchantName.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = controller.savePaymentMethod,
                onCheckedChange = null,
            )
        }

        if (controller.savePaymentMethod) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Your details", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Used only to save this Mobile Money account. " +
                        "Delivery details stay unchanged.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PaymentTextField(
                value = controller.billingName,
                onValueChange = { controller.billingName = it },
                label = "Full name",
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                error = controller.validationMessage(PaymentSheetController.Field.BILLING_NAME),
            )
            PaymentTextField(
                value = controller.billingPhoneNumber,
                onValueChange = { controller.billingPhoneNumber = it },
                label = "Phone number",
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Phone,
                    imeAction = ImeAction.Next,
                ),
                supportingLabel = "Optional",
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Country")
                Spacer(Modifier.weight(1f))
                Text("Ghana", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PaymentTextField(
                value = controller.billingLine1,
                onValueChange = { controller.billingLine1 = it },
                label = "Street address",
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                error = controller.validationMessage(PaymentSheetController.Field.BILLING_LINE_1),
            )
            PaymentTextField(
                value = controller.billingLine2,
                onValueChange = { controller.billingLine2 = it },
                label = "Apartment, suite, or building",
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                supportingLabel = "Optional",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PaymentTextField(
                    value = controller.billingCity,
                    onValueChange = { controller.billingCity = it },
                    label = "City",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    error = controller.validationMessage(PaymentSheetController.Field.BILLING_CITY),
                )
                PaymentTextField(
                    value = controller.billingRegion,
                    onValueChange = { controller.billingRegion = it },
                    label = "Region",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    error = controller.validationMessage(PaymentSheetController.Field.BILLING_REGION),
                )
            }
            PaymentTextField(
                value = controller.billingPostCode,
                onValueChange = { controller.billingPostCode = it },
                label = "Postal code",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                error = controller.validationMessage(PaymentSheetController.Field.BILLING_POST_CODE),
            )
        }
    }
}

@Composable
private fun MobileMoneyNetworkSelector(controller: PaymentSheetController) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Network",
            style = MaterialTheme.typography.labelLarge,
        )
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PaymentSheetMobileMoneyInput.Network.paymentSheetOptions.forEach { network ->
                MobileMoneyNetworkOption(
                    network = network,
                    selected = controller.mobileMoneyNetwork == network,
                    onSelect = { controller.selectMobileMoneyNetwork(network) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        controller.networkSuggestionHint?.let { hint ->
            Text(
                hint,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        controller.validationMessage(PaymentSheetController.Field.NETWORK)?.let { error ->
            Text(
                error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun MobileMoneyNetworkOption(
    network: PaymentSheetMobileMoneyInput.Network,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val selectedColor = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .height(82.dp)
            .background(
                color = if (selected) {
                    selectedColor.copy(alpha = 0.11f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.64f)
                },
                shape = shape,
            )
            .border(
                width = 1.dp,
                color = if (selected) selectedColor.copy(alpha = 0.34f) else Color.Transparent,
                shape = shape,
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            modifier = Modifier.size(32.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(network.logoResource),
                    contentDescription = null,
                    modifier = Modifier.width(24.dp).height(20.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            network.displayName,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
        )
        Text(
            network.productName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

private val PaymentSheetMobileMoneyInput.Network.logoResource: Int
    get() = when (this) {
        PaymentSheetMobileMoneyInput.Network.MTN -> R.drawable.inttegro_mobile_money_mtn
        PaymentSheetMobileMoneyInput.Network.VODAFONE,
        PaymentSheetMobileMoneyInput.Network.TELECEL ->
            R.drawable.inttegro_mobile_money_telecel
        PaymentSheetMobileMoneyInput.Network.AIRTEL ->
            R.drawable.inttegro_mobile_money_airtel_tigo
    }

@Composable
private fun MobileMoneyAccountField(
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
) {
    SegmentedDigitField(
        value = value,
        onValueChange = onValueChange,
        digitCount = 10,
        label = "Account number",
        helperText = "10 digits",
        error = error,
        keyboardType = KeyboardType.Phone,
        imeAction = ImeAction.Next,
        groupBreaks = setOf(3, 6),
    )
}

@Composable
private fun SegmentedDigitField(
    value: String,
    onValueChange: (String) -> Unit,
    digitCount: Int,
    label: String,
    helperText: String,
    error: String?,
    keyboardType: KeyboardType,
    imeAction: ImeAction,
    groupBreaks: Set<Int> = emptySet(),
    autoFocus: Boolean = false,
) {
    val resolvedDigitCount = digitCount.coerceAtLeast(1)
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val digits = value.filter(Char::isDigit).take(resolvedDigitCount)
    val activeIndex = digits.length.coerceAtMost(resolvedDigitCount - 1)

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            // Wait until the confirmation content is attached before requesting
            // focus so the numeric IME opens with the first empty digit active.
            delay(200)
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(
                error ?: helperText,
                style = MaterialTheme.typography.bodySmall,
                color = if (error == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }

        Box(modifier = Modifier.fillMaxWidth().height(44.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                repeat(resolvedDigitCount) { index ->
                    if (index in groupBreaks) {
                        Spacer(Modifier.width(3.dp))
                    }
                    val digit = digits.getOrNull(index)
                    val active = focused && index == activeIndex
                    val shape = RoundedCornerShape(10.dp)
                    val borderColor = when {
                        active -> MaterialTheme.colorScheme.primary
                        digit != null -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .background(
                                if (digit == null) {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                shape,
                            )
                            .border(if (active) 2.dp else 1.dp, borderColor, shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            digit != null -> Text(
                                digit.toString(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Normal,
                            )
                            active -> Box(
                                Modifier
                                    .width(2.dp)
                                    .height(18.dp)
                                    .background(
                                        MaterialTheme.colorScheme.primary,
                                        RoundedCornerShape(999.dp),
                                    ),
                            )
                            else -> Box(
                                Modifier
                                    .size(4.dp)
                                    .background(
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
                                        RoundedCornerShape(999.dp),
                                    ),
                            )
                        }
                    }
                }
            }

            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics {
                        contentDescription = if (error == null) {
                            "$label, ${digits.length} of $resolvedDigitCount digits entered"
                        } else {
                            "$label. Error: $error"
                        }
                    },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.Transparent),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = imeAction,
                ),
                cursorBrush = SolidColor(Color.Transparent),
                singleLine = true,
            )
        }
    }
}

private fun Typography.withRegularWeights(): Typography = copy(
    displayLarge = displayLarge.copy(fontWeight = FontWeight.Normal),
    displayMedium = displayMedium.copy(fontWeight = FontWeight.Normal),
    displaySmall = displaySmall.copy(fontWeight = FontWeight.Normal),
    headlineLarge = headlineLarge.copy(fontWeight = FontWeight.Normal),
    headlineMedium = headlineMedium.copy(fontWeight = FontWeight.Normal),
    headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Normal),
    titleLarge = titleLarge.copy(fontWeight = FontWeight.Normal),
    titleMedium = titleMedium.copy(fontWeight = FontWeight.Normal),
    titleSmall = titleSmall.copy(fontWeight = FontWeight.Normal),
    bodyLarge = bodyLarge.copy(fontWeight = FontWeight.Normal),
    bodyMedium = bodyMedium.copy(fontWeight = FontWeight.Normal),
    bodySmall = bodySmall.copy(fontWeight = FontWeight.Normal),
    labelLarge = labelLarge.copy(fontWeight = FontWeight.Normal),
    labelMedium = labelMedium.copy(fontWeight = FontWeight.Normal),
    labelSmall = labelSmall.copy(fontWeight = FontWeight.Normal),
)

@Composable
private fun PaymentTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    error: String? = null,
    placeholder: String? = null,
    supportingLabel: String? = null,
) {
    val placeholderContent: (@Composable () -> Unit)? = placeholder?.let { value ->
        { Text(value) }
    }
    val supportingContent: (@Composable () -> Unit)? = when {
        error != null -> ({ Text(error) })
        supportingLabel != null -> ({ Text(supportingLabel) })
        else -> null
    }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholderContent,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = keyboardOptions,
        isError = error != null,
        supportingText = supportingContent,
    )
}

@Composable
private fun InlineFailure(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            message,
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ConfirmationContent(
    state: PaymentSheetController.State.Confirmation,
    controller: PaymentSheetController,
    cornerRadius: Float,
    onRequestNewCode: () -> Unit,
    onSubmitConfirmation: () -> Unit,
) {
    val challenge = state.challenge
    val resendAt = challenge.requestAfter ?: challenge.expiresAt
    val now by produceState(initialValue = Instant.now(), key1 = resendAt) {
        while (true) {
            value = Instant.now()
            delay(1_000)
        }
    }
    val canRequest = resendAt == null || !now.isBefore(resendAt)
    val secondsUntilRequest = resendAt?.epochSecond?.minus(now.epochSecond)?.coerceAtLeast(0)

    Column {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Enter your code", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (challenge.requiresNewCode) {
                        "That code has expired. Ask for a new one to keep going."
                    } else {
                        confirmationPrompt(challenge)
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!challenge.requiresNewCode) {
                SegmentedDigitField(
                    value = controller.confirmationToken,
                    onValueChange = { value ->
                        controller.confirmationToken = value
                            .filter(Char::isDigit)
                            .take(challenge.tokenSize)
                    },
                    digitCount = challenge.tokenSize,
                    label = "Code",
                    helperText = "${challenge.tokenSize} digits",
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                    autoFocus = true,
                    error = controller.validationMessage(
                        PaymentSheetController.Field.CONFIRMATION_TOKEN,
                    ),
                )
            }

            state.failure?.let { InlineFailure(it.message) }

            if (!challenge.requiresNewCode) {
                TextButton(
                    onClick = onRequestNewCode,
                    enabled = !state.isProcessing && canRequest,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        if (canRequest) {
                            "Send a new code"
                        } else {
                            "Send a new code in ${secondsUntilRequest ?: 0}s"
                        },
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Button(
                onClick = if (challenge.requiresNewCode) onRequestNewCode else onSubmitConfirmation,
                enabled = !state.isProcessing && (!challenge.requiresNewCode || canRequest),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(cornerRadius.dp),
            ) {
                if (state.isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Text(
                    when {
                        state.isProcessing && !challenge.requiresNewCode -> "Checking code"
                        challenge.requiresNewCode && canRequest -> "Send new code"
                        challenge.requiresNewCode ->
                            "Send new code in ${secondsUntilRequest ?: 0}s"
                        else -> "Continue"
                    },
                )
            }
        }
    }
}

@Composable
private fun AwaitingResultContent(
    state: PaymentSheetController.State.AwaitingResult,
    cornerRadius: Float,
    onRefreshPayment: () -> Unit,
) {
    val context = LocalContext.current
    var launchFailure by remember(state.action) { mutableStateOf<String?>(null) }
    val expiresAt = when (val action = state.action) {
        is PaymentSheetExternalAction.Redirect -> action.expiresAt
        is PaymentSheetExternalAction.Authorize -> action.expiresAt
        null -> null
    }
    val now by produceState(initialValue = Instant.now(), key1 = expiresAt) {
        while (true) {
            value = Instant.now()
            delay(1_000)
        }
    }
    val actionExpired = expiresAt?.let { !now.isBefore(it) } == true

    Column {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                    contentDescription =
                        "Pay ${state.session.amount.formatted()} to " +
                        state.session.merchant.displayName
                },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    state.session.merchant.displayName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    state.session.amount.formatted(),
                    style = MaterialTheme.typography.headlineLarge,
                )
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                tonalElevation = 2.dp,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (val action = state.action) {
                        is PaymentSheetExternalAction.Redirect -> {
                            Text(
                                "Continue to approve",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                if (actionExpired) {
                                    "This approval link has expired. Check again for an update."
                                } else {
                                    "Complete the secure steps, then return here. " +
                                        "We'll check the result automatically."
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!actionExpired) {
                                Button(
                                    onClick = {
                                        launchFailure = runCatching {
                                            CustomTabsIntent.Builder()
                                                .setShowTitle(true)
                                                .build()
                                                .launchUrl(context, Uri.parse(action.url))
                                        }.exceptionOrNull()?.let {
                                            "A secure browser could not be opened on this device."
                                        }
                                    },
                                ) {
                                    Text("Continue")
                                }
                            }
                        }
                        is PaymentSheetExternalAction.Authorize -> {
                            Text(
                                "Check your phone",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                authorizationInstructions(action, actionExpired),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    "Waiting for your approval",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        null -> {
                            Text("Payment sent", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "We're checking whether your payment went through.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    "Checking your payment",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            launchFailure?.let { InlineFailure(it) }
            state.failure?.let { InlineFailure(it.message) }
        }

        Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            OutlinedButton(
                onClick = onRefreshPayment,
                enabled = !state.isRefreshing,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(cornerRadius.dp),
            ) {
                if (state.isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Text(if (state.isRefreshing) "Checking" else "Check again")
            }
        }
    }
}

private fun authorizationInstructions(
    action: PaymentSheetExternalAction.Authorize,
    expired: Boolean,
): String {
    if (expired) {
        return "The time to approve has ended. Check again for an update."
    }
    val provider = providerDisplayName(action.scheme)
    return if (provider == null) {
        "Approve the payment on your phone. We'll update this screen when you're done."
    } else {
        "Open the $provider prompt on your phone and approve the payment. " +
            "We'll update this screen when you're done."
    }
}

private fun providerDisplayName(scheme: String?): String? = when (scheme?.lowercase()) {
    null, "" -> null
    "mtn", "mtn_mobile_money" -> "MTN Mobile Money"
    "telecel", "vodafone", "telecel_cash" -> "Telecel Cash"
    "airtel", "airteltigo", "airtel_tigo" -> "AirtelTigo Money"
    else -> scheme.replace('_', ' ').replaceFirstChar(Char::uppercase)
}

private fun confirmationPrompt(challenge: PaymentSheetConfirmationChallenge): String {
    val destination = challenge.recipient?.let { " to $it" }.orEmpty()
    val channel = when (challenge.sentVia?.lowercase()) {
        "sms", "text", "text_message" -> " by text message"
        "email" -> " by email"
        else -> ""
    }
    return "We sent a ${challenge.tokenSize}-digit code$channel$destination. " +
        "Enter it below to keep going."
}

private fun String?.toComposeColor(): Color? = this?.let {
    Color(android.graphics.Color.parseColor(it))
}

private fun Color.contrastingForeground(): Color =
    if (luminance() > 0.179f) Color.Black else Color.White

@Preview(name = "Payment sheet", showBackground = true)
@Preview(name = "Payment sheet dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PaymentSheetPreview() {
    MaterialTheme {
        InttegroPaymentSheet(
            configuration = PaymentSheetConfiguration("or_preview"),
            adapter = PreviewPaymentSheetAdapter,
            onResult = {},
            onDismissRequest = {},
        )
    }
}
