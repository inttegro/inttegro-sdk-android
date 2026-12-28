package com.inttegro.payments

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.wallet.IsReadyToPayRequest
import com.google.android.gms.wallet.button.ButtonOptions
import com.google.android.gms.wallet.button.PayButton
import com.inttegro.payments.PaymentSheetSession.PaymentMethod

@Composable
internal fun CheckoutPicker(session: PaymentSheetSession, allowChange: Boolean, enabled: Boolean, select: (PaymentMethod, Boolean) -> Unit) {
    val methods = session.pickerMethods(allowChange)
    val more = methods.filter { it.isAdditional }
    val shape = RoundedCornerShape(14.dp)
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    var expanded by rememberSaveable(session.id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Choose a payment method", style = MaterialTheme.typography.titleMedium)
        methods.firstOrNull { it.stripeType == "card" && it.source == PaymentMethod.Source.NEW }?.let {
            val account = it.stripe
            if (account != null && session.amount.value in 1..Int.MAX_VALUE.toLong()) {
                GooglePayOption(account, enabled) { select(it, true) }
            }
        }
        methods.filterNot { it.isAdditional }.forEach { choice ->
            Surface(shape = shape, border = border) { MethodRow(choice, enabled, false) { select(choice, false) } }
        }
        if (more.isNotEmpty()) {
            Surface(shape = shape, border = border) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled, role = Role.Button) { expanded = !expanded }
                            .heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (expanded) "Show fewer methods" else "More payment methods", Modifier.weight(1f))
                        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                    }
                    if (expanded) more.forEach { choice ->
                        HorizontalDivider()
                        MethodRow(choice, enabled, true) { select(choice, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MethodRow(method: PaymentMethod, enabled: Boolean, compact: Boolean, select: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = select)
            .heightIn(min = if (compact) 50.dp else 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(method.label)
            if (method.source == PaymentMethod.Source.SAVED) method.detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
        val logo = when (method.stripeType) {
            "link" -> R.drawable.inttegro_link
            "amazon_pay" -> R.drawable.inttegro_amazon_pay
            "bancontact" -> R.drawable.inttegro_bancontact
            "cashapp" -> R.drawable.inttegro_cashapp
            "eps" -> R.drawable.inttegro_eps
            "ideal" -> R.drawable.inttegro_ideal
            "klarna" -> R.drawable.inttegro_klarna
            "paypal" -> R.drawable.inttegro_paypal
            "revolut_pay" -> R.drawable.inttegro_revolut_pay
            else -> null
        }
        when {
            logo != null -> Image(painterResource(logo), null, Modifier.size(26.dp))
            method.stripeType == null -> listOf(R.drawable.inttegro_mobile_money_mtn,
                R.drawable.inttegro_mobile_money_telecel, R.drawable.inttegro_mobile_money_airtel_tigo)
                .forEach { Image(painterResource(it), null, Modifier.size(22.dp)) }
            else -> Icon(when (method.stripeType) {
                "card" -> Icons.Default.CreditCard
                "mb_way" -> Icons.Default.PhoneAndroid
                else -> Icons.Default.AccountBalance
            }, null)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
    }
}

@Composable
private fun GooglePayOption(account: NativeStripeAccount, enabled: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    if (remember(context) { context.walletCountry() } == null) return
    val request = remember(account) { account.googlePay().createIsReadyToPayRequest(existingPaymentMethodRequired = true) }
    val walletMethods = request.getJSONArray("allowedPaymentMethods").toString()
    var ready by remember(context, account) { mutableStateOf(false) }
    val choose by rememberUpdatedState(onClick)
    DisposableEffect(context, account) {
        var active = true
        runCatching {
            val client = account.walletClient(context)
            val readiness = IsReadyToPayRequest.fromJson(request.toString())
            client.isReadyToPay(readiness).addOnSuccessListener { if (active) ready = it == true }
        }
        onDispose { active = false }
    }
    if (ready) AndroidView(
        modifier = Modifier.fillMaxWidth().height(50.dp),
        factory = { ctx ->
            PayButton(ctx).apply {
                initialize(ButtonOptions.newBuilder().setAllowedPaymentMethods(walletMethods).build())
                setOnClickListener { choose() }
            }
        },
        update = { it.isEnabled = enabled },
    )
}
