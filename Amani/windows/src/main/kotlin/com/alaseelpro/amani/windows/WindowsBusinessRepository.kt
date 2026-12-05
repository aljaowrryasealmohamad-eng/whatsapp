package com.alaseelpro.amani.windows

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.Gson
import java.sql.Connection
import java.sql.Types
import java.util.UUID
import kotlin.math.abs
import kotlin.math.round

internal data class WindowsSaleLine(
    val name: String,
    val quantity: Double,
    val unitPrice: Double,
    val productId: String? = null
)

internal data class WindowsPurchaseLine(
    val itemName: String,
    val quantity: Int,
    val unitCost: Double,
    val productId: String? = null,
    val updateSellingPrice: Boolean = false,
    val sellingPrice: Double = 0.0
)

/**
 * Transactional Windows business operations. SQL table/column names intentionally
 * match the Android Room v16 entities; this class does not alter that schema.
 */
internal class WindowsBusinessRepository(
    private val db: WindowsPosDatabase,
    private val role: String = RoleConfig.APP_ROLE
) {
    private val gson = Gson()
    private val isBranch = role == "branchPos"

    fun settings(): Map<String, Any?> = db.queryRows("SELECT * FROM LocalSettingsEntity WHERE id=1").single()

    fun products(query: String = ""): List<Map<String, Any?>> =
        db.queryRows(
            """SELECT * FROM ProductEntity WHERE isActive=1 AND
               (?='' OR name LIKE '%'||?||'%' OR COALESCE(barcode,'') LIKE '%'||?||'%')
               ORDER BY name COLLATE NOCASE"""
        ) { ps -> ps.setString(1, query.trim()); ps.setString(2, query.trim()); ps.setString(3, query.trim()) }
            .let { rows -> if (isBranch && !canSeeCost()) rows.map { it + mapOf("costPrice" to 0.0) } else rows }

    fun customers(query: String = ""): List<Map<String, Any?>> =
        db.queryRows(
            """SELECT * FROM CustomerEntity WHERE (?='' OR name LIKE '%'||?||'%' OR
               COALESCE(phone,'') LIKE '%'||?||'%') ORDER BY name COLLATE NOCASE"""
        ) { ps -> ps.setString(1, query.trim()); ps.setString(2, query.trim()); ps.setString(3, query.trim()) }

    fun customerLedger(customerId: String): List<Map<String, Any?>> =
        db.queryRows("SELECT * FROM CustomerLedgerEntity WHERE customerId=? ORDER BY createdAt,ledgerId") {
            it.setString(1, customerId)
        }

    fun invoices(customerId: String? = null): List<Map<String, Any?>> =
        if (customerId == null) db.queryRows("SELECT * FROM InvoiceEntity ORDER BY createdAt DESC")
        else db.queryRows("SELECT * FROM InvoiceEntity WHERE customerId=? ORDER BY createdAt DESC") { it.setString(1, customerId) }

    fun suppliers(): List<Map<String, Any?>> =
        if (canSeeCost()) db.queryRows("SELECT * FROM suppliers ORDER BY name COLLATE NOCASE") else emptyList()

    fun purchases(): List<Map<String, Any?>> =
        if (canSeeCost()) db.queryRows("SELECT * FROM purchases ORDER BY createdAt DESC") else emptyList()

    fun purchaseItems(purchaseUuid: String): List<Map<String, Any?>> {
        ensurePurchasesPermission()
        return db.queryRows("SELECT * FROM purchase_items WHERE purchaseUuid=? ORDER BY rowid") { it.setString(1,purchaseUuid) }
    }

    fun supplierLedger(supplierId: String): List<Map<String, Any?>> =
        db.queryRows("SELECT * FROM supplier_ledger WHERE supplierId=? ORDER BY createdAt,ledgerId") {
            it.setString(1, supplierId)
        }

    fun expenses(from: Long = 0L, untilExclusive: Long = Long.MAX_VALUE): List<Map<String, Any?>> =
        db.queryRows("SELECT * FROM expenses WHERE createdAt>=? AND createdAt<? ORDER BY createdAt DESC") {
            it.setLong(1, from); it.setLong(2, untilExclusive)
        }

    fun saveCustomer(
        customerId: String?,
        name: String,
        phone: String?,
        creditLimit: Double,
        openingBalance: Double = 0.0
    ): String {
        require(name.isNotBlank()) { "اسم العميل مطلوب" }
        require(creditLimit.isFinite() && creditLimit >= 0.0 && openingBalance.isFinite() && openingBalance >= 0.0) {
            "الحد الائتماني والرصيد الافتتاحي يجب ألا يكونا سالبين"
        }
        val now = System.currentTimeMillis()
        val id = customerId ?: UUID.randomUUID().toString()
        db.transaction { c ->
            val exists = c.one("SELECT customerId FROM CustomerEntity WHERE customerId=?", id) != null
            if (customerId == null) {
                c.prepareStatement(
                    """INSERT INTO CustomerEntity(customerId,name,phone,creditLimit,balance,updatedAt)
                       VALUES(?,?,?,?,?,?)"""
                ).use { ps ->
                    ps.setString(1, id); ps.setString(2, name.trim()); ps.nullable(3, phone)
                    ps.setDouble(4, creditLimit); ps.setDouble(5, openingBalance); ps.setLong(6, now)
                    ps.executeUpdate()
                }
                if (openingBalance > 0.0) insertCustomerLedger(
                    c, "opening-$id", id, now, "رصيد افتتاحي", openingBalance, 0.0, openingBalance, null, null
                )
            } else {
                check(exists) { "العميل غير موجود" }
                c.prepareStatement(
                    "UPDATE CustomerEntity SET name=?,phone=?,creditLimit=?,updatedAt=? WHERE customerId=?"
                ).use { ps ->
                    ps.setString(1, name.trim()); ps.nullable(2, phone); ps.setDouble(3, creditLimit)
                    ps.setLong(4, now); ps.setString(5, id); check(ps.executeUpdate() == 1)
                }
            }
            val payload = JsonObject().apply {
                addProperty("customerId", id); addProperty("name", name.trim())
                if (phone.isNullOrBlank()) add("phone", com.google.gson.JsonNull.INSTANCE) else addProperty("phone", phone.trim())
                addProperty("creditLimit", creditLimit)
                if (customerId == null) addProperty("balance", openingBalance)
            }
            insertOutbox(c, if (customerId == null) "CUSTOMER" else "CUSTOMER", id, gson.toJson(payload), now)
        }
        return id
    }

    fun saveReceipt(customerId: String, amount: Double, paymentMethod: String, note: String? = null): String {
        require(amount.isFinite() && amount > 0.0) { "مبلغ سند القبض يجب أن يكون أكبر من صفر" }
        require(paymentMethod in setOf("CASH", "BANK_TRANSFER", "MADA")) { "طريقة القبض غير مدعومة" }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val ref = "RCV-" + now.toString().takeLast(8) + "-" + id.take(4).uppercase()
        db.transaction { c ->
            val customer = c.one("SELECT * FROM CustomerEntity WHERE customerId=?", customerId)
                ?: error("العميل غير موجود")
            val current = customer.num("balance")
            require(amount <= current + 0.000001) { "مبلغ القبض أكبر من الرصيد المستحق" }
            val next = (current - amount).coerceAtLeast(0.0)
            c.prepareStatement("UPDATE CustomerEntity SET balance=?,updatedAt=? WHERE customerId=? AND balance+0.000001>=?").use {
                it.setDouble(1, next); it.setLong(2, now); it.setString(3, customerId); it.setDouble(4, amount)
                check(it.executeUpdate() == 1) { "تغير رصيد العميل؛ أعد المحاولة" }
            }
            insertCustomerLedger(c, id, customerId, now, "سند قبض $ref", 0.0, amount, next, paymentMethod, note)
            val payload = JsonObject().apply {
                addProperty("receiptId", id); addProperty("customerId", customerId); addProperty("amount", amount)
                addProperty("paymentMethod", paymentMethod); addProperty("note", note)
                addProperty("balanceAfter", next); addProperty("createdAt", now)
            }
            insertOutbox(c, "CUSTOMER_RECEIPT", id, gson.toJson(payload), now)
        }
        return ref
    }

    fun saveInvoice(
        customerId: String,
        lines: List<WindowsSaleLine>,
        discount: Double,
        paymentMethod: String,
        allowCreditLimitOverride: Boolean
    ): String {
        require(customerId.isNotBlank()) { "يجب اختيار العميل قبل حفظ الفاتورة" }
        require(lines.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
        require(paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "طريقة الدفع غير صحيحة" }
        require(discount.isFinite() && discount >= 0.0) { "قيمة الخصم غير صحيحة" }
        lines.forEach {
            require(it.name.isNotBlank() && it.quantity.isFinite() && it.quantity > 0.0 &&
                it.unitPrice.isFinite() && it.unitPrice >= 0.0) { "بيانات أحد الأصناف غير صحيحة" }
        }
        val costPermission = canSeeCost()
        val now = System.currentTimeMillis()
        val invoiceId = UUID.randomUUID().toString()
        db.transaction { c ->
            val settings = c.one("SELECT * FROM LocalSettingsEntity WHERE id=1") ?: error("إعدادات نقطة البيع غير موجودة")
            val customer = c.one("SELECT * FROM CustomerEntity WHERE customerId=?", customerId) ?: error("العميل المحدد غير موجود")
            val subtotal = lines.sumOf { it.quantity * it.unitPrice }
            require(subtotal.isFinite() && discount <= subtotal + 0.000001) { "الخصم يجب ألا يتجاوز المجموع الفرعي" }
            val taxRate = if (settings.intValue("isTaxEnabled") == 1) settings.num("taxRate").coerceIn(0.0, 100.0) else 0.0
            val taxBase = (subtotal - discount).coerceAtLeast(0.0)
            val taxExtras = WindowsExtendedSettings.read(role)
            val taxAmount = if (taxExtras.isPriceTaxInclusive && taxRate > 0.0) round(taxBase * taxRate / (100.0 + taxRate) * 100.0) / 100.0 else round(taxBase * taxRate) / 100.0
            val total = if (taxExtras.isPriceTaxInclusive) taxBase else taxBase + taxAmount
            val delta = if (paymentMethod == "CREDIT") total else 0.0
            val balance = customer.num("balance")
            val projected = balance + delta
            val limit = customer.num("creditLimit")
            check(!(paymentMethod == "CREDIT" && limit > 0.0 && projected > limit + 0.000001) || allowCreditLimitOverride) {
                "تجاوز حد الائتمان: الرصيد بعد الفاتورة $projected يتجاوز الحد $limit"
            }
            val point = settings.str("pointCode")
            val seq = settings.long("nextInvoiceSeq")
            val invoiceNumber = "$point-" + seq.toString().padStart(4, '0')
            val date = java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(now))
            val qr = "REF:INV-$invoiceNumber|DATE:$date"
            c.prepareStatement(
                """INSERT INTO InvoiceEntity(invoiceUuid,invoiceNumber,pointCode,customerId,customerName,customerPhone,
                   paymentMethod,subtotal,discount,taxRate,taxAmount,total,qrPayload,createdAt,syncStatus)
                   VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING')"""
            ).use { ps ->
                ps.setString(1, invoiceId); ps.setString(2, invoiceNumber); ps.setString(3, point)
                ps.setString(4, customerId); ps.setString(5, customer.str("name")); ps.nullable(6, customer["phone"]?.toString())
                ps.setString(7, paymentMethod); ps.setDouble(8, subtotal); ps.setDouble(9, discount)
                ps.setDouble(10, taxRate); ps.setDouble(11, taxAmount); ps.setDouble(12, total)
                ps.setString(13, qr); ps.setLong(14, now); ps.executeUpdate()
            }
            val itemJson = JsonArray()
            lines.forEach { line ->
                val cost = if (line.productId == null) 0.0 else {
                    val product = c.one("SELECT * FROM ProductEntity WHERE productId=? AND isActive=1", line.productId)
                        ?: error("الصنف المرتبط بالمخزون غير موجود: ${line.name}")
                    require(product.intValue("stockQty") >= line.quantity.toInt() && line.quantity % 1.0 == 0.0) {
                        "الكمية المطلوبة غير متوفرة في المخزون: ${line.name}"
                    }
                    product.num("costPrice")
                }
                val itemId = UUID.randomUUID().toString()
                c.prepareStatement(
                    """INSERT INTO InvoiceItemEntity(itemUuid,invoiceUuid,itemName,quantity,unitPrice,lineTotal,productId,unitCostAtSale)
                       VALUES(?,?,?,?,?,?,?,?)"""
                ).use { ps ->
                    ps.setString(1, itemId); ps.setString(2, invoiceId); ps.setString(3, line.name.trim())
                    ps.setDouble(4, line.quantity); ps.setDouble(5, line.unitPrice)
                    ps.setDouble(6, line.quantity * line.unitPrice); ps.nullable(7, line.productId); ps.setDouble(8, cost)
                    ps.executeUpdate()
                }
                if (line.productId != null) {
                    c.prepareStatement(
                        "UPDATE ProductEntity SET stockQty=stockQty-?,updatedAt=? WHERE productId=? AND isActive=1 AND stockQty>=?"
                    ).use { ps ->
                        ps.setInt(1, line.quantity.toInt()); ps.setLong(2, now); ps.setString(3, line.productId)
                        ps.setInt(4, line.quantity.toInt()); check(ps.executeUpdate() == 1) { "نفد مخزون الصنف ${line.name}" }
                    }
                }
                itemJson.add(JsonObject().apply {
                    addProperty("itemName", line.name.trim()); addProperty("quantity", line.quantity)
                    addProperty("unitPrice", line.unitPrice); addProperty("lineTotal", line.quantity * line.unitPrice)
                    if (line.productId == null) add("productId", com.google.gson.JsonNull.INSTANCE) else addProperty("productId", line.productId)
                    addProperty("unitCostAtSale", cost)
                })
            }
            if (delta > 0.0) {
                val nextBalance = projected
                c.prepareStatement("UPDATE CustomerEntity SET balance=?,updatedAt=? WHERE customerId=?").use {
                    it.setDouble(1, nextBalance); it.setLong(2, now); it.setString(3, customerId); check(it.executeUpdate() == 1)
                }
                insertCustomerLedger(c, "sale-$invoiceId", customerId, now, "فاتورة آجلة رقم $invoiceNumber", delta, 0.0, nextBalance, null, "فاتورة بيع آجلة")
            }
            val payload = JsonObject().apply {
                addProperty("invoiceUuid", invoiceId); addProperty("invoiceNumber", invoiceNumber)
                addProperty("customerId", customerId); addProperty("customerName", customer.str("name"))
                if (customer["phone"] == null) add("customerPhone", com.google.gson.JsonNull.INSTANCE) else addProperty("customerPhone", customer.str("phone"))
                addProperty("pointCode", point); addProperty("paymentMethod", paymentMethod)
                addProperty("subtotal", subtotal); addProperty("discount", discount); addProperty("taxRate", taxRate)
                addProperty("taxAmount", taxAmount); addProperty("total", total); addProperty("createdAt", now)
                addProperty("qrPayload", qr); add("items", itemJson)
            }
            insertOutbox(c, "INVOICE", invoiceId, gson.toJson(payload), now)
            c.prepareStatement("UPDATE LocalSettingsEntity SET nextInvoiceSeq=nextInvoiceSeq+1 WHERE id=1 AND nextInvoiceSeq=?").use {
                it.setLong(1, seq); check(it.executeUpdate() == 1) { "تغير تسلسل الفاتورة؛ أعد المحاولة" }
            }
        }
        return invoiceId
    }

    fun saveProduct(
        productId: String?, name: String, barcode: String?, sellingPrice: Double,
        costPrice: Double, stockQty: Int, minStockAlert: Int
    ): String {
        check(!isBranch) { "إدارة الأصناف والأسعار تتم من الجهاز الرئيسي" }
        require(name.isNotBlank() && sellingPrice.isFinite() && sellingPrice >= 0.0 &&
            costPrice.isFinite() && costPrice >= 0.0 && stockQty >= 0 && minStockAlert >= 0) {
            "بيانات الصنف غير صحيحة"
        }
        val id = productId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.transaction { c ->
            val effectiveCost = if (isBranch && !canSeeCost()) {
                if (productId == null) 0.0 else c.one("SELECT costPrice FROM ProductEntity WHERE productId=?", productId)?.num("costPrice") ?: 0.0
            } else costPrice
            c.prepareStatement(
                """INSERT INTO ProductEntity(productId,name,barcode,price,isActive,updatedAt,stockQty,minStockAlert,costPrice)
                   VALUES(?,?,?,?,1,?,?,?,?) ON CONFLICT(productId) DO UPDATE SET name=excluded.name,
                   barcode=excluded.barcode,price=excluded.price,updatedAt=excluded.updatedAt,
                   stockQty=excluded.stockQty,minStockAlert=excluded.minStockAlert,costPrice=excluded.costPrice"""
            ).use { ps ->
                ps.setString(1,id); ps.setString(2,name.trim()); ps.nullable(3,barcode); ps.setDouble(4,sellingPrice)
                ps.setLong(5,now); ps.setInt(6,stockQty); ps.setInt(7,minStockAlert); ps.setDouble(8,effectiveCost)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun saveSupplier(supplierId: String?, name: String, phone: String, notes: String): String {
        require(name.isNotBlank()) { "اسم المورد مطلوب" }
        ensurePurchasesPermission()
        val id = supplierId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.transaction { c ->
            if (supplierId == null) c.prepareStatement(
                "INSERT INTO suppliers(supplierId,name,phone,balanceOwed,notes,updatedAt) VALUES(?,?,?,0,?,?)"
            ).use { ps ->
                ps.setString(1,id); ps.setString(2,name.trim()); ps.setString(3,phone.trim()); ps.setString(4,notes.trim()); ps.setLong(5,now); ps.executeUpdate()
            } else c.prepareStatement(
                "UPDATE suppliers SET name=?,phone=?,notes=?,updatedAt=? WHERE supplierId=?"
            ).use { ps ->
                ps.setString(1,name.trim()); ps.setString(2,phone.trim()); ps.setString(3,notes.trim()); ps.setLong(4,now); ps.setString(5,id)
                check(ps.executeUpdate()==1) { "المورد غير موجود" }
            }
        }
        return id
    }

    fun savePurchase(
        purchaseUuid: String?, supplierId: String, supplierInvoiceRef: String, paymentMethod: String,
        discount: Double, lines: List<WindowsPurchaseLine>, invoiceDate: Long, imagePath: String = ""
    ): String {
        ensurePurchasesPermission()
        require(paymentMethod in setOf("CASH","CARD","CREDIT") && discount.isFinite() && discount>=0.0 && lines.isNotEmpty()) {
            "بيانات فاتورة المشتريات غير صحيحة"
        }
        require(lines.all { it.itemName.isNotBlank() && it.quantity>0 && it.unitCost.isFinite() && it.unitCost>=0.0 &&
            it.sellingPrice.isFinite() && it.sellingPrice>=0.0 }) { "تفاصيل المشتريات غير صحيحة" }
        val imageBase64 = encodePurchaseImageJpeg(imagePath)
        val id = purchaseUuid ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.transaction { c ->
            val supplier = c.one("SELECT * FROM suppliers WHERE supplierId=?",supplierId) ?: error("المورد غير موجود")
            val old = if (purchaseUuid == null) null else c.one("SELECT * FROM purchases WHERE purchaseUuid=?",purchaseUuid)
                ?: error("فاتورة المشتريات غير موجودة")
            if (old != null) require(old.str("supplierId") == supplierId) { "لا يمكن تغيير المورد عند تعديل فاتورة مشتريات متزامنة" }
            val oldItems = if (old == null) emptyList() else c.query(
                "SELECT * FROM purchase_items WHERE purchaseUuid=?",id
            )
            // Reverse previous inventory and payable before applying an edited invoice.
            if (old != null) {
                oldItems.forEach { item ->
                    val productId = item["productId"]?.toString()
                    if (!productId.isNullOrBlank()) c.prepareStatement(
                        "UPDATE ProductEntity SET stockQty=stockQty-?,updatedAt=? WHERE productId=? AND stockQty>=?"
                    ).use { ps ->
                        ps.setInt(1,item.intValue("quantity")); ps.setLong(2,now); ps.setString(3,productId)
                        ps.setInt(4,item.intValue("quantity")); check(ps.executeUpdate()==1) { "تعذر عكس مخزون الفاتورة القديمة" }
                    }
                }
                if (old.str("paymentMethod")=="CREDIT") {
                    val oldSupplierId=old.str("supplierId")
                    val oldSupplier=c.one("SELECT * FROM suppliers WHERE supplierId=?",oldSupplierId) ?: error("المورد السابق غير موجود")
                    val restored=oldSupplier.num("balanceOwed")-old.num("total")
                    require(restored>=-0.000001) { "رصيد المورد لا يسمح بعكس الفاتورة القديمة" }
                    c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use {
                        it.setDouble(1,restored.coerceAtLeast(0.0)); it.setLong(2,now); it.setString(3,oldSupplierId); it.executeUpdate()
                    }
                }
                c.prepareStatement("DELETE FROM supplier_ledger WHERE ledgerId=?").use { it.setString(1,"purchase-$id"); it.executeUpdate() }
                c.prepareStatement("DELETE FROM purchase_items WHERE purchaseUuid=?").use { it.setString(1,id); it.executeUpdate() }
            }
            val subtotal=lines.sumOf { it.quantity*it.unitCost }
            require(subtotal.isFinite() && discount<=subtotal) { "الخصم أكبر من إجمالي المشتريات" }
            val total=subtotal-discount
            val point=c.one("SELECT pointCode FROM LocalSettingsEntity WHERE id=1")!!.str("pointCode")
            val number=old?.str("purchaseNumber") ?: "$point-PUR-" + now.toString().takeLast(8)
            if (old == null) c.prepareStatement(
                """INSERT INTO purchases(purchaseUuid,purchaseNumber,pointCode,supplierInvoiceRef,supplierId,supplierName,
                   paymentMethod,subtotal,discount,total,createdAt,syncStatus,invoiceDate,invoiceImageWebpBase64,invoiceImagePath)
                   VALUES(?,?,?,?,?,?,?,?,?,?,?,'PENDING',?,NULL,?)"""
            ).use { ps ->
                ps.setString(1,id); ps.setString(2,number); ps.setString(3,point); ps.setString(4,supplierInvoiceRef)
                ps.setString(5,supplierId); ps.setString(6,supplier.str("name")); ps.setString(7,paymentMethod)
                ps.setDouble(8,subtotal); ps.setDouble(9,discount); ps.setDouble(10,total); ps.setLong(11,now)
                ps.setLong(12,invoiceDate); ps.setString(13,imagePath); ps.executeUpdate()
            } else c.prepareStatement(
                """UPDATE purchases SET supplierInvoiceRef=?,supplierId=?,supplierName=?,paymentMethod=?,subtotal=?,
                   discount=?,total=?,invoiceDate=?,invoiceImagePath=?,syncStatus='PENDING' WHERE purchaseUuid=?"""
            ).use { ps ->
                ps.setString(1,supplierInvoiceRef); ps.setString(2,supplierId); ps.setString(3,supplier.str("name"))
                ps.setString(4,paymentMethod); ps.setDouble(5,subtotal); ps.setDouble(6,discount); ps.setDouble(7,total)
                ps.setLong(8,invoiceDate); ps.setString(9,imagePath); ps.setString(10,id); check(ps.executeUpdate()==1)
            }
            val itemArray=JsonArray()
            lines.forEach { line ->
                val itemId=UUID.randomUUID().toString()
                c.prepareStatement(
                    """INSERT INTO purchase_items(itemUuid,purchaseUuid,productId,itemName,quantity,unitCost,lineTotal,
                       updateSellingPrice,sellingPrice) VALUES(?,?,?,?,?,?,?,?,?)"""
                ).use { ps ->
                    ps.setString(1,itemId); ps.setString(2,id); ps.nullable(3,line.productId); ps.setString(4,line.itemName.trim())
                    ps.setInt(5,line.quantity); ps.setDouble(6,line.unitCost); ps.setDouble(7,line.quantity*line.unitCost)
                    ps.setInt(8,if(line.updateSellingPrice)1 else 0); ps.setDouble(9,line.sellingPrice); ps.executeUpdate()
                }
                line.productId?.let { productId ->
                    c.prepareStatement(
                        """UPDATE ProductEntity SET stockQty=stockQty+?,costPrice=?,
                           price=CASE WHEN ?=1 AND ?>0 THEN ? ELSE price END,updatedAt=? WHERE productId=? AND isActive=1"""
                    ).use { ps ->
                        ps.setInt(1,line.quantity); ps.setDouble(2,line.unitCost); ps.setInt(3,if(line.updateSellingPrice)1 else 0)
                        ps.setDouble(4,line.sellingPrice); ps.setDouble(5,line.sellingPrice); ps.setLong(6,now); ps.setString(7,productId)
                        check(ps.executeUpdate()==1) { "الصنف المرتبط غير موجود: ${line.itemName}" }
                    }
                }
                itemArray.add(JsonObject().apply {
                    addProperty("itemUuid",itemId); if(line.productId==null)add("productId",com.google.gson.JsonNull.INSTANCE) else addProperty("productId",line.productId)
                    addProperty("itemName",line.itemName.trim()); addProperty("quantity",line.quantity); addProperty("unitCost",line.unitCost)
                    addProperty("lineTotal",line.quantity*line.unitCost); addProperty("updateSellingPrice",line.updateSellingPrice)
                    addProperty("sellingPrice",line.sellingPrice)
                })
            }
            if(paymentMethod=="CREDIT"){
                val latest=c.one("SELECT balanceOwed FROM suppliers WHERE supplierId=?",supplierId)!!.num("balanceOwed")
                val next=latest+total
                c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use {
                    it.setDouble(1,next); it.setLong(2,now); it.setString(3,supplierId); it.executeUpdate()
                }
                c.prepareStatement(
                    """INSERT INTO supplier_ledger(ledgerId,supplierId,createdAt,description,creditForSupplier,paidToSupplier,balanceAfter)
                       VALUES(?,?,?, ?,?,0,?)"""
                ).use { ps ->
                    ps.setString(1,"purchase-$id"); ps.setString(2,supplierId); ps.setLong(3,now)
                    ps.setString(4,"فاتورة مشتريات آجلة $number"); ps.setDouble(5,total); ps.setDouble(6,next); ps.executeUpdate()
                }
            }
            if(isBranch){
                val payload=JsonObject().apply {
                    addProperty("purchaseUuid",id); addProperty("purchaseNumber",number); addProperty("supplierInvoiceRef",supplierInvoiceRef)
                    addProperty("supplierId",supplierId); addProperty("supplierName",supplier.str("name")); addProperty("paymentMethod",paymentMethod)
                    addProperty("subtotal",subtotal); addProperty("discount",discount); addProperty("total",total)
                    addProperty("createdAt",now); addProperty("invoiceDate",invoiceDate)
                    addProperty("invoiceImageJpegBase64",imageBase64)
                    add("items",itemArray)
                }
                insertOutbox(c,if(old==null)"PURCHASE_PUSH" else "PURCHASE_UPDATE_PUSH",id,gson.toJson(payload),now)
            }
        }
        return id
    }

    fun paySupplier(supplierId: String, amount: Double, paymentMethod: String, note: String? = null): String {
        ensurePurchasesPermission()
        require(amount.isFinite() && amount>0.0 && paymentMethod in setOf("CASH","CARD","BANK_TRANSFER")) { "بيانات سند الصرف غير صحيحة" }
        val id=UUID.randomUUID().toString(); val now=System.currentTimeMillis()
        db.transaction { c ->
            val supplier=c.one("SELECT * FROM suppliers WHERE supplierId=?",supplierId) ?: error("المورد غير موجود")
            require(amount<=supplier.num("balanceOwed")+0.000001) { "مبلغ السداد أكبر من رصيد المورد المستحق" }
            val next=(supplier.num("balanceOwed")-amount).coerceAtLeast(0.0)
            c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use {
                it.setDouble(1,next); it.setLong(2,now); it.setString(3,supplierId); check(it.executeUpdate()==1)
            }
            val description="سند صرف للمورد - $paymentMethod"+(note?.trim()?.takeIf{it.isNotEmpty()}?.let{" - $it"}?:"")
            c.prepareStatement(
                """INSERT INTO supplier_ledger(ledgerId,supplierId,createdAt,description,creditForSupplier,paidToSupplier,balanceAfter)
                   VALUES(?,?,?, ?,0,?,?)"""
            ).use { ps ->
                ps.setString(1,id); ps.setString(2,supplierId); ps.setLong(3,now); ps.setString(4,description)
                ps.setDouble(5,amount); ps.setDouble(6,next); ps.executeUpdate()
            }
            if(isBranch){
                val payload=JsonObject().apply { addProperty("ledgerId",id); addProperty("supplierId",supplierId)
                    addProperty("createdAt",now); addProperty("description",description); addProperty("amount",amount); addProperty("balanceAfter",next) }
                insertOutbox(c,"SUPPLIER_PAYMENT_PUSH",id,gson.toJson(payload),now)
            }
        }
        return id
    }

    fun addExpense(category: String, note: String, amount: Double, paymentMethod: String): String {
        require(!isBranch) { "قسم المحاسبة والمصروفات متاح في الرئيسي فقط" }
        require(category.isNotBlank() && note.isNotBlank() && amount.isFinite() && amount>0.0 &&
            paymentMethod in setOf("CASH","CARD")) { "بيانات المصروف غير صحيحة" }
        val id=UUID.randomUUID().toString(); val now=System.currentTimeMillis()
        val point=db.queryRows("SELECT pointCode FROM LocalSettingsEntity WHERE id=1").single().str("pointCode")
        db.transaction { c ->
            c.prepareStatement(
                "INSERT INTO expenses(expenseUuid,expenseRef,pointCode,category,note,amount,paymentMethod,createdAt) VALUES(?,?,?,?,?,?,?,?)"
            ).use { ps ->
                ps.setString(1,id); ps.setString(2,"EXP-"+now.toString().takeLast(8)); ps.setString(3,point)
                ps.setString(4,category.trim()); ps.setString(5,note.trim()); ps.setDouble(6,amount)
                ps.setString(7,paymentMethod); ps.setLong(8,now); ps.executeUpdate()
            }
        }
        return id
    }

    fun savePrinterConfig(host: String, port: Int, paperWidthMm: Int) {
        require(host.isNotBlank() && port in 1..65535 && paperWidthMm in setOf(58,80,210)) { "إعدادات الطابعة غير صحيحة" }
        db.transaction { c ->
            c.prepareStatement("UPDATE LocalSettingsEntity SET printerType='WIFI',printerIp=?,printerPort=?,paperWidthMm=? WHERE id=1").use { ps ->
                ps.setString(1,host.trim()); ps.setInt(2,port); ps.setInt(3,paperWidthMm); check(ps.executeUpdate()==1)
            }
        }
    }

    fun printInvoiceThermal(invoiceUuid: String) {
        val invoice = db.queryRows("SELECT * FROM InvoiceEntity WHERE invoiceUuid=?") { it.setString(1,invoiceUuid) }.singleOrNull()
            ?: error("الفاتورة غير موجودة")
        val items = db.queryRows("SELECT * FROM InvoiceItemEntity WHERE invoiceUuid=? ORDER BY rowid") { it.setString(1,invoiceUuid) }
        val s = settings()
        val extras = taxExtras()
        val taxEnabled = s.intValue("isTaxEnabled") == 1
        val now = invoice.long("createdAt")
        val qrEnabled = s.intValue("showQr") != 0
        val taxQr = if (!qrEnabled) "" else if (taxEnabled) {
            require(extras.sellerVatNumber.trim().matches(Regex("\\d{15}"))) { "أدخل الرقم الضريبي السعودي الصحيح (15 رقماً) قبل طباعة فاتورة ZATCA" }
            WindowsPrinterManager.zatcaTlvBase64(
                s.str("storeName"), extras.sellerVatNumber,
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(java.time.OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), java.time.ZoneOffset.UTC)),
                String.format(java.util.Locale.US, "%.2f", invoice.num("total")), String.format(java.util.Locale.US, "%.2f", invoice.num("taxAmount"))
            )
        } else invoice.str("qrPayload")
        val lines = buildList {
            add(s.str("storeName").ifBlank { "أرجوان الخير" })
            add(s.str("storeAddress")); add(s.str("storePhone"))
            add("فاتورة: ${invoice.str("invoiceNumber")}")
            add("العميل: ${invoice.str("customerName")}")
            add("التاريخ: " + java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.US).format(java.util.Date(now)))
            add("------------------------------")
            items.forEach { add("${it.str("itemName")}  ${it.num("quantity")} × ${it.num("unitPrice")} = ${it.num("lineTotal")}") }
            add("------------------------------")
            add("المجموع: ${invoice.num("subtotal")}")
            add("الخصم: ${invoice.num("discount")}")
            if (taxEnabled) add("الضريبة ${invoice.num("taxRate")}%: ${invoice.num("taxAmount")}")
            add("الإجمالي: ${invoice.num("total")}")
            add("طريقة الدفع: ${invoice.str("paymentMethod")}")
            if (s.str("footerText").isNotBlank()) add(s.str("footerText"))
        }.filter { it.isNotBlank() }
        WindowsPrinterManager.printThermalTcp(
            s.str("printerIp"), s.intValue("printerPort").takeIf { it > 0 } ?: 9100,
            s.intValue("paperWidthMm").takeIf { it == 58 || it == 80 } ?: 58,
            lines, taxQr
        )
    }

    fun createInvoicePdf(invoiceUuid: String): java.io.File {
        val invoice = db.queryRows("SELECT * FROM InvoiceEntity WHERE invoiceUuid=?") { it.setString(1,invoiceUuid) }.singleOrNull()
            ?: error("الفاتورة غير موجودة")
        val items = db.queryRows("SELECT * FROM InvoiceItemEntity WHERE invoiceUuid=? ORDER BY rowid") { it.setString(1,invoiceUuid) }
        val s=settings()
        val taxEnabled=s.intValue("isTaxEnabled")==1
        val summaryRows=mutableListOf(
            listOf("المجموع","", "",invoice.num("subtotal").toString()),
            listOf("الخصم","", "",invoice.num("discount").toString())
        )
        if(taxEnabled) summaryRows.add(listOf("الضريبة","", "",invoice.num("taxAmount").toString()))
        summaryRows.add(listOf("الإجمالي","", "",invoice.num("total").toString()))
        val rows = items.map { listOf(it.str("itemName"),it.num("quantity").toString(),it.num("unitPrice").toString(),it.num("lineTotal").toString()) } + summaryRows
        val extras=taxExtras()
        val qrPayload=if(s.intValue("showQr")==0) "" else if(s.intValue("isTaxEnabled")==1) {
            require(extras.sellerVatNumber.matches(Regex("\\d{15}"))) { "أدخل الرقم الضريبي السعودي الصحيح (15 رقماً) قبل إصدار فاتورة ZATCA" }
            WindowsPrinterManager.zatcaTlvBase64(
                s.str("storeName"),extras.sellerVatNumber,
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(java.time.OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(invoice.long("createdAt")),java.time.ZoneOffset.UTC)),
                String.format(java.util.Locale.US,"%.2f",invoice.num("total")),
                String.format(java.util.Locale.US,"%.2f",invoice.num("taxAmount"))
            )
        } else invoice.str("qrPayload")
        val title="فاتورة مبيعات ${invoice.str("invoiceNumber")}"
        val file=WindowsPdfReportService.createA4(
            title, "INVOICE",
            listOf("الصنف","الكمية","سعر الوحدة","الإجمالي"), rows, s,
            invoice.long("createdAt"), invoice.long("createdAt"), qrPayload
        )
        recordIssuedReport(file.nameWithoutExtension,"INVOICE",title,invoice.long("createdAt"),invoice.long("createdAt"),invoice.num("total"),s.str("pointCode"))
        return file
    }

    fun saveIdentityAndTax(
        storeName: String, departmentName: String, storeAddress: String, storePhone: String,
        storeEmail: String, storeWebsite: String, storeLogoPath: String, isTaxEnabled: Boolean,
        taxRatePercent: Double, footerText: String, showQr: Boolean,
        isPriceTaxInclusive: Boolean = false, sellerVatNumber: String = ""
    ) {
        require(!isBranch) { "تعديل هوية المنشأة والضريبة من الرئيسي فقط" }
        require(taxRatePercent.isFinite() && taxRatePercent in 0.0..100.0) { "نسبة الضريبة يجب أن تكون بين 0 و100" }
        if (isTaxEnabled) require(sellerVatNumber.matches(Regex("\\d{15}"))) { "الرقم الضريبي السعودي يجب أن يتكون من 15 رقماً" }
        db.transaction { c ->
            c.prepareStatement(
                """UPDATE LocalSettingsEntity SET storeName=?,departmentName=?,storeAddress=?,storePhone=?,
                   storeEmail=?,storeWebsite=?,storeLogoPath=?,isTaxEnabled=?,taxRate=?,footerText=?,showQr=? WHERE id=1"""
            ).use { ps ->
                ps.setString(1,storeName.trim()); ps.setString(2,departmentName.trim()); ps.setString(3,storeAddress.trim())
                ps.setString(4,storePhone.trim()); ps.setString(5,storeEmail.trim()); ps.setString(6,storeWebsite.trim())
                ps.setString(7,storeLogoPath); ps.setInt(8,if(isTaxEnabled)1 else 0); ps.setDouble(9,taxRatePercent)
                ps.setString(10,footerText); ps.setInt(11,if(showQr)1 else 0); check(ps.executeUpdate()==1)
            }
        }
        WindowsExtendedSettings.write(WindowsTaxExtras(isPriceTaxInclusive, sellerVatNumber.trim()), role)
    }

    fun taxExtras(): WindowsTaxExtras = WindowsExtendedSettings.read(role)

    fun branchCodes(): List<String> =
        db.queryRows("SELECT pointCode FROM branches ORDER BY pointCode").map { it.str("pointCode") }.distinct()

    fun accountingTotals(from: Long, untilExclusive: Long, pointCode: String = "ALL"): Map<String, Double> {
        require(!isBranch) { "المحاسبة متاحة في الرئيسي فقط" }
        require(from <= untilExclusive) { "نطاق التاريخ غير صحيح" }
        fun sum(sql: String): Double = db.queryRows(sql) { ps ->
            ps.setLong(1,from); ps.setLong(2,untilExclusive); ps.setString(3,pointCode); ps.setString(4,pointCode)
        }.firstOrNull()?.values?.firstOrNull().asDouble()
        val sales=sum("SELECT COALESCE(SUM(total),0) FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val cost=sum("SELECT COALESCE(SUM(ii.quantity*ii.unitCostAtSale),0) FROM InvoiceItemEntity ii JOIN InvoiceEntity i ON i.invoiceUuid=ii.invoiceUuid WHERE i.createdAt>=? AND i.createdAt<? AND (?='ALL' OR i.pointCode=?)")
        val expensesTotal=sum("SELECT COALESCE(SUM(amount),0) FROM expenses WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val purchasesTotal=sum("SELECT COALESCE(SUM(total),0) FROM purchases WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val receivables=db.queryRows("SELECT COALESCE(SUM(MAX(balance,0)),0) AS v FROM CustomerEntity").first().num("v")
        val payables=db.queryRows("SELECT COALESCE(SUM(MAX(balanceOwed,0)),0) AS v FROM suppliers").first().num("v")
        val gross=sales-cost
        val net=gross-expensesTotal
        return mapOf(
            "sales" to sales,"cost" to cost,"grossProfit" to gross,"expenses" to expensesTotal,
            "purchases" to purchasesTotal,"netProfit" to net,
            "marginPercent" to if(sales>0.0) net/sales*100.0 else 0.0,
            "receivables" to receivables,"payables" to payables
        )
    }

    fun accountingDashboard(from: Long, untilExclusive: Long, pointCode: String = "ALL"): Map<String, Double> {
        require(!isBranch) { "المحاسبة متاحة في الرئيسي فقط" }
        val totals=accountingTotals(from,untilExclusive,pointCode)
        fun sum(sql:String):Double=db.queryRows(sql){ps->
            ps.setLong(1,from);ps.setLong(2,untilExclusive);ps.setString(3,pointCode);ps.setString(4,pointCode)
        }.firstOrNull()?.values?.firstOrNull().asDouble()
        val cash=sum("SELECT COALESCE(SUM(total),0) FROM InvoiceEntity WHERE paymentMethod='CASH' AND createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val bank=sum("SELECT COALESCE(SUM(total),0) FROM InvoiceEntity WHERE paymentMethod='CARD' AND createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val inventoryCost=db.queryRows("SELECT COALESCE(SUM(MAX(stockQty,0)*MAX(costPrice,0)),0) AS value FROM ProductEntity").first().num("value")
        val vat=sum("SELECT COALESCE(SUM(taxAmount),0) FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?)")
        val openingCapital=settings().num("openingCapital")
        val assets=cash+bank+(totals["receivables"]?:0.0)+inventoryCost
        val liabilities=(totals["payables"]?:0.0)+vat
        val equity=openingCapital+(totals["netProfit"]?:0.0)
        val now=System.currentTimeMillis()
        val calendar=java.util.Calendar.getInstance().apply{
            timeInMillis=now;set(java.util.Calendar.DAY_OF_MONTH,1);set(java.util.Calendar.HOUR_OF_DAY,0)
            set(java.util.Calendar.MINUTE,0);set(java.util.Calendar.SECOND,0);set(java.util.Calendar.MILLISECOND,0)
        }
        val monthStart=calendar.timeInMillis
        calendar.add(java.util.Calendar.MONTH,1)
        val monthEnd=calendar.timeInMillis
        val daysElapsed=((now-monthStart)/86_400_000L+1L).coerceAtLeast(1L)
        val daysInMonth=((monthEnd-monthStart)/86_400_000L).coerceAtLeast(1L)
        val monthTotals=accountingTotals(monthStart,minOf(now+1L,monthEnd),pointCode)
        val projectedSales=(monthTotals["sales"]?:0.0)/daysElapsed*daysInMonth
        val projectedProfit=(monthTotals["netProfit"]?:0.0)/daysElapsed*daysInMonth
        return totals+mapOf(
            "cash" to cash,"bank" to bank,"inventoryCost" to inventoryCost,"vatCollected" to vat,
            "assets" to assets,"liabilities" to liabilities,"equity" to equity,
            "balanceGap" to assets-liabilities-equity,
            "projectedMonthSales" to projectedSales,"projectedMonthProfit" to projectedProfit,
            "daysElapsed" to daysElapsed.toDouble(),"daysInMonth" to daysInMonth.toDouble(),
            "monthStart" to monthStart.toDouble()
        )
    }

    fun weeklySalesTrend(from: Long, untilExclusive: Long, pointCode: String = "ALL"): List<Double> {
        require(!isBranch) { "التنبؤ المالي متاح في الرئيسي فقط" }
        val invoices=db.queryRows(
            "SELECT total,createdAt FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt"
        ){it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)}
        val span=(untilExclusive-from).coerceAtLeast(1L)
        val buckets=MutableList(4){0.0}
        invoices.forEach{invoice->
            val index=(((invoice.long("createdAt")-from).coerceAtLeast(0L)*4L)/span).toInt().coerceIn(0,3)
            buckets[index]+=invoice.num("total")
        }
        var cumulative=0.0
        return buckets.map{cumulative+=it;cumulative}
    }

    fun forecastInventory(monthStart: Long): List<Map<String,Any?>> {
        require(!isBranch) { "التنبؤ المالي متاح في الرئيسي فقط" }
        val now=System.currentTimeMillis()
        val cutoff=now-14L*86_400_000L
        val daysElapsed=((now-monthStart)/86_400_000L+1L).coerceAtLeast(1L)
        val products=db.queryRows(
            """SELECT p.productId,p.name,p.stockQty,p.minStockAlert,p.costPrice,p.isActive,
               COALESCE(SUM(CASE WHEN i.createdAt>=? AND i.createdAt<? THEN ii.quantity ELSE 0 END),0) AS monthSoldQty,
               COALESCE(SUM(CASE WHEN i.createdAt>=? AND i.createdAt<? THEN ii.quantity ELSE 0 END),0) AS recentSoldQty
               FROM ProductEntity p
               LEFT JOIN InvoiceItemEntity ii ON ii.productId=p.productId
               LEFT JOIN InvoiceEntity i ON i.invoiceUuid=ii.invoiceUuid
               GROUP BY p.productId ORDER BY p.name"""
        ){it.setLong(1,monthStart);it.setLong(2,now+1L);it.setLong(3,cutoff);it.setLong(4,now+1L)}
        return products.map{row->
            val stock=row.intValue("stockQty").coerceAtLeast(0)
            val sold=row.num("monthSoldQty")
            val daily=sold/daysElapsed
            row+mapOf(
                "stale" to (stock>0&&row.num("costPrice")>0.0&&row.num("recentSoldQty")==0.0),
                "lowStock" to (row.intValue("isActive")==1&&stock<=row.intValue("minStockAlert")),
                "stockoutDays" to if(stock>0&&daily>0.0) kotlin.math.ceil(stock/daily).toInt() else -1,
                "frozenCapital" to stock*row.num("costPrice")
            )
        }
    }

    fun delayedCustomers(since: Long): List<Map<String,Any?>> {
        require(!isBranch) { "التنبؤ المالي متاح في الرئيسي فقط" }
        return db.queryRows(
            """SELECT c.customerId,c.name,c.balance,l.debit AS lastDebit,l.createdAt AS lastActivity
               FROM CustomerEntity c
               JOIN CustomerLedgerEntity l ON l.customerId=c.customerId
               WHERE c.balance>0 AND l.createdAt=(SELECT MAX(x.createdAt) FROM CustomerLedgerEntity x WHERE x.customerId=c.customerId)
               AND l.debit>0 AND l.createdAt<? ORDER BY c.balance DESC"""
        ){it.setLong(1,since)}
    }

    fun accountingArchive(from: Long, untilExclusive: Long, pointCode: String = "ALL"): List<Map<String, Any?>> {
        require(!isBranch) { "الأرشيف المحاسبي متاح في الرئيسي فقط" }
        val rows=mutableListOf<Map<String,Any?>>()
        db.queryRows("SELECT invoiceNumber AS reference,customerName AS title,paymentMethod AS method,total AS amount,createdAt AS date FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
        }.forEach{rows.add(it+mapOf("type" to "SALES"))}
        db.queryRows("SELECT purchaseNumber AS reference,supplierName AS title,paymentMethod AS method,total AS amount,createdAt AS date FROM purchases WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
        }.forEach{rows.add(it+mapOf("type" to "PURCHASES"))}
        db.queryRows("SELECT ledgerId AS reference,description AS title,COALESCE(paymentMethod,'ALL') AS method,credit AS amount,createdAt AS date FROM CustomerLedgerEntity WHERE createdAt>=? AND createdAt<? ORDER BY createdAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive)
        }.forEach{rows.add(it+mapOf("type" to "RECEIPT"))}
        db.queryRows("SELECT ledgerId AS reference,description AS title,'ALL' AS method,paidToSupplier AS amount,createdAt AS date FROM supplier_ledger WHERE createdAt>=? AND createdAt<? ORDER BY createdAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive)
        }.forEach{rows.add(it+mapOf("type" to "PAYMENT"))}
        db.queryRows("SELECT expenseRef AS reference,category||' - '||note AS title,paymentMethod AS method,amount,createdAt AS date FROM expenses WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
        }.forEach{rows.add(it+mapOf("type" to "EXPENSES"))}
        db.queryRows("SELECT reportRef AS reference,title,reportType AS method,summaryAmount AS amount,issuedAt AS date FROM issued_reports WHERE issuedAt>=? AND issuedAt<? ORDER BY issuedAt DESC"){
            it.setLong(1,from);it.setLong(2,untilExclusive)
        }.forEach{rows.add(it+mapOf("type" to "REPORT"))}
        return rows.sortedByDescending{(it["date"] as? Number)?.toLong()?:0L}
    }

    fun accountingReportRows(type: String, from: Long, untilExclusive: Long, pointCode: String = "ALL"): List<List<String>> {
        require(!isBranch) { "التقارير متاحة في الرئيسي فقط" }
        val totals=accountingTotals(from,untilExclusive,pointCode)
        return when(type){
            "SALES" -> db.queryRows("SELECT invoiceNumber,customerName,paymentMethod,total FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt"){
                it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
            }.map{listOf(it.str("invoiceNumber"),it.str("customerName"),it.str("paymentMethod"),it.num("total").toString())}
            "PURCHASES" -> db.queryRows("SELECT purchaseNumber,supplierName,paymentMethod,total FROM purchases WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt"){
                it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
            }.map{listOf(it.str("purchaseNumber"),it.str("supplierName"),it.str("paymentMethod"),it.num("total").toString())}
            "DEBTS" -> {
                val customers=db.queryRows("SELECT name,balance FROM CustomerEntity").map{listOf("عميل",it.str("name"),"رصيد العميل",it.num("balance").toString())}
                val suppliers=db.queryRows("SELECT name,balanceOwed FROM suppliers").map{listOf("مورد",it.str("name"),"مستحق للمورد",it.num("balanceOwed").toString())}
                customers+suppliers
            }
            "EXPENSES" -> {
                val rows=db.queryRows("SELECT expenseRef,category,paymentMethod,amount FROM expenses WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt"){
                    it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
                }.map{listOf(it.str("expenseRef"),it.str("category"),it.str("paymentMethod"),it.num("amount").toString())}
                rows+listOf(listOf("ملخص","صافي الربح","نتيجة الفترة",(totals["netProfit"]?:0.0).toString()))
            }
            "BALANCE" -> {
                val s=accountingDashboard(from,untilExclusive,pointCode)
                listOf(
                    listOf("أصول","الصندوق","نقدية",(s["cash"]?:0.0).toString()),
                    listOf("أصول","البنك","أرصدة بنكية/شبكة",(s["bank"]?:0.0).toString()),
                    listOf("أصول","ذمم العملاء","مستحقات العملاء",(s["receivables"]?:0.0).toString()),
                    listOf("أصول","المخزون","القيمة بالتكلفة",(s["inventoryCost"]?:0.0).toString()),
                    listOf("التزامات","ذمم الموردين","مستحقات الموردين",(s["payables"]?:0.0).toString()),
                    listOf("التزامات","ضريبة المخرجات","ضريبة القيمة المضافة",(s["vatCollected"]?:0.0).toString()),
                    listOf("حقوق ملكية","رأس المال ونتيجة الفترة","حقوق الملكية",(s["equity"]?:0.0).toString())
                )
            }
            "VAT" -> db.queryRows("SELECT invoiceNumber,customerName,taxAmount FROM InvoiceEntity WHERE createdAt>=? AND createdAt<? AND (?='ALL' OR pointCode=?) ORDER BY createdAt"){
                it.setLong(1,from);it.setLong(2,untilExclusive);it.setString(3,pointCode);it.setString(4,pointCode)
            }.map{listOf(it.str("invoiceNumber"),it.str("customerName"),"ضريبة القيمة المضافة",it.num("taxAmount").toString())}
            else -> error("نوع التقرير غير معروف")
        }
    }

    fun customerStatementRows(customerId: String): List<Map<String, Any?>> {
        val invoices = db.queryRows("SELECT invoiceNumber AS reference,createdAt AS date,paymentMethod AS method,total AS debit,CASE WHEN paymentMethod='CREDIT' THEN 0.0 ELSE total END AS credit,customerName AS description FROM InvoiceEntity WHERE customerId=?") { it.setString(1,customerId) }
        val ledger = db.queryRows("SELECT ledgerId AS reference,createdAt AS date,CASE WHEN debit>0 THEN 'CREDIT' ELSE COALESCE(paymentMethod,'CREDIT') END AS method,debit,credit,description FROM CustomerLedgerEntity WHERE customerId=? AND (credit>0 OR description LIKE '%افتتاحي%')") { it.setString(1,customerId) }
        val events = (invoices + ledger).sortedBy { (it["date"] as? Number)?.toLong() ?: 0L }
        var balance = 0.0
        return events.map { row ->
            balance += row.num("debit") - row.num("credit")
            row + mapOf("balanceAfter" to balance)
        }
    }

    fun createCustomerStatementPdf(customerId: String, methodFilter: String = "ALL"): java.io.File {
        val customer = db.queryRows("SELECT * FROM CustomerEntity WHERE customerId=?") { it.setString(1,customerId) }.singleOrNull()
            ?: error("العميل غير موجود")
        val selectedRows = customerStatementRows(customerId).filter { row ->
            val method=row.str("method")
            when(methodFilter) { "CREDIT" -> method=="CREDIT"; "CARD" -> method=="CARD" || method=="MADA"; "CASH" -> method=="CASH"; else -> true }
        }
        val rows = selectedRows.map {
            listOf(it.str("reference"),it.str("description"),it.str("method"),
                java.text.SimpleDateFormat("yyyy/MM/dd",java.util.Locale.US).format(java.util.Date(it.long("date"))),
                it.num("debit").toString(),it.num("credit").toString(),it.num("balanceAfter").toString())
        }
        val file=WindowsPdfReportService.createStatement(
            "كشف حساب عميل", listOf("المرجع","البيان","الطريقة","التاريخ","مدين","دائن","الرصيد"),
            rows, settings(), customer.str("name")
        )
        recordIssuedReport(file.nameWithoutExtension,"CUSTOMER_STATEMENT","كشف حساب عميل",0L,System.currentTimeMillis(),customer.num("balance"),settings().str("pointCode"))
        return file
    }

    fun createSupplierStatementPdf(supplierId: String, methodFilter: String = "ALL"): java.io.File {
        ensurePurchasesPermission()
        val supplier = db.queryRows("SELECT * FROM suppliers WHERE supplierId=?") { it.setString(1,supplierId) }.singleOrNull()
            ?: error("المورد غير موجود")
        val purchases = db.queryRows("SELECT purchaseNumber AS reference,createdAt AS date,paymentMethod AS method,total AS invoiceTotal,CASE WHEN paymentMethod='CREDIT' THEN total ELSE 0 END AS creditForSupplier,0.0 AS paidToSupplier FROM purchases WHERE supplierId=?") { it.setString(1,supplierId) }
        val ledger = db.queryRows("SELECT ledgerId AS reference,createdAt AS date,description AS method,0.0 AS invoiceTotal,creditForSupplier,paidToSupplier FROM supplier_ledger WHERE supplierId=? AND paidToSupplier>0") { it.setString(1,supplierId) }
        val events = (purchases + ledger).filter { row ->
            val method=row.str("method")
            when(methodFilter) { "CREDIT" -> method=="CREDIT"; "CARD" -> method=="CARD" || method.contains("CARD"); "CASH" -> method=="CASH" || method.contains("CASH"); else -> true }
        }.sortedBy { (it["date"] as? Number)?.toLong() ?: 0L }
        var balance=0.0
        val rows=events.map { row ->
            balance += row.num("creditForSupplier") - row.num("paidToSupplier")
            listOf(row.str("reference"),row.str("method"),
                java.text.SimpleDateFormat("yyyy/MM/dd",java.util.Locale.US).format(java.util.Date(row.long("date"))),
                row.num("invoiceTotal").toString(),row.num("paidToSupplier").toString(),balance.toString())
        }
        val file=WindowsPdfReportService.createStatement(
            "كشف حساب مورد",listOf("المرجع","النوع","التاريخ","إجمالي الفاتورة","مدفوع","الرصيد"),
            rows,settings(),supplier.str("name")
        )
        recordIssuedReport(file.nameWithoutExtension,"SUPPLIER_STATEMENT","كشف حساب مورد",0L,System.currentTimeMillis(),supplier.num("balanceOwed"),settings().str("pointCode"))
        return file
    }

    fun recordIssuedReport(reportRef: String, reportType: String, title: String, from: Long, to: Long, summaryAmount: Double, branchFilter: String = settings().str("pointCode")) {
        val now = System.currentTimeMillis()
        val point = branchFilter
        db.transaction { c ->
            c.prepareStatement(
                """INSERT INTO issued_reports(reportRef,reportType,title,branchFilter,dateFromMs,dateToMs,summaryAmount,issuedAt)
                   VALUES(?,?,?,?,?,?,?,?)"""
            ).use { ps ->
                ps.setString(1,reportRef); ps.setString(2,reportType); ps.setString(3,title); ps.setString(4,point)
                ps.setLong(5,from); ps.setLong(6,to); ps.setDouble(7,summaryAmount); ps.setLong(8,now)
                ps.executeUpdate()
            }
        }
    }

    fun canSeeCost(): Boolean {
        if (!isBranch) return true
        return db.queryRows("SELECT canAccessPurchases FROM LocalSettingsEntity WHERE id=1").single().intValue("canAccessPurchases")==1
    }

    private fun ensurePurchasesPermission() {
        if (!isBranch) return
        check(canSeeCost()) { "صلاحية المشتريات والموردين غير ممنوحة لهذا الفرع" }
    }

    private fun encodePurchaseImageJpeg(path: String): String {
        if (path.isBlank()) return ""
        val requested = java.nio.file.Path.of(path)
        val sourceFile = (if (requested.isAbsolute) requested else db.file.parent.resolve(requested)).toFile()
        require(sourceFile.isFile) { "ملف صورة فاتورة المشتريات غير موجود" }
        val source = javax.imageio.ImageIO.read(sourceFile) ?: error("صيغة صورة الفاتورة غير مدعومة")
        val scale = minOf(1.0, 1800.0 / maxOf(source.width, source.height))
        val width = maxOf(1, (source.width * scale).toInt())
        val height = maxOf(1, (source.height * scale).toInt())
        val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = java.awt.Color.WHITE
            graphics.fillRect(0,0,width,height)
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            graphics.drawImage(source,0,0,width,height,null)
        } finally { graphics.dispose() }
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            check(javax.imageio.ImageIO.write(image,"jpg",output)) { "تعذر تحويل صورة الفاتورة إلى JPEG" }
            output.toByteArray()
        }
        require(bytes.size in 1..6_000_000) { "حجم صورة الفاتورة يتجاوز الحد المسموح للمزامنة" }
        return java.util.Base64.getMimeEncoder().encodeToString(bytes)
    }

    private fun insertOutbox(c: Connection, type: String, uuid: String, payload: String, now: Long) {
        c.prepareStatement(
            """INSERT INTO SyncOutboxEntity(outboxId,entityType,entityUuid,payloadJson,status,retryCount,createdAt)
               VALUES(?,?,?,?,'PENDING',0,?)"""
        ).use { ps ->
            ps.setString(1,UUID.randomUUID().toString()); ps.setString(2,type); ps.setString(3,uuid)
            ps.setString(4,payload); ps.setLong(5,now); ps.executeUpdate()
        }
    }

    private fun insertCustomerLedger(
        c: Connection, id: String, customerId: String, now: Long, description: String,
        debit: Double, credit: Double, balance: Double, method: String?, note: String?
    ) {
        c.prepareStatement(
            """INSERT INTO CustomerLedgerEntity(ledgerId,customerId,createdAt,description,debit,credit,balanceAfter,paymentMethod,note)
               VALUES(?,?,?,?,?,?,?,?,?)"""
        ).use { ps ->
            ps.setString(1,id); ps.setString(2,customerId); ps.setLong(3,now); ps.setString(4,description)
            ps.setDouble(5,debit); ps.setDouble(6,credit); ps.setDouble(7,balance); ps.nullable(8,method); ps.nullable(9,note)
            ps.executeUpdate()
        }
    }
}

