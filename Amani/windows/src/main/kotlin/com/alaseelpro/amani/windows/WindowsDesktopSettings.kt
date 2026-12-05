package com.alaseelpro.amani.windows

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File
import javax.swing.JFileChooser

@Composable
internal fun IdentityTaxSettingsCard(business: WindowsBusinessRepository, onStatus: (String) -> Unit) {
    val initial = business.settings()
    val extras = business.taxExtras()
    var storeName by remember(initial["storeName"]?.toString().orEmpty()) { mutableStateOf(initial["storeName"]?.toString().orEmpty()) }
    var department by remember(initial["departmentName"]?.toString().orEmpty()) { mutableStateOf(initial["departmentName"]?.toString().orEmpty()) }
    var address by remember(initial["storeAddress"]?.toString().orEmpty()) { mutableStateOf(initial["storeAddress"]?.toString().orEmpty()) }
    var phone by remember(initial["storePhone"]?.toString().orEmpty()) { mutableStateOf(initial["storePhone"]?.toString().orEmpty()) }
    var email by remember(initial["storeEmail"]?.toString().orEmpty()) { mutableStateOf(initial["storeEmail"]?.toString().orEmpty()) }
    var website by remember(initial["storeWebsite"]?.toString().orEmpty()) { mutableStateOf(initial["storeWebsite"]?.toString().orEmpty()) }
    var logo by remember(initial["storeLogoPath"]?.toString().orEmpty()) { mutableStateOf(initial["storeLogoPath"]?.toString().orEmpty()) }
    var footer by remember(initial["footerText"]?.toString().orEmpty()) { mutableStateOf(initial["footerText"]?.toString().orEmpty()) }
    var taxEnabled by remember((initial["isTaxEnabled"] as? Number)?.toInt() == 1) { mutableStateOf((initial["isTaxEnabled"] as? Number)?.toInt() == 1) }
    var taxRate by remember(initial["taxRate"]?.toString() ?: "15") { mutableStateOf(initial["taxRate"]?.toString() ?: "15") }
    var showQr by remember((initial["showQr"] as? Number)?.toInt() != 0) { mutableStateOf((initial["showQr"] as? Number)?.toInt() != 0) }
    var inclusive by remember(extras.isPriceTaxInclusive) { mutableStateOf(extras.isPriceTaxInclusive) }
    var vatNumber by remember(extras.sellerVatNumber) { mutableStateOf(extras.sellerVatNumber) }

    Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("هوية المنشأة وإعدادات الضريبة", fontWeight = FontWeight.Bold, color = Color(0xFF162B49))
            if (RoleConfig.IS_BRANCH_APP) {
                Text("هذه البيانات تتم مزامنتها من الجهاز الرئيسي، والتعديل متاح في النسخة الرئيسية فقط.", color = Color(0xFF66758A))
                Text("المنشأة: $storeName")
                Text("القسم: $department")
                Text("العنوان: $address")
                Text("الهاتف: $phone")
                Text("الضريبة: ${if (taxEnabled) "مفعّلة" else "متوقفة"} — $taxRate%")
            } else {
                OutlinedTextField(storeName,{storeName=it},Modifier.fillMaxWidth(),label={Text("اسم المنشأة")},singleLine=true)
                OutlinedTextField(department,{department=it},Modifier.fillMaxWidth(),label={Text("اسم القسم")},singleLine=true)
                OutlinedTextField(address,{address=it},Modifier.fillMaxWidth(),label={Text("العنوان")},singleLine=true)
                OutlinedTextField(phone,{phone=it},Modifier.fillMaxWidth(),label={Text("الهاتف")},singleLine=true)
                OutlinedTextField(email,{email=it},Modifier.fillMaxWidth(),label={Text("البريد الإلكتروني")},singleLine=true)
                OutlinedTextField(website,{website=it},Modifier.fillMaxWidth(),label={Text("الموقع الإلكتروني")},singleLine=true)
                OutlinedTextField(footer,{footer=it},Modifier.fillMaxWidth(),label={Text("تذييل الإيصال")})
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(taxEnabled,{taxEnabled=it});Text("تفعيل ضريبة القيمة المضافة")
                }
                OutlinedTextField(taxRate,{taxRate=it},Modifier.fillMaxWidth(),label={Text("نسبة الضريبة %")},singleLine=true)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(inclusive,{inclusive=it});Text("الأسعار شاملة الضريبة")
                }
                OutlinedTextField(vatNumber,{vatNumber=it},Modifier.fillMaxWidth(),label={Text("الرقم الضريبي للبائع")},singleLine=true)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(showQr,{showQr=it});Text("إظهار رمز QR في الإيصال")
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(if(logo.isBlank()) "لم يتم اختيار شعار" else File(logo).name,Modifier.weight(1f))
                    TextButton(onClick={
                        val chooser=JFileChooser()
                        if(chooser.showOpenDialog(null)==JFileChooser.APPROVE_OPTION)logo=chooser.selectedFile.absolutePath
                    }){Text("اختيار الشعار")}
                }
                Button(onClick={
                    runCatching {
                        val rate=taxRate.toDoubleOrNull() ?: error("نسبة الضريبة غير صحيحة")
                        business.saveIdentityAndTax(storeName,department,address,phone,email,website,logo,taxEnabled,rate,footer,showQr,inclusive,vatNumber)
                    }.onSuccess { onStatus("تم حفظ هوية المنشأة وإعدادات الضريبة") }
                        .onFailure { onStatus(it.message ?: "تعذر حفظ الإعدادات") }
                },modifier=Modifier.fillMaxWidth()){Text("حفظ الهوية والضريبة")}
            }
        }
    }
}

