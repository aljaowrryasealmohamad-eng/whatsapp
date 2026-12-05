package com.alaseelpro.amani.windows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private val accountingMuted = Color(0xFF66758A)

@Composable
internal fun AccountingScreen(business: WindowsBusinessRepository, onStatus: (String) -> Unit) {
    if (RoleConfig.IS_BRANCH_APP) {
        Text("قسم المحاسبة والتقارير متاح في النسخة الرئيسية فقط.")
        return
    }
    var tab by remember { mutableStateOf("المتابعة والمخططات") }
    var revision by remember { mutableIntStateOf(0) }
    var fromText by remember { mutableStateOf(LocalDate.now().withDayOfMonth(1).toString()) }
    var toText by remember { mutableStateOf(LocalDate.now().toString()) }
    var showExpense by remember { mutableStateOf(false) }
    var lastReportFile by remember { mutableStateOf<java.io.File?>(null) }
    var archiveType by remember { mutableStateOf("ALL") }
    var archiveMethod by remember { mutableStateOf("ALL") }
    var archiveSearch by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("ALL") }
    var branchMenu by remember { mutableStateOf(false) }
    val branchCodes = remember(revision) { business.branchCodes() }
    val from = runCatching { LocalDate.parse(fromText).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(-1L)
    val to = runCatching { LocalDate.parse(toText).plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(-1L)
    val dashboard = remember(revision, from, to, branch) { business.accountingDashboard(from, to, branch) }
    val archive = remember(revision, from, to, branch) { business.accountingArchive(from, to, branch) }
    val trend = remember(from, to, branch) { business.weeklySalesTrend(from, to, branch) }
    val navy = Color(0xFF162B49)
    val gold = Color(0xFFC5A059)
    val tabs = listOf("المتابعة والمخططات","الميزانية العمومية","التقارير التفصيلية","التنبؤ والركود","السجلات والعمليات")

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            tabs.forEach { label -> FilterChip(tab == label, { tab = label }, label = { Text(label, fontSize = 11.sp) }) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            Text("نطاق الفرع:",fontWeight=FontWeight.SemiBold,color=navy)
            Box {
                OutlinedButton(onClick={branchMenu=true}) { Text(if(branch=="ALL")"كل الفروع" else branch) }
                DropdownMenu(branchMenu,{branchMenu=false}) {
                    (listOf("ALL")+branchCodes).distinct().forEach { code ->
                        DropdownMenuItem(text={Text(if(code=="ALL")"كل الفروع" else code)},onClick={branch=code;branchMenu=false;revision++})
                    }
                }
            }
        }
        when (tab) {
            "المتابعة والمخططات" -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountingKpi("المبيعات",dashboard["sales"] ?: 0.0,Modifier.weight(1f))
                    AccountingKpi("التكلفة",dashboard["cost"] ?: 0.0,Modifier.weight(1f))
                    AccountingKpi("المصروفات",dashboard["expenses"] ?: 0.0,Modifier.weight(1f))
                    AccountingKpi("صافي الربح",dashboard["netProfit"] ?: 0.0,Modifier.weight(1f))
                }
                Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("المبيعات والتكلفة والمصروفات وصافي الربح",fontWeight=FontWeight.Bold,color=navy)
                        val values=listOf(dashboard["sales"]?:0.0,dashboard["cost"]?:0.0,dashboard["expenses"]?:0.0,dashboard["netProfit"]?:0.0)
                        Canvas(Modifier.fillMaxWidth().height(230.dp)) {
                            val max=values.maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1.0) ?: 1.0
                            val base=size.height-30.dp.toPx()
                            val chartH=size.height-50.dp.toPx()
                            val barW=size.width/7f
                            values.forEachIndexed { i,v ->
                                val h=(kotlin.math.abs(v)/max*chartH).toFloat()
                                val x=size.width-size.width*(i*2+1)/8f-barW/2
                                drawRoundRect(if(v<0) Color(0xFFB42318) else listOf(navy,gold,Color(0xFF6B829D),Color(0xFF168577))[i],
                                    Offset(x,base-h),Size(barW,h),cornerRadius=androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()))
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                            listOf("المبيعات","التكلفة","المصروفات","الصافي").forEach { Text(it,fontSize=11.sp,color=Color(0xFF536278)) }
                        }
                    }
                }
                Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("توزيع الأرصدة والسيولة",fontWeight=FontWeight.Bold,color=navy)
                        val labels=listOf("الصندوق","البنك","العملاء","المخزون","الموردون")
                        val values=listOf(dashboard["cash"]?:0.0,dashboard["bank"]?:0.0,dashboard["receivables"]?:0.0,dashboard["inventoryCost"]?:0.0,dashboard["payables"]?:0.0).map{it.coerceAtLeast(0.0)}
                        val colors=listOf(Color(0xFF168577),Color(0xFF4A78B8),gold,Color(0xFF9B6BB0),Color(0xFFE05252))
                        val sum=values.sum().coerceAtLeast(1.0)
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(150.dp),contentAlignment=Alignment.Center) {
                                Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                                    var start=-90f
                                    values.forEachIndexed { i,v ->
                                        val sweep=(v/sum*360).toFloat()
                                        drawArc(colors[i],start,sweep,false,style=Stroke(22.dp.toPx(),cap=StrokeCap.Butt))
                                        start+=sweep
                                    }
                                }
                                Text(DecimalFormat("#,##0").format(values.sum()),fontWeight=FontWeight.Bold)
                            }
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                labels.forEachIndexed { i,l -> Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text("●",color=colors[i]);Text(l,Modifier.weight(1f),fontSize=12.sp);Text(accountingMoney(values[i]),fontSize=11.sp)
                                } }
                            }
                        }
                        Text("الصندوق: ${accountingMoney(dashboard["cash"]?:0.0)} • الذمم المدينة: ${accountingMoney(dashboard["receivables"]?:0.0)}")
                        Text("ضريبة المخرجات: ${accountingMoney(dashboard["vatCollected"]?:0.0)}")
                        Button(onClick={showExpense=true}){Text("+ تسجيل مصروف تشغيلي")}
                    }
                }
            }
            "الميزانية العمومية" -> {
                val assets=dashboard["assets"]?:0.0
                val liabilities=dashboard["liabilities"]?:0.0
                val equity=dashboard["equity"]?:0.0
                Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                        Text("معادلة التوازن المحاسبي",fontWeight=FontWeight.Bold,color=navy)
                        Text("الأصول = الالتزامات + حقوق الملكية",fontSize=17.sp,fontWeight=FontWeight.Bold)
                        Text("${accountingMoney(assets)} = ${accountingMoney(liabilities)} + ${accountingMoney(equity)}")
                        Text("فرق التوازن: ${accountingMoney(dashboard["balanceGap"]?:0.0)}",color=Color(0xFF168577),fontWeight=FontWeight.Bold)
                        Canvas(Modifier.fillMaxWidth().height(190.dp)) {
                            val max=maxOf(assets,liabilities+equity,1.0)
                            val h=size.height-20.dp.toPx()
                            val w=size.width*0.2f
                            val x1=size.width*0.25f;val x2=size.width*0.65f
                            drawRect(Color(0xFF168577),Offset(x1,h-(assets/max*h).toFloat()),Size(w,(assets/max*h).toFloat()))
                            val lh=(liabilities/max*h).toFloat();val eh=(equity.coerceAtLeast(0.0)/max*h).toFloat()
                            drawRect(gold,Offset(x2,h-lh-eh),Size(w,eh))
                            drawRect(navy,Offset(x2,h-lh),Size(w,lh))
                        }
                        Text("الأصول",fontWeight=FontWeight.Bold)
                        listOf("الصندوق" to "cash","البنك" to "bank","العملاء" to "receivables","المخزون بالتكلفة" to "inventoryCost").forEach{Text("${it.first}: ${accountingMoney(dashboard[it.second]?:0.0)}")}
                        Text("الالتزامات وحقوق الملكية",fontWeight=FontWeight.Bold)
                        Text("الموردون: ${accountingMoney(dashboard["payables"]?:0.0)}")
                        Text("ضريبة مستحقة: ${accountingMoney(dashboard["vatCollected"]?:0.0)}")
                        Text("حقوق الملكية: ${accountingMoney(equity)}")
                    }
                }
            }
            "التقارير التفصيلية" -> {
                Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                        Text("الفترة المحددة تطبق على التقارير الستة",fontWeight=FontWeight.Bold,color=navy)
                        OutlinedTextField(fromText,{fromText=it},Modifier.fillMaxWidth(),label={Text("من تاريخ (YYYY-MM-DD)")},singleLine=true)
                        OutlinedTextField(toText,{toText=it},Modifier.fillMaxWidth(),label={Text("إلى تاريخ (YYYY-MM-DD)")},singleLine=true)
                    }
                }
                lastReportFile?.let { file ->
                    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFFEAF1FA)),modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(file.name,Modifier.weight(1f),fontSize=12.sp)
                            TextButton(onClick={runCatching{WindowsPrinterManager.printPdf(file)}.onSuccess{onStatus("تم إرسال التقرير إلى طابعة Windows")}.onFailure{onStatus(it.message?:"فشلت الطباعة")}}){Text("طباعة PDF")}
                            TextButton(onClick={runCatching{WindowsPrinterManager.openPdfFolder(file)}.onFailure{onStatus(it.message?:"تعذر فتح المجلد")}}){Text("فتح المجلد")}
                        }
                    }
                }
                val reportTypes=listOf(
                    Triple("SALES","تقرير المبيعات",listOf("المرجع","العميل","طريقة الدفع","الإجمالي")),
                    Triple("PURCHASES","تقرير المشتريات",listOf("المرجع","المورد","طريقة الدفع","الإجمالي")),
                    Triple("DEBTS","تقرير المديونية",listOf("النوع","الاسم","البيان","الرصيد")),
                    Triple("EXPENSES","تقرير المصروفات",listOf("المرجع","الفئة","طريقة الدفع","المبلغ")),
                    Triple("BALANCE","تقرير الميزانية",listOf("التصنيف","البند","التفصيل","القيمة")),
                    Triple("VAT","تقرير الضريبة",listOf("الفاتورة","العميل","البيان","الضريبة"))
                )
                reportTypes.forEach { (type,title,headers) ->
                    Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                            Button(onClick={
                                runCatching {
                                    require(from>=0L && to>from) { "أدخل تاريخي البداية والنهاية بصيغة YYYY-MM-DD وتأكد من صحة النطاق" }
                                    val rows=business.accountingReportRows(type,from,to,branch)
                                    val file=WindowsPdfReportService.createA4(title,type,headers,rows,business.settings(),from,to-1)
                                    business.recordIssuedReport(file.nameWithoutExtension,type,title,from,to-1,
                                        when(type){"SALES"->dashboard["sales"]?:0.0;"PURCHASES"->dashboard["purchases"]?:0.0;"DEBTS"->(dashboard["receivables"]?:0.0)+(dashboard["payables"]?:0.0);"EXPENSES"->dashboard["expenses"]?:0.0;"BALANCE"->dashboard["assets"]?:0.0;else->dashboard["vatCollected"]?:0.0},branch)
                                    file
                                }.onSuccess { lastReportFile=it; onStatus("تم حفظ التقرير: ${it.absolutePath}") }
                                    .onFailure { onStatus(it.message?: "تعذر إنشاء التقرير") }
                            }){Text("حفظ PDF")}
                        }
                    }
                }
            }
            "التنبؤ والركود" -> {
                val now=System.currentTimeMillis()
                val monthStart=(dashboard["monthStart"]?:0.0).toLong()
                val inventory=business.forecastInventory(monthStart)
                val stale=inventory.filter{it["stale"]==true}
                val low=inventory.filter{it["lowStock"]==true}
                val stockout=inventory.filter{(it["stockoutDays"] as? Number)?.toInt()?.let{d->d>0}==true}.sortedBy{(it["stockoutDays"] as Number).toInt()}
                val frozen=stale.sumOf{(it["frozenCapital"] as Number).toDouble()}
                val delayed=business.delayedCustomers(now-30L*86_400_000L)
                Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("التنبؤ الخطي بالمبيعات للفترة المحددة",fontWeight=FontWeight.Bold,color=navy)
                        Canvas(Modifier.fillMaxWidth().height(180.dp)) {
                            val max=trend.maxOrNull()?.coerceAtLeast(1.0)?:1.0
                            val points=trend.mapIndexed { i,v ->
                                Offset(size.width*(i/(trend.size-1).coerceAtLeast(1).toFloat()),size.height-18.dp.toPx()-(v/max*(size.height-36.dp.toPx())).toFloat())
                            }
                            if(points.size>1) {
                                val path=Path().apply{moveTo(points.first().x,points.first().y);points.drop(1).forEach{lineTo(it.x,it.y)}}
                                drawPath(path,navy,style=Stroke(4.dp.toPx(),cap=StrokeCap.Round))
                                points.forEach{drawCircle(gold,6.dp.toPx(),it)}
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                            listOf("1","2","3","4").forEach{Text("الفترة $it",fontSize=10.sp,color=accountingMuted)}
                        }
                        Text("توقع نفاد المخزون خلال الشهر الحالي",fontWeight=FontWeight.Bold,color=navy)
                        stockout.forEach{p->Text("• ${p["name"]}: ${p["stockoutDays"]} يوماً تقريباً — المتاح ${p["stockQty"]}")}
                        Text("توقع مبيعات الشهر: ${accountingMoney(dashboard["projectedMonthSales"]?:0.0)}")
                        Text("توقع ربح الشهر: ${accountingMoney(dashboard["projectedMonthProfit"]?:0.0)}")
                        Text("الأصناف الراكدة خلال آخر 14 يوماً ورأس المال المجمّد",fontWeight=FontWeight.Bold,color=navy)
                        Text("عدد الأصناف: ${stale.size} — رأس المال المجمّد: ${accountingMoney(frozen)}")
                        stale.sortedByDescending{(it["frozenCapital"] as Number).toDouble()}.take(20).forEach{p->
                            Text("• ${p["name"]} — مخزون ${p["stockQty"]} — ${accountingMoney((p["frozenCapital"] as Number).toDouble())}")
                        }
                        Text("تنبيهات إعادة الطلب: ${low.size}",fontWeight=FontWeight.Bold,color=navy)
                        low.forEach{Text("• ${it["name"]}: ${it["stockQty"]} متاح / حد التنبيه ${it["minStockAlert"]}")}
                        Text("تأخر التحصيل — آخر حركة مدينة أقدم من 30 يوماً",fontWeight=FontWeight.Bold,color=navy)
                        delayed.take(20).forEach{p->Text("• ${p["name"]}: ${accountingMoney((p["balance"] as Number).toDouble())}")}
                        Text("التوصيات: راجع الأصناف المتوقّع نفادها قريباً، وأوقف إعادة شراء الأصناف الراكدة مرتفعة التكلفة، وتابع العملاء ذوي الأرصدة القديمة.",color=accountingMuted)
                    }
                }
            }
            else -> {
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("ALL" to "الكل","SALES" to "مبيعات","PURCHASES" to "مشتريات","RECEIPT" to "قبض","PAYMENT" to "صرف","EXPENSES" to "مصروفات","REPORT" to "تقارير").forEach{(v,l)->FilterChip(archiveType==v,{archiveType=v},label={Text(l,fontSize=10.sp)})}
                }
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("ALL" to "كل الدفع","CASH" to "نقدي","CARD" to "شبكة","CREDIT" to "آجل").forEach{(v,l)->FilterChip(archiveMethod==v,{archiveMethod=v},label={Text(l,fontSize=10.sp)})}
                }
                OutlinedTextField(archiveSearch,{archiveSearch=it},Modifier.fillMaxWidth(),label={Text("بحث بالرقم المرجعي REF:...")},singleLine=true)
                archive.filter { row ->
                    (archiveType=="ALL" || row["type"]==archiveType) &&
                        (archiveMethod=="ALL" || row["method"]==archiveMethod) &&
                        (archiveSearch.isBlank() || row["reference"].toString().contains(archiveSearch,true) || row["title"].toString().contains(archiveSearch,true))
                }.forEach { row ->
                    Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(row["reference"].toString(),fontWeight=FontWeight.Bold)
                                Text(row["title"].toString(),fontSize=12.sp,color=accountingMuted)
                                Text("${row["type"]} • ${row["method"]}",fontSize=11.sp,color=accountingMuted)
                            }
                            Text(accountingMoney((row["amount"] as? Number)?.toDouble()?:0.0),fontWeight=FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    if(showExpense) ExpenseDialog(
        onDismiss={showExpense=false},
        onSave={category,note,amount,method->
            runCatching{business.addExpense(category,note,amount,method)}
                .onSuccess{revision++;showExpense=false;onStatus("تم تسجيل المصروف $it")}
                .onFailure{onStatus(it.message?:"تعذر تسجيل المصروف")}
        }
    )
}

