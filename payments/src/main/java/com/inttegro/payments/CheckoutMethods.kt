package com.inttegro.payments

import com.inttegro.payments.PaymentSheetSession.Money
import com.inttegro.payments.PaymentSheetSession.PaymentMethod
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/**
 * Account configuration created and consumed only by the native checkout adapter.
 *
 * @suppress
 */
class NativeStripeAccount private constructor(
    internal val publishableKey: String,
    internal val accountId: String?,
) {
    internal companion object {
        fun parse(source: JSONObject?): NativeStripeAccount? {
            val key = source?.opt("publishable_key") as? String ?: return null
            if (!key.matches(Regex("pk_(test|live)_[A-Za-z0-9]+"))) return null
            val account = if (source.isNull("account_id")) null else source.optString("account_id")
            if (account != null && !account.matches(Regex("acct_[A-Za-z0-9]+"))) return null
            return NativeStripeAccount(key, account)
        }
    }

    /** Returns true when both configurations identify the same account and key. */
    override fun equals(other: Any?) = other is NativeStripeAccount &&
        publishableKey == other.publishableKey && accountId == other.accountId

    /** Hashes the account and key compared by [equals]. */
    override fun hashCode() = 31 * publishableKey.hashCode() + accountId.hashCode()
}

private val names = mapOf(
    "apple_pay" to "Apple Pay",
    "amazon_pay" to "Amazon Pay",
    "google_pay" to "Google Pay",
    "card" to "Card",
    "cashapp" to "Cash App Pay",
    "ideal" to "iDEAL | Wero",
    "link" to "Link",
    "revolut_pay" to "Revolut Pay",
    "mb_way" to "MB WAY",
    "paypal" to "PayPal",
    "sepa_debit" to "SEPA Direct Debit",
    "us_bank_account" to "US bank account",
    "au_becs_debit" to "BECS Direct Debit",
    "bacs_debit" to "Bacs Direct Debit",
    "afterpay_clearpay" to "Afterpay / Clearpay",
    "alipay" to "Alipay",
    "bancontact" to "Bancontact",
    "eps" to "EPS",
    "fpx" to "FPX",
    "blik" to "BLIK",
    "oxxo" to "OXXO",
    "p24" to "Przelewy24",
    "wechat_pay" to "WeChat Pay",
    "mobilepay" to "MobilePay",
    "paynow" to "PayNow",
    "payto" to "PayTo",
    "twint" to "TWINT",
    "upi" to "UPI",
)
private val reserved = setOf(
    "automatic", "direct", "hosted", "hosted_redirect", "stripe", "attached", "choose",
    "type", "constructor", "prototype", "apple_pay", "google_pay",
)
private val concrete = Regex("[a-z][a-z0-9_]{0,63}")
private fun name(type: String) = names[type] ?: type.replace('_', ' ').replaceFirstChar { it.uppercase() }

// Checkout already filtered for merchant, currency and customer country. Match
// hostedPaymentGroups, including a distinct second type when preferred == local.
internal class CheckoutMethods(options: Any?) {
    private val map = options as? JSONObject
    val legacy = map == null
    private fun rule(id: String) = map?.optJSONObject(id)
    private val types = when (options) {
        is JSONArray -> (0 until options.length()).map { options.optString(it) }.distinct()
        is JSONObject -> options.keys().asSequence().filter { rule(it)?.opt("enabled") == true }
            .sortedWith(compareByDescending<String> { rule(it)?.opt("preferred") == true }
                .thenBy { rule(it)?.optInt("rank")?.takeIf { rank -> rank > 0 } ?: Int.MAX_VALUE }
                .thenBy { it }).toList()
        else -> emptyList()
    }.filter { concrete.matches(it) && it !in reserved }

    fun enabled(type: String) = type in types

    fun choices(saved: PaymentMethod?, allowMoMo: Boolean): List<PaymentMethod> {
        val accounts = types.associateWith { NativeStripeAccount.parse(rule(it)?.optJSONObject("stripe")) }
        val eligible = types.filter { if (it == "mobile_money") allowMoMo else accounts[it] != null }
        val local = eligible.firstOrNull { rule(it)?.opt("local") == true }
        val first = eligible.firstOrNull()
        val primary = when {
            local == null -> eligible.take(1)
            local == first -> eligible.take(2)
            local == "mobile_money" && first == "card" -> listOf(local, first)
            else -> listOfNotNull(first, local)
        }
        val savedType = saved?.let { it.stripeType ?: "mobile_money" }
        val choices = buildList {
            if (legacy && allowMoMo && saved != null && savedType == "mobile_money" && savedType !in eligible) add(saved)
            for (type in eligible) {
                val mobile = type == "mobile_money"
                if (saved != null && type == savedType) add(saved.copy(isAdditional = type !in primary, stripe = accounts[type]))
                add(PaymentMethod(
                    id = if (mobile) "new_mobile_money" else "stripe_$type",
                    kind = if (mobile) PaymentMethod.Kind.MOBILE_MONEY else PaymentMethod.Kind.STRIPE,
                    source = PaymentMethod.Source.NEW,
                    label = if (!mobile) name(type)
                        else if (savedType == type) "Use another mobile money number" else "Mobile Money",
                    detail = if (mobile) "MTN MoMo, Telecel Cash, or AirtelTigo Money" else null,
                    stripe = accounts[type],
                    stripeType = type.takeUnless { mobile },
                    isAdditional = type !in primary || type == savedType,
                ))
            }
        }
        return choices.sortedBy { if (it.isAdditional) Int.MAX_VALUE else primary.indexOf(it.stripeType ?: "mobile_money") }
    }

    fun saved(method: JSONObject, type: String): PaymentMethod? {
        val id = method.optString("id")
        if (method.optBoolean("ephemeral") || "_secret_" in id || !id.matches(Regex("pm_[A-Za-z0-9_-]+"))) return null
        val digits = method.optJSONObject("card")?.optString("last4")
        return PaymentMethod(
            id = id, kind = PaymentMethod.Kind.STRIPE, stripeType = type, label = "Saved " + name(type),
            detail = digits?.takeIf { type == "card" && it.matches(Regex("[0-9]{4}")) }?.let { "•••• $it" },
        )
    }
}

internal fun JSONObject.reviewableQuote(total: Money): PaymentSheetSession.MobileMoneyQuote? {
    val quote = optJSONObject("mobile_money_quote") ?: return null
    val original = quote.optJSONObject("invoice_amount") ?: return null
    val amount = quote.optJSONObject("amount") ?: return null
    val expiresAt = runCatching { Instant.parse(quote.optString("expires_at")) }.getOrNull() ?: return null
    val rate = quote.opt("rate") as? String ?: return null
    val id = quote.optString("id")
    val debit = amount.opt("value")
    val invoiceAmount = original.opt("value")
    if ((debit !is Int && debit !is Long) || (invoiceAmount !is Int && invoiceAmount !is Long)) return null
    if (total.currency.equals("GHS", true) || total.value <= 0 ||
        !original.optString("currency").equals(total.currency, true) || original.optLong("value") != total.value ||
        !amount.optString("currency").equals("GHS", true) || amount.optLong("value") <= 0 ||
        !id.matches(Regex("mq_[a-f0-9]{64}")) || !expiresAt.isAfter(Instant.now()) ||
        !rate.matches(Regex("""(?:0|[1-9]\d{0,11})(?:\.\d{1,12})?""")) || rate.none { it in '1'..'9' }
    ) return null
    return PaymentSheetSession.MobileMoneyQuote(id, total, Money(amount.getLong("value"), "GHS"), rate, expiresAt)
}
