package com.alaseelpro.amani.util

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.CustomerLedgerEntity
import com.alaseelpro.amani.data.local.InvoiceEntity
import com.alaseelpro.amani.data.local.InvoiceItemEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Creates Arabic WhatsApp messages and opens the wa.me deep link for a Saudi mobile.
 * No message is sent automatically; WhatsApp opens with the text ready for review.
 */
object WhatsAppHelper {
    fun shareInvoice(
        context: Context,
        storeName: String,
        invoice: InvoiceEntity,
        items: List<InvoiceItemEntity>
    ) {
        val message = buildInvoiceMessage(storeName, invoice, items)
        openWhatsApp(context, invoice.customerPhone, message)
    }

    fun shareCustomerStatement(
        context: Context,
        customer: CustomerEntity,
        entries: List<CustomerLedgerEntity>
    ) {
        val message = buildCustomerStatementMessage(customer, entries)
        openWhatsApp(context, customer.phone, message)
    }

    fun buildInvoiceMessage(
        storeName: String,
        invoice: InvoiceEntity,
        items: List<InvoiceItemEntity>
    ): String = buildString {
        appendLine("🧾 *${storeName.ifBlank { "أرجوان الخير" }}*")
        appendLine("*فاتورة مبيعات رقم: ${invoice.invoiceNumber}*")
        appendLine("التاريخ: ${date(invoice.createdAt)}")
        appendLine("العميل: ${invoice.customerName}")
        appendLine("طريقة الدفع: ${paymentLabel(invoice.paymentMethod)}")
        appendLine()
        appendLine("*الأصناف:*")
        items.forEachIndexed { index, item ->
            appendLine("${index + 1}. ${item.itemName}")
            appendLine("   ${number(item.quantity)} × ${money(item.unitPrice)} = ${money(item.lineTotal)} ر.س")
        }
        appendLine()
        appendLine("المجموع الفرعي: ${money(invoice.subtotal)} ر.س")
        appendLine("الخصم: ${money(invoice.discount)} ر.س")
        appendLine("*الإجمالي: ${money(invoice.total)} ر.س*")
        appendLine()
        append("شكراً لتعاملكم معنا.")
    }.trim()

    fun buildCustomerStatementMessage(
        customer: CustomerEntity,
        entries: List<CustomerLedgerEntity>
    ): String = buildString {
        appendLine("📒 *كشف حساب العميل*")
        appendLine("العميل: ${customer.name}")
        appendLine("التاريخ: ${date(System.currentTimeMillis())}")
        appendLine()
        appendLine("*آخر الحركات:*")
        val latest = entries.sortedWith(compareByDescending<CustomerLedgerEntity> { it.createdAt }.thenByDescending { it.ledgerId }).take(10)
        if (latest.isEmpty()) {
            appendLine("لا توجد حركات مسجلة.")
        } else {
            latest.forEachIndexed { index, entry ->
                val kind = if (entry.debit > 0.0) "مدين" else "دائن"
                val amount = if (entry.debit > 0.0) entry.debit else entry.credit
                appendLine("${index + 1}. ${entry.description} — ${date(entry.createdAt)}")
                appendLine("   ${kind}: ${money(amount)} ر.س | الرصيد: ${money(entry.balanceAfter)} ر.س")
                entry.note?.takeIf { it.isNotBlank() }?.let { appendLine("   ملاحظة: $it") }
            }
        }
        appendLine()
        append("*الرصيد المستحق حالياً: ${money(customer.balance)} ر.س*")
    }.trim()

    private fun openWhatsApp(context: Context, rawPhone: String?, message: String) {
        val phone = normalizeSaudiMobile(rawPhone)
        val url = "https://wa.me/$phone?text=${Uri.encode(message)}"
        val uri = Uri.parse(url)
        val packages = listOf("com.whatsapp", "com.whatsapp.w4b")
        var lastError: Throwable? = null

        for (packageName in packages) {
            val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(packageName)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (error: ActivityNotFoundException) {
                lastError = error
            }
        }

        val browserIntent = Intent(Intent.ACTION_VIEW, uri)
        if (context !is Activity) browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(browserIntent)
        } catch (error: Exception) {
            throw IllegalStateException("تعذر فتح واتساب أو رابط المشاركة", error)
        }
    }

    private fun normalizeSaudiMobile(raw: String?): String {
        require(!raw.isNullOrBlank()) { "رقم جوال العميل غير مسجل" }
        val digits = buildString {
            raw.forEach { char ->
                val digit = Character.digit(char, 10)
                if (digit >= 0) append(digit)
            }
        }
        val normalized = when {
            digits.startsWith("00966") -> digits.removePrefix("00")
            digits.startsWith("966") -> digits
            digits.startsWith("05") && digits.length == 10 -> "966" + digits.drop(1)
            digits.startsWith("5") && digits.length == 9 -> "966$digits"
            else -> digits
        }
        require(Regex("^9665\\d{8}$").matches(normalized)) {
            "رقم العميل غير صحيح؛ أدخل رقم جوال سعودي بصيغة 05xxxxxxxx"
        }
        return normalized
    }

    private fun paymentLabel(method: String): String = when (method) {
        "CASH" -> "نقدي"
        "CARD" -> "شبكة"
        "CREDIT" -> "آجل"
        else -> method
    }

    private fun date(value: Long): String =
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale("ar", "SA")).format(Date(value))

    private fun money(value: Double): String = String.format(Locale.US, "%,.2f", value)

    private fun number(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)
}
