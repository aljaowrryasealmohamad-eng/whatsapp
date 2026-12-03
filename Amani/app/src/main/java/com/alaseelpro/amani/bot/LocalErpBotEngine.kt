package com.alaseelpro.amani.bot

import com.alaseelpro.amani.BuildConfig
import com.alaseelpro.amani.AccountingAnalyticsEngine
import com.alaseelpro.amani.data.local.PosDao
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class BotActionTarget {
    NONE, OPEN_POS, OPEN_CUSTOMERS, OPEN_INVOICES, OPEN_INVENTORY, OPEN_PURCHASES, OPEN_SETTINGS
}

data class BotReply(
    val text: String,
    val quickActions: List<Pair<String, BotActionTarget>> = emptyList(),
    val suggestedFollowUps: List<String> = emptyList()
)

fun normalizeArabic(value: String): String =
    value.lowercase(Locale.ROOT)
        .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
        .replace(Regex("[أإآٱ]"), "ا")
        .replace('ة', 'ه')
        .replace('ى', 'ي')
        .replace(Regex("\\s+"), " ")
        .trim()

class LocalErpBotEngine(private val dao: PosDao) {
    private fun money(value: Double): String = String.format(Locale.US, "%,.2f ر.س", value)
    private fun has(text: String, vararg words: String): Boolean = words.any { text.contains(normalizeArabic(it)) }

    private fun todayRange(): Pair<Long, Long> {
        val calendar = Calendar.getInstance()
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val start = calendar.timeInMillis
        calendar.add(Calendar.DAY_OF_MONTH, 1)
        return start to calendar.timeInMillis
    }

    private fun actions(vararg items: Pair<String, BotActionTarget>) = items.toList()

    suspend fun answer(question: String): BotReply {
        val q = normalizeArabic(question)
        if (q.isBlank()) return BotReply("اكتب سؤالك وسأبحث في بيانات النظام المحلية.")

        val settings = dao.getSettings()
        val canSeeCost = !BuildConfig.IS_BRANCH_APP || settings?.canAccessPurchases == true
        val purchaseAllowed = canSeeCost
        val isMainPoint = !BuildConfig.IS_BRANCH_APP && settings?.isMainPoint == true

        if (!purchaseAllowed && has(q, "مورد", "موردين", "مشتريات", "مستحقات", "تكلفة الشراء", "سعر الشراء", "هامش الربح", "الربح التقديري", "صافي الربح", "الارباح", "الأرباح")) {
            return BotReply(
                "بيانات المشتريات والموردين وتكلفة الشراء والأرباح التقديرية مقيدة بصلاحية الجوال الرئيسي، ولم يمنح هذا الفرع الإذن.",
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY),
                listOf("ملخص اليوم", "نواقص المخزون", "ديون العملاء")
            )
        }
        if (!isMainPoint && has(q, "مبيعات الفروع", "مقارنة الفروع", "مقارنه الفروع")) {
            return BotReply(
                "مقارنة مبيعات الفروع متاحة من تطبيق الجوال الرئيسي فقط.",
                actions("فتح الإعدادات" to BotActionTarget.OPEN_SETTINGS),
                listOf("ملخص اليوم")
            )
        }

        if (has(q, "ملخص اليوم", "مبيعات اليوم", "كم بعنا", "اجمالي اليوم", "فواتير اليوم", "المبيعات اليوم")) {
            val (start, end) = todayRange()
            val invoices = dao.getInvoicesBetween(start, end)
            val cash = invoices.filter { it.paymentMethod == "CASH" }.sumOf { it.total }
            val card = invoices.filter { it.paymentMethod == "CARD" || it.paymentMethod == "MADA" || it.paymentMethod == "BANK_TRANSFER" }.sumOf { it.total }
            val credit = invoices.filter { it.paymentMethod == "CREDIT" }.sumOf { it.total }
            val total = invoices.sumOf { it.total }
            return BotReply(
                "ملخص مبيعات اليوم من قاعدة البيانات المحلية:\n" +
                    "• إجمالي المبيعات: ${money(total)}\n" +
                    "• عدد الفواتير: ${invoices.size}\n" +
                    "• نقدي: ${money(cash)}\n" +
                    "• شبكة/تحويل: ${money(card)}\n" +
                    "• آجل: ${money(credit)}",
                actions("فتح السجل المحلي" to BotActionTarget.OPEN_INVOICES, "فتح البيع اليدوي" to BotActionTarget.OPEN_POS),
                listOf("نواقص المخزون", "ديون العملاء")
            )
        }