@Composable
private fun AccountingKpi(title:String,value:Double,modifier:Modifier) {
    Card(modifier,colors=CardDefaults.cardColors(containerColor=Color.White)) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(title,fontSize=11.sp,color=Color(0xFF66758A))
            Text(accountingMoney(value),fontWeight=FontWeight.Bold,fontSize=13.sp,color=Color(0xFF162B49))
        }
    }
}

@Composable
private fun ExpenseDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, Double, String) -> Unit
) {
    var category by remember { mutableStateOf("إيجار المحل") }
    var note by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("CASH") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تسجيل مصروف تشغيلي") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(category, { category = it }, label = { Text("الفئة") })
                OutlinedTextField(note, { note = it }, label = { Text("البيان") })
                OutlinedTextField(amount, { amount = it }, label = { Text("المبلغ") })
                Row {
                    FilterChip(method == "CASH", { method = "CASH" }, label = { Text("نقدي") })
                    FilterChip(method == "CARD", { method = "CARD" }, label = { Text("شبكة") })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val value = amount.toDoubleOrNull()
                if (value != null && value > 0.0 && value.isFinite() && category.isNotBlank() && note.isNotBlank()) {
                    onSave(category, note, value, method)
                }
            }) { Text("حفظ المصروف") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

private fun accountingMoney(value: Double): String =
    DecimalFormat("#,##0.00").format(value) + " ر.س"