@Composable
internal fun WindowsPrinterSettingsCard(business: WindowsBusinessRepository, onStatus: (String)->Unit) {
    val initial=remember{business.settings()}
    var host by remember{mutableStateOf(initial["printerIp"]?.toString().orEmpty())}
    var port by remember{mutableStateOf(initial["printerPort"]?.toString() ?: "9100")}
    var width by remember{mutableStateOf(initial["paperWidthMm"]?.toString() ?: "58")}
    val installed=remember{WindowsPrinterManager.installedPrinters()}
    Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()){
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("الطباعة الأصلية على Windows",fontWeight=FontWeight.Bold,color=Color(0xFF162B49))
            Text("الطابعات المثبتة: ${installed.joinToString("، ").ifBlank{"لا توجد طابعات مكتشفة"}}",color=Color(0xFF66758A))
            OutlinedTextField(host,{host=it},Modifier.fillMaxWidth(),label={Text("عنوان طابعة الشبكة")},singleLine=true)
            OutlinedTextField(port,{port=it},Modifier.fillMaxWidth(),label={Text("منفذ الطابعة (TCP 9100)")},singleLine=true)
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("عرض الورق",fontWeight=FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                TextButton(onClick={width="58"}){Text("58mm")}
                TextButton(onClick={width="80"}){Text("80mm")}
                Text(width+"mm")
            }
            Button(onClick={
                runCatching{business.savePrinterConfig(host,port.toInt(),width.toInt())}
                    .onSuccess{onStatus("تم حفظ إعداد الطابعة")}
                    .onFailure{onStatus(it.message?:"تعذر حفظ الطابعة")}
            },modifier=Modifier.fillMaxWidth()){Text("حفظ إعداد الطابعة")}
            Button(onClick={
                runCatching{
                    WindowsPrinterManager.printThermalTcp(host,port.toIntOrNull()?:9100,width.toIntOrNull()?:58,
                        listOf("أرجوان الخير","اختبار الطباعة","تم الاتصال بطابعة الإيصالات","58/80mm"),"REF:TEST|DATE:${java.time.LocalDate.now()}")
                }.onSuccess{onStatus("تم إرسال صفحة الاختبار إلى الطابعة")}
                    .onFailure{onStatus(it.message?:"فشل اختبار الطباعة")}
            },modifier=Modifier.fillMaxWidth()){Text("اختبار طابعة الشبكة")}
        }
    }
}
