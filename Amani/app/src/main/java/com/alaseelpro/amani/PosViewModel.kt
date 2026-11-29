package com.alaseelpro.amani

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.CustomerSummary
import com.alaseelpro.amani.data.local.BranchEntity
import com.alaseelpro.amani.data.local.InvoiceEntity
import com.alaseelpro.amani.data.local.InvoiceLineInput
import com.alaseelpro.amani.data.local.InvoiceItemEntity
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.data.local.PosDatabase
import com.alaseelpro.amani.data.local.ProductEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PosViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = PosDatabase.getInstance(application).posDao()
    private val searchQuery = MutableStateFlow("")
    private val productSearchQuery = MutableStateFlow("")

    val customers: StateFlow<List<CustomerEntity>> = searchQuery
        .flatMapLatest { dao.observeCustomers(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allCustomers: StateFlow<List<CustomerEntity>> = dao.observeCustomers("")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<LocalSettingsEntity?> = dao.observeSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val inventoryProducts: StateFlow<List<ProductEntity>> = dao.observeInventoryProducts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val products: StateFlow<List<ProductEntity>> = productSearchQuery
        .flatMapLatest { dao.observeProducts(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val invoices: StateFlow<List<InvoiceEntity>> = dao.observeInvoices()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val customerSummary: StateFlow<CustomerSummary> = dao.observeCustomerSummary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CustomerSummary(0.0, 0, 0))

    fun savePrinterSettings(settings: LocalSettingsEntity, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            runCatching {
                require(settings.paperWidthMm == 58 || settings.paperWidthMm == 80) { "مقاس الورق غير صالح" }
                check(dao.updateSettings(settings) == 1) { "تعذر حفظ إعدادات الطابعة" }
            }.also(onResult)
        }
    }

    fun saveProduct(product: ProductEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch { runCatching { dao.upsertProduct(product.copy(name = product.name.trim(), barcode = product.barcode?.trim()?.takeIf { it.isNotEmpty() }, updatedAt = System.currentTimeMillis())) }.also(onResult) }
    }

    fun adjustStock(productId: String, delta: Int, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch { runCatching { check(dao.adjustProductStock(productId, delta) == 1) { "تعذر تحديث الكمية؛ تحقق من الصنف والكمية" } }.also(onResult) }
    }

    fun deleteProduct(productId: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch { runCatching { check(dao.deleteProduct(productId) == 1) { "الصنف غير موجود" } }.also(onResult) }
    }

    suspend fun getProductByBarcode(barcode: String): ProductEntity? = dao.getProductByBarcode(barcode)

    fun setSearchQuery(value: String) { searchQuery.value = value.trim() }
    fun setProductSearchQuery(value: String) { productSearchQuery.value = value.trim() }
    fun observeLedger(customerId: String) = dao.observeCustomerLedger(customerId)
    fun observeCustomerInvoices(customerId: String) = dao.observeCustomerInvoices(customerId)
    fun observeBranches() = dao.observeBranches()
    fun observeBranchSalesTotal(pointCode: String) = dao.observeBranchSalesTotal(pointCode)
    fun saveBranch(branch: BranchEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch { runCatching { dao.upsertBranch(branch) }.also(onResult) }
    }
    fun saveLocalSettings(settings: LocalSettingsEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch { runCatching { check(dao.updateSettings(settings) == 1) { "تعذر حفظ الإعدادات" } }.also(onResult) }
    }
    suspend fun getLocalSettings(): LocalSettingsEntity? = dao.getSettings()
    suspend fun getInvoiceItems(invoiceUuid: String): List<InvoiceItemEntity> = dao.getInvoiceItems(invoiceUuid)

    fun saveCustomer(customerId: String?, name: String, phone: String?, creditLimit: Double, openingBalance: Double, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            runCatching { dao.saveCustomerAtomically(customerId, name, phone, creditLimit, openingBalance) }.also(onResult)
        }
    }

    fun receivePayment(customerId: String, amount: Double, method: String, note: String?, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            runCatching { dao.saveReceiptAtomically(customerId, amount, method, note) }.also(onResult)
        }
    }

    fun commitInvoice(
        customerId: String,
        lines: List<InvoiceLineInput>,
        discount: Double,
        paymentMethod: String,
        allowCreditLimitOverride: Boolean,
        onResult: (Result<InvoiceEntity>) -> Unit
    ) {
        viewModelScope.launch {
            runCatching {
                dao.commitInvoiceAtomically(
                    customerId = customerId,
                    lines = lines,
                    discount = discount,
                    paymentMethod = paymentMethod,
                    allowCreditLimitOverride = allowCreditLimitOverride
                )
            }.also(onResult)
        }
    }
}
