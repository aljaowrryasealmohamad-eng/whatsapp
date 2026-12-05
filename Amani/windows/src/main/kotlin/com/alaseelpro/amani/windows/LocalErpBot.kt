package com.alaseelpro.amani.windows

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DecimalFormat

internal class LocalErpBotEngine(private val business: WindowsBusinessRepository) {
    fun answer(rawQuestion: String): String {
        val q = rawQuestion.trim()
        if (q.isBlank()) return "اكتب سؤالك أولاً."
        val normalized = q.lowercase()
        return when {
            listOf("مبيعات", "البيع", "الأرباح", "الربح", "الصافي").any(normalized::contains) -> {
                if (RoleConfig.IS_BRANCH_APP) {
                    val sales = business.invoices().sumOf { (it["total"] as? Number)?.toDouble() ?: 0.0 }
                    "إجمالي فواتير هذه النقطة محلياً: ${money(sales)}. لا أعرض ميزانية أو بيانات فروع أخرى من النسخة الفرعية."
                } else {
                    val totals = business.accountingTotals(0L, Long.MAX_VALUE)
                    "ملخص النظام المحلي: المبيعات ${money(totals["sales"] ?: 0.0)}، تكلفة البضاعة ${money(totals["cost"] ?: 0.0)}، المصروفات ${money(totals["expenses"] ?: 0.0)}، وصافي الربح التشغيلي ${money(totals["netProfit"] ?: 0.0)}."
                }
            }
            listOf("مخزون", "نفاد", "كمية", "الأصناف").any(normalized::contains) -> {
                val products = business.products()
                val low = products.filter {
                    val stock = (it["stockQty"] as? Number)?.toInt() ?: 0
                    val min = (it["minStockAlert"] as? Number)?.toInt() ?: 0
                    stock <= min
                }
                if (low.isEmpty()) "لا توجد أصناف عند حد التنبيه حالياً. عدد الأصناف النشطة: ${products.size}."
                else "الأصناف التي بلغت حد التنبيه (${low.size}): " + low.take(12).joinToString("، ") {
                    "${it["name"]} (${it["stockQty"]})"
                }
            }
            listOf("عميل", "العملاء", "مديون", "ذمم", "تحصيل").any(normalized::contains) -> {
                val rows = business.customers()
                val total = rows.sumOf { (it["balance"] as? Number)?.toDouble() ?: 0.0 }
                val overdue = rows.filter { ((it["balance"] as? Number)?.toDouble() ?: 0.0) > 0.0 }
                    .sortedByDescending { (it["balance"] as? Number)?.toDouble() ?: 0.0 }
                "إجمالي أرصدة العملاء: ${money(total)}. عدد العملاء ذوي الأرصدة المستحقة: ${overdue.size}. الأعلى رصيداً: " +
                    overdue.take(5).joinToString("، ") { "${it["name"]}: ${money((it["balance"] as? Number)?.toDouble() ?: 0.0)}" }
            }
            listOf("مورد", "الموردين", "مشتريات", "تكلفة").any(normalized::contains) -> {
                if (!business.canSeeCost()) "هذه البيانات محجوبة لأن صلاحية المشتريات والتكلفة غير ممنوحة لهذه النقطة."
                else {
                    val suppliers = business.suppliers()
                    val owed = suppliers.sumOf { (it["balanceOwed"] as? Number)?.toDouble() ?: 0.0 }
                    "عدد الموردين: ${suppliers.size}. إجمالي المستحق للموردين: ${money(owed)}."
                }
            }
            listOf("ضريبة", "الضريبة", "vat").any(normalized::contains) -> {
                val s = business.settings()
                val enabled = (s["isTaxEnabled"] as? Number)?.toInt() == 1
                "الضريبة ${if (enabled) "مفعّلة" else "متوقفة"}، والنسبة المحفوظة ${s["taxRate"] ?: 0}%."
            }
            listOf("طريقة", "كيف", "استخدم", "فاتورة").any(normalized::contains) ->
                "لإصدار فاتورة: افتح نقطة البيع، اختر العميل، أضف الأصناف بالبحث أو الباركود، حدد طريقة الدفع، ثم احفظ. البيع الآجل يحدّث رصيد العميل ويخضع لحد الائتمان."
            else -> "أستطيع الإجابة من قاعدة البيانات المحلية عن المبيعات، المخزون، العملاء، المشتريات والضريبة. لا أستخدم الإنترنت ولا أرسل بياناتك إلى خدمة خارجية."
        }
    }

    private fun money(value: Double) = DecimalFormat("#,##0.00").format(value) + " ر.س"
}

@Composable
internal fun LocalErpBotDialog(business: WindowsBusinessRepository, onDismiss: () -> Unit) {
    val engine = remember(business) { LocalErpBotEngine(business) }
    val messages = remember { mutableStateListOf("المساعد المحلي: اسألني عن بيانات النظام أو طريقة استخدامه.") }
    var prompt by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("المساعد المحلي — يعمل دون إنترنت", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F7FA))) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 420.dp).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(messages) { message -> Text(message, color = Color(0xFF24364D)) }
                    }
                }
                OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("اكتب سؤالك") })
            }
        },
        confirmButton = {
            Button(onClick = {
                if (prompt.isNotBlank()) {
                    val question = prompt.trim()
                    messages.add("أنت: $question")
                    messages.add("المساعد: " + runCatching { engine.answer(question) }.getOrElse { "تعذر قراءة البيانات: ${it.message}" })
                    prompt = ""
                }
            }) { Text("إرسال") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}
