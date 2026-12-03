package com.alaseelpro.amani.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.PosViewModel
import com.alaseelpro.amani.bot.BotActionTarget
import com.alaseelpro.amani.bot.BotReply
import kotlinx.coroutines.launch

private data class ErpBotMessage(
    val fromUser: Boolean,
    val text: String,
    val reply: BotReply? = null
)

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ErpBotSheet(
    viewModel: PosViewModel,
    canAccessPurchases: Boolean,
    isMainPoint: Boolean,
    onDismiss: () -> Unit,
    onAction: (BotActionTarget) -> Unit
) {
    val scope = rememberCoroutineScope()
    val messages = remember {
        mutableStateListOf(
            ErpBotMessage(false, "مرحباً، أنا المساعد المحلي لأرجوان الخير. أجيب من قاعدة بيانات Room الموجودة على هذا الجهاز، وأعمل دون اتصال بالإنترنت.")
        )
    }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    val quickQuestions = buildList {
        add("ملخص اليوم")
        add("نواقص المخزون")
        add("ديون العملاء")
        add("كيف أربط طابعة؟")
        add("كشف حساب PDF")
        if (canAccessPurchases) add("مستحقات الموردين")
        if (isMainPoint) add("مبيعات الفروع")
        if (isMainPoint) add("النسخ الاحتياطي")
    }

    fun submitQuestion(raw: String) {
        val question = raw.trim()
        if (question.isEmpty() || sending) return
        messages.add(ErpBotMessage(true, question))
        draft = ""
        sending = true
        scope.launch {
            val reply = runCatching { viewModel.answerLocalErpBot(question) }
                .getOrElse { BotReply("تعذر قراءة البيانات المحلية: \${it.message ?: "خطأ غير معروف"}") }
            messages.add(ErpBotMessage(false, reply.text, reply))
            sending = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.86f).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.SmartToy, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("المساعد الذكي", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = {
                    messages.clear()
                    messages.add(ErpBotMessage(false, "تم مسح المحادثة. اكتب سؤالك أو اختر سؤالاً جاهزاً."))
                }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "مسح المحادثة")
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                items(quickQuestions) { question ->
                    AssistChip(onClick = { submitQuestion(question) }, label = { Text(question) })
                }
            }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(messages.size) { index ->
                    val message = messages[index]
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = if (message.fromUser) Alignment.Start else Alignment.End
                    ) {
                        Surface(
                            color = if (message.fromUser) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.widthIn(max = 340.dp)
                        ) {
                            Text(
                                message.text,
                                Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Start
                            )
                        }
                        message.reply?.let { reply ->
                            if (reply.quickActions.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    reply.quickActions.forEach { (label, target) ->
                                        if (target != BotActionTarget.NONE) {
                                            OutlinedButton(
                                                onClick = { onAction(target) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                                            ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                                        }
                                    }
                                }
                            }
                            if (reply.suggestedFollowUps.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(reply.suggestedFollowUps) { followUp ->
                                        AssistChip(onClick = { submitQuestion(followUp) }, label = { Text(followUp) })
                                    }
                                }
                            }
                        }
                    }
                }
                if (sending) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("اكتب سؤالك هنا...") },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitQuestion(draft) })
                )
                FilledIconButton(
                    onClick = { submitQuestion(draft) },
                    enabled = draft.isNotBlank() && !sending,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(Icons.Default.Send, contentDescription = "إرسال السؤال")
                }
            }
        }
    }
}
