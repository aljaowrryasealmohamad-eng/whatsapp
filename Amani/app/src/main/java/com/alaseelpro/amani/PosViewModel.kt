package com.alaseelpro.amani

import android.app.Application
import android.util.Base64
import java.io.File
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
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import com.alaseelpro.amani.printer.EscPosWifiPrinter
import com.alaseelpro.amani.sync.channel.EncryptedChannelManager
import com.alaseelpro.amani.sync.channel.HttpRelayTransport
import kotlinx.coroutines.Dispatchers
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Locale
import com.alaseelpro.amani.data.local.ProductEntity
import com.alaseelpro.amani.data.local.SupplierEntity
import com.alaseelpro.amani.data.local.PurchaseEntity
import com.alaseelpro.amani.data.local.PurchaseItemEntity
import com.alaseelpro.amani.data.local.PurchaseWithItems
import com.alaseelpro.amani.data.local.SupplierLedgerEntity
import com.alaseelpro.amani.bot.BotReply
import com.alaseelpro.amani.bot.LocalErpBotEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicBoolean

class PosViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = PosDatabase.getInstance(application).posDao()
    val wifiPrinter = EscPosWifiPrinter(application.applicationContext)
    private val isSyncing = AtomicBoolean(false)
    private val syncRequested = AtomicBoolean(false)

    private fun schedulePersistentDatabaseBackup() {
        if (BuildConfig.IS_BRANCH_APP) return
        viewModelScope.launch(Dispatchers.IO) {
            if (DatabaseBackupManager.hasAllFilesAccess()) {
                DatabaseBackupManager.autoSyncToFixedFile(getApplication())
            }
            if (DatabaseBackupManager.hasPersistentTree(getApplication())) {
                DatabaseBackupManager.syncToPersistentMasterFile(getApplication())
            }
        }
    }

    init {
        if (BuildConfig.IS_BRANCH_APP) {
            EncryptedSyncWorker.enqueueImmediateSync(application)
            EncryptedSyncWorker.schedulePeriodicSync(application)
            viewModelScope.launch(Dispatchers.IO) {
                delay(2_000)
                syncNowDirect(silent = true)
                while (isActive) {
                    delay(30_000)
                    // Permission revocations must reach the branch promptly, even when no outbox work exists.
                    syncNowDirect(silent = true)
                }
            }
        }
    }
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

    val suppliers: StateFlow<List<SupplierEntity>> = dao.observeSuppliers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val purchases: StateFlow<List<PurchaseWithItems>> = dao.observePurchasesWithItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val invoices: StateFlow<List<InvoiceEntity>> = dao.observeInvoices()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingInvoiceSyncCount: StateFlow<Int> = dao.observePendingInvoiceCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val pendingSyncCount: StateFlow<Int> = dao.observePendingOutboxCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val customerSummary: StateFlow<CustomerSummary> = dao.observeCustomerSummary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CustomerSummary(0.0, 0, 0))

    fun savePrinterSettings(settings: LocalSettingsEntity, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            val result = runCatching {
                require(settings.paperWidthMm in setOf(
                    LocalSettingsEntity.PAPER_WIDTH_58_MM,
                    LocalSettingsEntity.PAPER_WIDTH_80_MM,
                    LocalSettingsEntity.PAPER_WIDTH_A4_MM
                )) { "مقاس الورق غير صالح" }
                require(settings.printerType in setOf(
                    LocalSettingsEntity.PRINTER_TYPE_BLUETOOTH,
                    LocalSettingsEntity.PRINTER_TYPE_WIFI,
                    LocalSettingsEntity.PRINTER_TYPE_WIFI_DIRECT,
                    LocalSettingsEntity.PRINTER_TYPE_SYSTEM_PRINT
                )) { "نوع اتصال الطابعة غير صالح" }
                check(dao.updateSettings(settings) == 1) { "تعذر حفظ إعدادات الطابعة" }
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun saveProduct(product: ProductEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { dao.upsertProduct(product.copy(name = product.name.trim(), barcode = product.barcode?.trim()?.takeIf { it.isNotEmpty() }, updatedAt = System.currentTimeMillis())) }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun adjustStock(productId: String, delta: Int, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { check(dao.adjustProductStock(productId, delta) == 1) { "تعذر تحديث الكمية؛ تحقق من الصنف والكمية" } }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun deleteProduct(productId: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { check(dao.deleteProduct(productId) == 1) { "الصنف غير موجود" } }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    suspend fun getProductByBarcode(barcode: String): ProductEntity? = dao.getProductByBarcode(barcode)

    fun setSearchQuery(value: String) { searchQuery.value = value.trim() }
    fun setProductSearchQuery(value: String) { productSearchQuery.value = value.trim() }
    fun observeLedger(customerId: String) = dao.observeCustomerLedger(customerId)
    fun observeCustomerInvoices(customerId: String) = dao.observeCustomerInvoices(customerId)
    fun observeBranches() = dao.observeBranches()
    fun observeBranchSalesTotal(pointCode: String) = dao.observeBranchSalesTotal(pointCode)
    fun saveBranch(branch: BranchEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { dao.upsertBranch(branch) }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun deleteBranch(pointCode: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { dao.deleteBranch(pointCode) }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun nextBranchPointCode(branches: List<BranchEntity>): String {
        val usedCodes = branches.map { it.pointCode }.toSet()
        var nextNum = 2
        while (usedCodes.contains("P" + String.format(Locale.US, "%02d", nextNum))) nextNum++
        return "P" + String.format(Locale.US, "%02d", nextNum)
    }

    fun getPairingQrForBranch(branch: BranchEntity): String {
        val current = settings.value ?: error("إعدادات النقطة الرئيسية غير جاهزة")
        check(current.isMainPoint && current.channelId.isNotBlank() && current.channelMasterKey.isNotBlank() &&
            current.transportToken.isNotBlank() && current.transportEndpoint.isNotBlank()) {
            "أنشئ القناة واحفظ عنوان الاتصال أولاً"
        }
        return EncryptedChannelManager.createBranchPairingQr(
            current.channelId, branch.pointCode, branch.branchName, current.channelMasterKey,
            current.transportEndpoint, current.transportToken
        )
    }

    fun rotateChannel(clearExistingBranches: Boolean, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching {
                val current = dao.getSettings() ?: error("إعدادات النقطة الرئيسية غير موجودة")
                check(current.isMainPoint) { "تدوير القناة متاح من النقطة الرئيسية فقط" }
                val rotated = current.copy(
                    channelId = EncryptedChannelManager.createNewChannelId(),
                    channelMasterKey = com.alaseelpro.amani.sync.channel.AesGcmCrypto.generateChannelKeyBase64(),
                    transportToken = EncryptedChannelManager.generateTransportToken()
                )
                dao.rotateChannel(rotated, clearExistingBranches)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun observeSupplierPurchases(supplierId: String) = dao.observeSupplierPurchases(supplierId)
    fun observeSupplierLedger(supplierId: String) = dao.observeSupplierLedger(supplierId)

    fun saveSupplier(name: String, phone: String, notes: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching {
                require(name.isNotBlank()) { "اسم المورد مطلوب" }
                if (BuildConfig.IS_BRANCH_APP) check(dao.getSettings()?.canAccessPurchases == true) { "صلاحية المشتريات والموردين غير ممنوحة لهذا الفرع" }
                val supplier = SupplierEntity(name = name.trim(), phone = phone.trim(), notes = notes.trim())
                check(dao.insertSupplierIfMissing(supplier) != -1L) { "تعذر إضافة المورد" }
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun commitPurchase(
        supplierId: String, supplierInvoiceRef: String,
        lines: List<PurchaseItemEntity>, discount: Double, paymentMethod: String,
        invoiceDate: Long, invoiceImagePath: String,
        onResult: (Result<PurchaseEntity>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val settings = dao.getSettings() ?: error("إعدادات نقطة البيع غير موجودة")
                val supplier = dao.getSupplier(supplierId) ?: error("المورد غير موجود")
                require(lines.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
                val purchaseId = java.util.UUID.randomUUID().toString()
                val now = System.currentTimeMillis()
                val subtotal = lines.sumOf { it.quantity * it.unitCost }
                require(discount.isFinite() && discount >= 0.0 && discount <= subtotal) { "الخصم غير صحيح" }
                val purchase = PurchaseEntity(
                    purchaseUuid = purchaseId,
                    purchaseNumber = "PUR-" + (dao.countPurchasesForPoint(settings.pointCode) + 1).toString().padStart(4, '0'),
                    pointCode = settings.pointCode,
                    supplierInvoiceRef = supplierInvoiceRef.trim(),
                    supplierId = supplier.supplierId,
                    supplierName = supplier.name,
                    paymentMethod = paymentMethod,
                    subtotal = subtotal,
                    discount = discount,
                    total = subtotal - discount,
                    createdAt = now,
                    syncStatus = if (BuildConfig.IS_BRANCH_APP) "PENDING" else "SYNCED",
                    invoiceDate = invoiceDate,
                    invoiceImagePath = invoiceImagePath
                )
                val normalizedItems = lines.map { it.copy(itemUuid = java.util.UUID.randomUUID().toString(), purchaseUuid = purchaseId) }
                val imageFile = invoiceImagePath.takeIf { it.isNotBlank() }?.let { File(getApplication<Application>().filesDir, it) }
                val imageBase64 = imageFile?.takeIf { it.isFile && it.length() in 1..6_000_000 }?.readBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                dao.commitPurchaseAtomically(purchase, normalizedItems, imageBase64)
                purchase
            }
            if (result.isSuccess && BuildConfig.IS_BRANCH_APP) {
                enqueueBranchSyncIfReady()
                syncNowDirect(silent = true)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }


    fun updatePurchase(
        existing: PurchaseEntity,
        lines: List<PurchaseItemEntity>,
        discount: Double,
        paymentMethod: String,
        supplierInvoiceRef: String,
        invoiceDate: Long,
        invoiceImagePath: String,
        onResult: (Result<PurchaseEntity>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val supplier = dao.getSupplier(existing.supplierId) ?: error("المورد غير موجود")
                require(lines.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
                val subtotal = lines.sumOf { it.quantity * it.unitCost }
                require(discount.isFinite() && discount >= 0.0 && discount <= subtotal) { "الخصم غير صحيح" }
                val updated = existing.copy(
                    supplierInvoiceRef = supplierInvoiceRef.trim(),
                    paymentMethod = paymentMethod,
                    subtotal = subtotal,
                    discount = discount,
                    total = subtotal - discount,
                    invoiceDate = invoiceDate,
                    invoiceImagePath = invoiceImagePath,
                    syncStatus = if (BuildConfig.IS_BRANCH_APP) "PENDING" else "SYNCED"
                )
                val normalized = lines.map { it.copy(itemUuid = java.util.UUID.randomUUID().toString(), purchaseUuid = existing.purchaseUuid) }
                val imageFile = invoiceImagePath.takeIf { it.isNotBlank() }?.let { File(getApplication<Application>().filesDir, it) }
                val imageBase64 = imageFile?.takeIf { it.isFile && it.length() in 1..6_000_000 }?.readBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                dao.updatePurchaseAtomically(updated, normalized, imageBase64)
                if (existing.invoiceImagePath.isNotBlank() && existing.invoiceImagePath != invoiceImagePath) {
                    File(getApplication<Application>().filesDir, existing.invoiceImagePath).delete()
                }
                updated
            }
            if (result.isSuccess && BuildConfig.IS_BRANCH_APP) {
                enqueueBranchSyncIfReady()
                syncNowDirect(silent = true)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun commitSupplierPayment(
        supplierId: String, amount: Double, paymentMethod: String, note: String?,
        onResult: (Result<SupplierLedgerEntity>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching { dao.commitSupplierPaymentAtomically(supplierId, amount, paymentMethod, note) }
            if (result.isSuccess && BuildConfig.IS_BRANCH_APP) {
                enqueueBranchSyncIfReady()
                syncNowDirect(silent = true)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun setBranchPurchasesPermission(pointCode: String, allow: Boolean, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching {
                val current = dao.getSettings() ?: error("إعدادات النقطة الرئيسية غير موجودة")
                check(current.isMainPoint && !BuildConfig.IS_BRANCH_APP) { "إدارة صلاحية المشتريات متاحة من الجوال الرئيسي فقط" }
                check(dao.updateBranchPurchasesPermission(pointCode, allow) == 1) { "الفرع غير موجود" }
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }

    fun syncNowDirect(silent: Boolean = false, onResult: (Result<String>) -> Unit = {}) {
        if (!isSyncing.compareAndSet(false, true)) {
            // A new invoice/payment arrived during an active sync; run another
            // pass immediately after the current pass instead of dropping it.
            syncRequested.set(true)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var runAgain: Boolean
                do {
                    syncRequested.set(false)
                    val result = runCatching {
                        EncryptedSyncWorker.syncNow(getApplication())
                        "اكتملت المزامنة المباشرة بنجاح"
                    }.recoverCatching { error ->
                        if (isMainUnavailable(error)) {
                            throw IllegalStateException(
                                "بانتظار اتصال الجوال الرئيسي أو تفعيل Tailscale — ستتم المزامنة تلقائياً فور توفره",
                                error
                            )
                        }
                        throw error
                    }
                    // Silent runs persist sync status in Room without UI messages.
                    if (!silent) kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        onResult(result)
                    }
                    runAgain = syncRequested.getAndSet(false)
                } while (runAgain)
            } finally {
                isSyncing.set(false)
                // Close the small race between the last loop check and releasing
                // the lock: never lose a request that arrived in that interval.
                if (syncRequested.getAndSet(false)) {
                    syncNowDirect(silent = true)
                }
            }
        }
    }

    private fun isMainUnavailable(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is ConnectException || current is SocketTimeoutException) return true
            current = current.cause
        }
        return false
    }

    fun testConnectionToMain(onResult: (Result<String>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val current = dao.getSettings() ?: error("إعدادات الفرع غير موجودة")
                    check(!current.isMainPoint) { "اختبار الاتصال بالرئيسي متاح من الفرع فقط" }
                    check(current.transportEndpoint.isNotBlank()) { "عنوان transportEndpoint غير محفوظ" }
                    check(current.transportToken.isNotBlank() && current.channelId.isNotBlank()) {
                        "بيانات مصادقة القناة ناقصة؛ أعد إقران الفرع"
                    }
                    HttpRelayTransport(current.transportEndpoint, current.transportToken, current.channelId).testConnection()
                }
                "الاتصال بالرئيسي ناجح ✓"
            }
            onResult(result)
        }
    }
    fun saveLocalSettings(settings: LocalSettingsEntity, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { check(dao.updateSettings(settings) == 1) { "تعذر حفظ الإعدادات" } }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }
    suspend fun getLocalSettings(): LocalSettingsEntity? = dao.getSettings()
    suspend fun getInvoiceItems(invoiceUuid: String): List<InvoiceItemEntity> = dao.getInvoiceItems(invoiceUuid)

    private suspend fun enqueueBranchSyncIfReady() {
        if (!BuildConfig.IS_BRANCH_APP) return
        val current = dao.getSettings() ?: return
        if (!current.isMainPoint && current.channelId.isNotBlank() &&
            current.channelMasterKey.isNotBlank() && current.transportEndpoint.isNotBlank() &&
            current.transportToken.isNotBlank()
        ) {
            EncryptedSyncWorker.enqueueImmediateSync(getApplication())
        }
    }

    fun saveCustomer(customerId: String?, name: String, phone: String?, creditLimit: Double, openingBalance: Double, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = runCatching { dao.saveCustomerAtomically(customerId, name, phone, creditLimit, openingBalance) }
            if (result.isSuccess) {
                enqueueBranchSyncIfReady()
                schedulePersistentDatabaseBackup()
            }
            onResult(result)
        }
    }

    fun receivePayment(customerId: String, amount: Double, method: String, note: String?, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            val result = runCatching { dao.saveReceiptAtomically(customerId, amount, method, note) }
            if (result.isSuccess && BuildConfig.IS_BRANCH_APP) {
                enqueueBranchSyncIfReady()
                syncNowDirect(silent = true)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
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
            val result = runCatching {
                dao.commitInvoiceAtomically(
                    customerId = customerId,
                    lines = lines,
                    discount = discount,
                    paymentMethod = paymentMethod,
                    allowCreditLimitOverride = allowCreditLimitOverride
                )
            }
            if (result.isSuccess && BuildConfig.IS_BRANCH_APP) {
                enqueueBranchSyncIfReady()
                syncNowDirect(silent = true)
            }
            if (result.isSuccess) schedulePersistentDatabaseBackup()
            onResult(result)
        }
    }
    suspend fun answerLocalErpBot(question: String): BotReply =
        LocalErpBotEngine(dao).answer(question)

}
