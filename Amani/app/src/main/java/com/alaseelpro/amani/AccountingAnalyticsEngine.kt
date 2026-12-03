package com.alaseelpro.amani

import com.alaseelpro.amani.data.local.PosDao
import java.util.Calendar

data class AccountingSnapshot(
    val sales: Double, val purchaseTotal: Double, val expenses: Double,
    val costOfGoods: Double, val grossProfit: Double, val netProfit: Double,
    val marginPercent: Double, val cash: Double, val bank: Double,
    val customerReceivables: Double, val supplierPayables: Double,
    val inventoryAtCost: Double, val vatCollected: Double, val assets: Double,
    val liabilities: Double, val equity: Double, val balanceGap: Double,
    val staleProducts: List<Pair<String, Double>>, val lowStockProducts: List<String>,
    val projectedMonthSales: Double, val projectedMonthProfit: Double,
    val stockoutForecasts: List<Pair<String, Int>>, val overdueCustomers: List<Pair<String, Double>>
)

object AccountingAnalyticsEngine {
    suspend fun calculate(dao: PosDao, fromMs: Long, toMs: Long, pointCode: String = "ALL"): AccountingSnapshot {
        require(fromMs <= toMs) { "بداية الفترة يجب ألا تتجاوز نهايتها" }
        val invoices = dao.getInvoicesBetween(fromMs, toMs).filter { pointCode == "ALL" || it.pointCode == pointCode }
        val purchases = dao.getPurchasesBetween(fromMs, toMs, pointCode)
        val expenses = dao.getExpensesBetween(fromMs, toMs, pointCode)
        val products = dao.getAllProductsOnce()
        val invoiceItems = invoices.flatMap { dao.getInvoiceItems(it.invoiceUuid) }
        val sales = invoices.sumOf { it.total }
        val cogs = invoiceItems.sumOf { item -> item.quantity * item.unitCostAtSale }
        val expenseTotal = expenses.sumOf { it.amount }
        val gross = sales - cogs
        val net = gross - expenseTotal
        val cash = invoices.filter { it.paymentMethod == "CASH" }.sumOf { it.total }
        val bank = invoices.filter { it.paymentMethod == "CARD" }.sumOf { it.total }
        val receivables = dao.getAllCustomersOnce().sumOf { it.balance.coerceAtLeast(0.0) }
        val payables = dao.getAllSuppliersOnce().sumOf { it.balanceOwed.coerceAtLeast(0.0) }
        val inventoryCost = products.sumOf { it.stockQty.coerceAtLeast(0) * it.costPrice.coerceAtLeast(0.0) }
        val vat = invoices.sumOf { it.taxAmount }
        val assets = cash + bank + receivables + inventoryCost
        val liabilities = payables + vat
        val equity = (dao.getSettings()?.openingCapital ?: 0.0) + net
        val cutoff = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000
        val recentInvoices = dao.getInvoices().filter { it.createdAt >= cutoff }
        val recentlySoldIds = recentInvoices.flatMap { dao.getInvoiceItems(it.invoiceUuid) }.mapNotNull { it.productId }.toSet()
        val stale = products.filter { it.stockQty > 0 && it.costPrice > 0.0 && it.productId !in recentlySoldIds }
            .map { it.name to (it.stockQty * it.costPrice) }.sortedByDescending { it.second }
        val low = products.filter { it.isActive && it.stockQty <= it.minStockAlert }.map { it.name }
        val month = monthRange()
        val monthInvoices = dao.getInvoicesBetween(month.first, minOf(System.currentTimeMillis() + 1L, month.second))
            .filter { pointCode == "ALL" || it.pointCode == pointCode }
        val monthItems = monthInvoices.flatMap { dao.getInvoiceItems(it.invoiceUuid) }
        val monthSales = monthInvoices.sumOf { it.total }
        val monthCogs = monthItems.sumOf { it.quantity * it.unitCostAtSale }
        val monthExpenses = dao.getExpensesBetween(month.first, minOf(System.currentTimeMillis() + 1L, month.second), pointCode).sumOf { it.amount }
        val daysElapsed = ((System.currentTimeMillis() - month.first) / 86_400_000L + 1L).coerceAtLeast(1L)
        val daysInMonth = ((month.second - month.first) / 86_400_000L).coerceAtLeast(1L)
        val projectedSales = monthSales / daysElapsed * daysInMonth
        val projectedProfit = (monthSales - monthCogs - monthExpenses) / daysElapsed * daysInMonth
        val soldQtyByProduct = monthItems.filter { it.productId != null }.groupBy { it.productId!! }
            .mapValues { entry -> entry.value.sumOf { it.quantity } }
        val stockout = products.mapNotNull { product ->
            val daily = (soldQtyByProduct[product.productId] ?: 0.0) / daysElapsed
            if (product.stockQty > 0 && daily > 0.0) product.name to kotlin.math.ceil(product.stockQty / daily).toInt() else null
        }.sortedBy { it.second }
        val customerMap = dao.getAllCustomersOnce().associateBy { it.customerId }
        val overdue = dao.getAllCustomerLedgerOnce().groupBy { it.customerId }.mapNotNull { (id, entries) ->
            val customer = customerMap[id] ?: return@mapNotNull null
            val lastEntry = entries.maxByOrNull { it.createdAt } ?: return@mapNotNull null
            if (customer.balance > 0.0 && lastEntry.debit > 0.0 && lastEntry.createdAt < System.currentTimeMillis() - 30L * 86_400_000L) customer.name to customer.balance else null
        }.sortedByDescending { it.second }
        return AccountingSnapshot(sales, purchases.sumOf { it.total }, expenseTotal, cogs, gross, net,
            if (sales > 0.0) net / sales * 100.0 else 0.0, cash, bank, receivables, payables,
            inventoryCost, vat, assets, liabilities, equity, assets - liabilities - equity, stale, low,
            projectedSales, projectedProfit, stockout, overdue)
    }

    fun monthRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis; c.add(Calendar.MONTH, 1); return start to c.timeInMillis
    }
    fun weekRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_WEEK, firstDayOfWeek); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis; c.add(Calendar.DAY_OF_YEAR, 7); return start to c.timeInMillis
    }
    fun dayRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis; c.add(Calendar.DAY_OF_YEAR, 1); return start to c.timeInMillis
    }
}