private fun formatReportDate(value: Long): String =
    java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.US).format(java.util.Date(value))

private fun Connection.one(sql: String, value: String? = null): Map<String,Any?>? =
    prepareStatement(sql).use { ps ->
        if(value!=null) ps.setString(1,value)
        ps.executeQuery().use { rs -> if(rs.next()) rs.toMap() else null }
    }

private fun Connection.query(sql: String, value: String): List<Map<String,Any?>> =
    prepareStatement(sql).use { ps -> ps.setString(1,value); ps.executeQuery().use { rs ->
        buildList { while(rs.next()) add(rs.toMap()) }
    } }

private fun java.sql.ResultSet.toMap(): Map<String,Any?> {
    val out=linkedMapOf<String,Any?>()
    for(i in 1..metaData.columnCount) out[metaData.getColumnLabel(i)]=getObject(i)
    return out
}
private fun Map<String,Any?>.str(key:String):String=this[key]?.toString().orEmpty()
private fun Map<String,Any?>.num(key:String):Double=(this[key] as? Number)?.toDouble() ?: this[key]?.toString()?.toDoubleOrNull() ?: 0.0
private fun Map<String,Any?>.intValue(key:String):Int=num(key).toInt()
private fun Map<String,Any?>.long(key:String):Long=num(key).toLong()
private fun Any?.asDouble():Double=(this as? Number)?.toDouble() ?: this?.toString()?.toDoubleOrNull() ?: 0.0
private fun java.sql.PreparedStatement.nullable(index:Int,value:String?) {
    if(value.isNullOrBlank()) setNull(index,Types.VARCHAR) else setString(index,value)
}