        if (has(q, "نواقص", "مخزون منخفض", "اصناف منخفضه", "الاصناف الناقصه", "طلبية شراء")) {
            val low = dao.getAllProductsOnce().filter { it.isActive && it.stockQty <= it.minStockAlert }
                .sortedBy { it.stockQty }
            val body = if (low.isEmpty()) "لا توجد أصناف نشطة وصلت إلى حد التنبيه في المخزون."
            else low.take(20).joinToString("\n") { "• ${it.name}: المتوفر ${it.stockQty}، حد التنبيه ${it.minStockAlert}" } +
                if (low.size > 20) "\nويوجد ${low.size - 20} صنفاً إضافياً." else ""
            return BotReply(
                "الأصناف التي تحتاج مراجعة أو طلبية شراء:\n$body",
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY) +
                    if (purchaseAllowed) actions("فتح المشتريات" to BotActionTarget.OPEN_PURCHASES) else emptyList(),
                listOf("اعرض سعر صنف محدد", "ملخص اليوم")
            )
        }

        if (has(q, "ديون العملاء", "ارصده العملاء", "اجمالي الديون", "العملاء المتجاوزين", "حد الائتمان")) {
            val customers = dao.getAllCustomersOnce()
            val total = customers.sumOf { it.balance }
            val exceeded = customers.filter { it.creditLimit > 0.0 && it.balance > it.creditLimit }
                .sortedByDescending { it.balance - it.creditLimit }
            val list = if (exceeded.isEmpty()) "لا يوجد عملاء تجاوزوا حد الائتمان."
            else exceeded.take(15).joinToString("\n") { "• ${it.name}: ${money(it.balance)} (الحد ${money(it.creditLimit)})" }
            return BotReply(
                "ملخص أرصدة العملاء:\n• إجمالي المستحقات: ${money(total)}\n• عدد العملاء: ${customers.size}\n• المتجاوزون لحد الائتمان: ${exceeded.size}\n$list",
                actions("فتح حسابات العملاء" to BotActionTarget.OPEN_CUSTOMERS),
                listOf("ابحث عن عميل باسمه", "ملخص اليوم")
            )
        }

        if (purchaseAllowed && has(q, "مستحقات الموردين", "ارصده الموردين", "ديون الموردين")) {
            val suppliers = dao.getAllSuppliersOnce()
            val total = suppliers.sumOf { it.balanceOwed }
            val due = suppliers.filter { it.balanceOwed > 0.0 }.sortedByDescending { it.balanceOwed }
            val body = if (due.isEmpty()) "لا توجد مستحقات مسجلة للموردين."
            else due.take(15).joinToString("\n") { "• ${it.name}: ${money(it.balanceOwed)}" }
            return BotReply(
                "مستحقات الموردين من قاعدة البيانات:\n• الإجمالي: ${money(total)}\n• عدد الموردين المستحق لهم: ${due.size}\n$body",
                actions("فتح المشتريات والموردين" to BotActionTarget.OPEN_PURCHASES),
                listOf("إجمالي المشتريات", "ابحث عن مورد باسمه")
            )
        }

        if (purchaseAllowed && has(q, "اجمالي المشتريات", "المشتريات", "فواتير الشراء")) {
            val purchases = dao.getAllPurchasesOnce()
            val total = purchases.sumOf { it.total }
            return BotReply(
                "ملخص المشتريات المسجلة:\n• إجمالي قيمة المشتريات: ${money(total)}\n• عدد الفواتير: ${purchases.size}\n• المستحقات الحالية للموردين: ${money(dao.getAllSuppliersOnce().sumOf { it.balanceOwed })}",
                actions("فتح المشتريات والموردين" to BotActionTarget.OPEN_PURCHASES),
                listOf("مستحقات الموردين", "ابحث عن مورد باسمه")
            )
        }

        if (canSeeCost && has(q, "هامش الربح", "الربح التقديري", "ارباح تقديريه", "صافي الربح", "الارباح", "الأرباح")) {
            val invoiceItems = dao.getAllInvoiceItemsOnce()
            val knownCostItems = invoiceItems.filter { it.unitCostAtSale > 0.0 }
            val grossProfit = knownCostItems.sumOf { it.lineTotal - (it.quantity * it.unitCostAtSale) }
            val operatingExpenses = dao.getExpensesBetween(0L, System.currentTimeMillis() + 1L).sumOf { it.amount }
            val netProfit = grossProfit - operatingExpenses
            return BotReply(
                "صافي الربح التقديري من البنود ذات التكلفة المسجلة بعد المصروفات التشغيلية: ${money(netProfit)}.\nالربح الإجمالي قبل المصروفات: ${money(grossProfit)}، والمصروفات: ${money(operatingExpenses)}. البنود القديمة التي لم يُسجل لها سعر تكلفة وقت البيع غير داخلة في الحساب.",
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY, "فتح المشتريات" to BotActionTarget.OPEN_PURCHASES),
                listOf("ملخص اليوم", "إجمالي المشتريات")
            )
        }


        if (has(q, "توقع المبيعات", "توقع الربح", "نفاد المخزون", "الاصناف الراكده", "الركود", "العملاء المتاخرين")) {
            if (!canSeeCost) {
                return BotReply(
                    "تحليلات الأرباح وقيمة المخزون بالتكلفة مقيدة بصلاحية المشتريات في الجوال الرئيسي. يمكنني عرض ملخص المبيعات والنواقص فقط.",
                    actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY),
                    listOf("ملخص اليوم", "نواقص المخزون")
                )
            }
            val month = AccountingAnalyticsEngine.monthRange()
            val snapshot = AccountingAnalyticsEngine.calculate(dao, month.first, month.second, if (BuildConfig.IS_BRANCH_APP) settings?.pointCode ?: "ALL" else "ALL")
            val stockouts = snapshot.stockoutForecasts.take(8).joinToString("\n") { "• " + it.first + ": نحو " + it.second + " يوم" }.ifBlank { "لا توجد بيانات بيع كافية لحساب نفاد متوقع." }
            val stale = snapshot.staleProducts.take(8).joinToString("\n") { "• " + it.first + ": " + money(it.second) }.ifBlank { "لا توجد أصناف راكدة مسجلة حالياً." }
            val overdue = snapshot.overdueCustomers.take(8).joinToString("\n") { "• " + it.first + ": " + money(it.second) }.ifBlank { "لا توجد ذمم متأخرة وفق آخر حركة دفترية." }
            return BotReply(
                "توقع نهاية الشهر وفق متوسط المبيعات اليومي: " + money(snapshot.projectedMonthSales) +
                    "\nصافي الربح المتوقع: " + money(snapshot.projectedMonthProfit) +
                    "\nأيام نفاد متوقعة:\n" + stockouts +
                    "\nالأصناف الراكدة وقيمتها بالتكلفة:\n" + stale +
                    "\nالعملاء المتأخرون:\n" + overdue,
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY, "فتح السجل المحلي" to BotActionTarget.OPEN_INVOICES),
                listOf("صافي الربح", "نواقص المخزون", "ديون العملاء")
            )
        }

        if (isMainPoint && has(q, "مبيعات الفروع", "مقارنه الفروع", "الفروع اليوم", "مبيعات كل فرع")) {
            val (start, end) = todayRange()
            val invoices = dao.getInvoicesBetween(start, end)
            val branches = dao.getAllBranchesOnce()
            val body = if (branches.isEmpty()) "لا توجد فروع مسجلة للمقارنة."
            else branches.joinToString("\n") { branch ->
                val total = invoices.filter { it.pointCode == branch.pointCode }.sumOf { it.total }
                val lastSync = if (branch.lastSyncAt > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(branch.lastSyncAt)) else "لم يتصل بعد"
                "• ${branch.pointCode} - ${branch.branchName}: ${money(total)} | آخر اتصال: $lastSync"
            }
            return BotReply(
                "مبيعات الفروع اليوم:\n$body",
                actions("فتح الإعدادات والفروع" to BotActionTarget.OPEN_SETTINGS),
                listOf("ملخص اليوم")
            )
        }

        if (has(q, "طابعه", "الطابعه", "ربط طابعه", "طابعات", "بلوتوث", "واي فاي", "wifi", "9100", "طباعة", "system print")) {
            return BotReply(
                "ربط الطابعة:\n1. افتح الإعدادات ثم إعدادات الطابعة.\n2. اختر Bluetooth للطابعة الحرارية القريبة، أو Wi‑Fi وأدخل عنوان IP والمنفذ (9100 افتراضياً)، أو Wi‑Fi Direct للاتصال المباشر.\n3. لطباعة A4 اختر طباعة النظام (System Print) وحدد الطابعة من نافذة أندرويد.\n4. احفظ الإعدادات ثم نفّذ اختبار الطباعة.",
                actions("فتح إعدادات الطابعة" to BotActionTarget.OPEN_SETTINGS),
                listOf("كيف أربط فرعاً جديداً؟", "كيف أستخرج كشف حساب PDF؟")
            )
        }

        if (has(q, "ربط الفروع", "ربط فرع", "tailscale", "تايل سكيل", "qr", "رمز qr", "القناه")) {
            return BotReply(
                "ربط الفروع:\n1. من الجوال الرئيسي افتح الإعدادات وأنشئ/فعّل قناة المزامنة.\n2. أضف الفرع من شاشة إدارة الفروع واعرض رمز QR الخاص به.\n3. من تطبيق الفرع امسح الرمز واحتفظ باتصال الشبكة المطلوب.\n4. عند استخدام Tailscale تأكد أن الجهازين متصلان بالشبكة نفسها وأن عنوان الخادم قابل للوصول، ثم اختبر الاتصال وابدأ المزامنة.\nلا تشارك مفتاح القناة أو رمز النقل مع أي شخص.",
                actions("فتح الإعدادات" to BotActionTarget.OPEN_SETTINGS),
                listOf("كيف أربط طابعة؟", "ملخص اليوم")
            )
        }

        if (has(q, "كشف حساب", "كشف الحساب", "pdf", "بي دي اف", "a4")) {
            return BotReply(
                "استخراج كشف حساب A4 PDF:\n1. افتح شاشة العملاء.\n2. اختر العميل المطلوب وافتح كشف الحساب.\n3. اختر نوع الكشف من الخيارات الأربعة: الكل (جميع العمليات)، الآجل فقط، الشبكة/التحويل فقط، أو النقد فقط.\n4. اختر تصدير PDF بمقاس A4 ثم احفظ الملف أو شاركه.",
                actions("فتح حسابات العملاء" to BotActionTarget.OPEN_CUSTOMERS),
                listOf("ديون العملاء", "ابحث عن عميل باسمه")
            )
        }

        if (has(q, "الحفظ الدائم", "النسخ الاحتياطي", "استعاده", "استعادة", "اعاده تثبيت", "arjwan_master")) {
            return BotReply(
                "الحفظ الدائم والاستعادة:\n1. في الجوال الرئيسي فعّل إذن «الوصول إلى جميع الملفات» من بطاقة الحفظ الدائم أعلى التطبيق.\n2. يحفظ النظام نسخة محدثة تلقائياً في Documents/ArjwanAlkhair/arjwan_master.db بعد العمليات الناجحة.\n3. بعد إعادة تثبيت التطبيق، امنحه الإذن نفسه؛ سيتعرّف على الملف السليم ويستعيد قاعدة البيانات قبل فتحها في Room.\nالتطبيق الفرعي لا ينفذ النسخ الدائم الخاص بالجوال الرئيسي.",
                actions("فتح الإعدادات" to BotActionTarget.OPEN_SETTINGS),
                listOf("ملخص اليوم", "ديون العملاء")
            )
        }

        if (has(q, "باركود", "مسح صنف", "قارئ الباركود", "ماسح الفاتوره", "ماسح ضوئي", "سكانر")) {
            val purchaseScanner = has(q, "فاتوره", "الفاتوره", "مشتريات")
            return BotReply(
                if (purchaseScanner) "لمسح صورة فاتورة مشتريات: افتح المخزون ثم المشتريات والموردين، وابدأ فاتورة جديدة، ثم استخدم زر الماسح/إرفاق صورة الفاتورة قبل الحفظ."
                else "لمسح باركود صنف: افتح المخزون واضغط أيقونة مسح الباركود، ثم اسمح باستخدام الكاميرا عند الطلب. سيبحث النظام عن الصنف محلياً.",
                actions(if (purchaseScanner && purchaseAllowed) "فتح المشتريات" to BotActionTarget.OPEN_PURCHASES else "فتح المخزون" to BotActionTarget.OPEN_INVENTORY),
                listOf("نواقص المخزون", "اعرض سعر صنف")
            )
        }

        val customers = dao.getAllCustomersOnce()
        val customer = customers
            .filter { it.name.isNotBlank() && q.contains(normalizeArabic(it.name)) }
            .maxByOrNull { normalizeArabic(it.name).length }
        if (customer != null) {
            return BotReply(
                "بيانات العميل ${customer.name}:\n• الرصيد المستحق: ${money(customer.balance)}\n• حد الائتمان: ${money(customer.creditLimit)}\n• الهاتف: ${customer.phone?.takeIf { it.isNotBlank() } ?: "غير مسجل"}",
                actions("فتح حسابات العملاء" to BotActionTarget.OPEN_CUSTOMERS),
                listOf("ديون العملاء", "ملخص اليوم")
            )
        }

        val products = dao.getAllProductsOnce()
        val product = products
            .filter { it.name.isNotBlank() && q.contains(normalizeArabic(it.name)) }
            .maxByOrNull { normalizeArabic(it.name).length }
        if (product != null) {
            return BotReply(
                "بيانات الصنف ${product.name}:\n• سعر البيع: ${money(product.price)}\n• الرصيد بالمخزون: ${product.stockQty}\n• حالة الصنف: ${if (product.isActive) "نشط" else "غير نشط"}",
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY),
                listOf("نواقص المخزون", "ملخص اليوم")
            )
        }

        if (purchaseAllowed) {
            val suppliers = dao.getAllSuppliersOnce()
            val supplier = suppliers.filter { it.name.isNotBlank() && q.contains(normalizeArabic(it.name)) }
                .maxByOrNull { normalizeArabic(it.name).length }
            if (supplier != null) {
                return BotReply(
                    "بيانات المورد ${supplier.name}:\n• المستحق: ${money(supplier.balanceOwed)}\n• الهاتف: ${supplier.phone.ifBlank { "غير مسجل" }}",
                    actions("فتح المشتريات والموردين" to BotActionTarget.OPEN_PURCHASES),
                    listOf("مستحقات الموردين", "إجمالي المشتريات")
                )
            }
        } else if (has(q, "مورد", "مشتريات", "مستحقات")) {
            return BotReply(
                "بيانات المشتريات والموردين مقيدة بصلاحية الجوال الرئيسي، ولم يمنح هذا الفرع الإذن.",
                actions("فتح المخزون" to BotActionTarget.OPEN_INVENTORY),
                listOf("ملخص اليوم", "نواقص المخزون")
            )
        }

        return BotReply(
            "أستطيع الإجابة محلياً من بيانات النظام ومساعدتك في خطوات الاستخدام. لم أتعرف على السؤال؛ جرّب أحد الأسئلة المقترحة.",
            actions("البيع اليدوي" to BotActionTarget.OPEN_POS, "العملاء" to BotActionTarget.OPEN_CUSTOMERS, "المخزون" to BotActionTarget.OPEN_INVENTORY),
            listOf("ملخص اليوم", "نواقص المخزون", "ديون العملاء", "كيف أربط طابعة؟")
        )
    }
}
