package com.alaseelpro.amani

import com.alaseelpro.amani.data.local.PosDao
import java.util.Calendar
import kotlin.math.max

data class AccountingSnapshot(
    val sales: Double,
    val purchaseTotal: Double,
    val expenses: Double,
    val costOfGoods: Double,
    val grossProfit: Double,
    val netProfit: Double,
    val marginPercent: Double,
    val cash: Double,
    val bank: Double,
    val customerReceivables: Double,
    val supplierPayables: Double,
    val inventoryAtCost: Double,
    val vatCollected: Double,
    val assets: Double,
    val liabilities: Double,
    val equity: Double,
    val balanceGap: Double,
    val staleProducts: List<Pair<String, Double>>,
    val lowStockProducts: List<String>
)

object AccountingAnalyticsEngine {
    suspend fun calculate(dao: PosDao, fromMs: Long, toMs: Long, pointCode: String = "ALL"): AccountingSnapshot {
        require(fromMs <= toMs) { "بداية الفترة يجب ألا تتجاوز نهايتها" }
        val invoices = dao.getInvoicesBetween(fromMs, toMs).filter { pointCode == "ALL" || it.pointCode == pointCode }
        val purchases = dao.getPurchasesBetween(fromMs, toMs, pointCode)
        val expenses = dao.getExpensesBetween(fromMs, toMs, pointCode)
        val products = dao.getAllProductsOnce()
        val productMap = products.associateBy { it.productId }
        val invoiceItems = invoices.flatMap { dao.getInvoiceItems(it.invoiceUuid) }
        val sales = invoices.sumOf { it.total }
        val cogs = invoiceItems.sumOf { item ->
            val cost = item.productId?.let(productMap::get)?.costPrice ?: 0.0
            item.quantity * cost
        }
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
        val settings = dao.getSettings()
        val equity = (settings?.openingCapital ?: 0.0) + net
        val stale = products.filter { it.stockQty > 0 && it.costPrice > 0.0 && it.updatedAt < toMs - 14L * 24 * 60 * 60 * 1000 }
            .map { it.name to (it.stockQty * it.costPrice) }.sortedByDescending { it.second }
        val low = products.filter { it.isActive && it.stockQty <= it.minStockAlert }.map { it.name }
        return AccountingSnapshot(
            sales, purchases.sumOf { it.total }, expenseTotal, cogs, gross, net,
            if (sales > 0.0) net / sales * 100.0 else 0.0,
            cash, bank, receivables, payables, inventoryCost, vat, assets, liabilities,
            equity, assets - liabilities - equity, stale, low
        )
    }

    fun monthRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis
        c.add(Calendar.MONTH, 1)
        return start to c.timeInMillis
    }

    fun weekRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_WEEK, firstDayOfWeek); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis
        c.add(Calendar.DAY_OF_YEAR, 7)
        return start to c.timeInMillis
    }

    fun dayRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis
        c.add(Calendar.DAY_OF_YEAR, 1)
        return start to c.timeInMillis
    }
}
