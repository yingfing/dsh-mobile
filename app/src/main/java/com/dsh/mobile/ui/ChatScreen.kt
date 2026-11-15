package com.dsh.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.mobile.DshClient
import com.dsh.mobile.collectTextBlocks
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

// ---------- 聊天数据模型（按 SessionEventMap 权威事件表折叠） ----------

/** 一条聊天行。 */
sealed class ChatRow {
    /** 气泡消息。role = user | assistant | system */
    data class Bubble(val role: String, val text: String, val reasoning: String? = null) : ChatRow()
    /** 工具调用行。 */
    data class Tool(val name: String, val arguments: String, val isError: Boolean, val resultPreview: String?) : ChatRow()
}

private fun eventMessage(data: JsonObject): JsonObject? = data["message"] as? JsonObject

private fun blocksOf(message: JsonObject): JsonArray = message["content"] as? JsonArray ?: JsonArray(emptyList())

/** 折叠会话事件为聊天行（事件词汇表见 Protocol.kt 注释）。 */
fun foldEvents(events: JsonArray): List<ChatRow> {
    val rows = mutableListOf<ChatRow>()
    val pendingTools = LinkedHashMap<String, ChatRow.Tool>()
    for (el in events) {
        val o = el as? JsonObject ?: continue
        val event = o["event"] as? JsonObject ?: continue
        val type = event["type"]?.jsonPrimitive?.contentOrNull ?: continue
        val data = event["data"] as? JsonObject ?: continue
        when (type) {
            "user/message" -> {
                val msg = eventMessage(data) ?: continue
                val blocks = blocksOf(msg)
                val text = collectTextBlocks(blocks, "text").joinToString("\n\n")
                val extras = mutableListOf<String>()
                var hasImage = false
                var hasFile = false
                for (b in blocks) {
                    val bt = (b as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull
                    if (bt == "image") hasImage = true
                    if (bt == "file") hasFile = true
                }
                if (hasImage) extras.add("[图片]")
                if (hasFile) extras.add("[文件]")
                val full = listOf(text, *extras.toTypedArray()).filter { it.isNotBlank() }.joinToString("\n")
                if (full.isNotBlank()) rows.add(ChatRow.Bubble("user", full))
            }
            "assistant/message" -> {
                val msg = eventMessage(data) ?: continue
                val blocks = blocksOf(msg)
                val text = collectTextBlocks(blocks, "text").joinToString("\n\n")
                val reasoning = collectTextBlocks(blocks, "reasoning").joinToString("\n\n")
                    .ifBlank { null }
                rows.add(ChatRow.Bubble("assistant", text, reasoning))
            }
            "system/message" -> {
                val msg = eventMessage(data) ?: continue
                val text = collectTextBlocks(blocksOf(msg), "text").joinToString("\n")
                if (text.isNotBlank()) rows.add(ChatRow.Bubble("system", text))
            }
            "tool/call" -> {
                val callId = data["callId"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = data["name"]?.jsonPrimitive?.contentOrNull ?: "tool"
                val args = data["arguments"]?.jsonPrimitive?.contentOrNull ?: ""
                val row = ChatRow.Tool(name, args, false, null)
                pendingTools[callId] = row
                rows.add(row)
            }
            "tool/result" -> {
                val msg = eventMessage(data) ?: continue
                val callId = msg["toolCallId"]?.jsonPrimitive?.contentOrNull ?: continue
                val isError = msg["isError"]?.jsonPrimitive?.booleanOrNull ?: false
                val text = collectTextBlocks(blocksOf(msg), "text").joinToString("\n").take(300)
                val row = pendingTools[callId]
                if (row != null) {
                    val idx = rows.indexOf(row)
                    if (idx >= 0) rows[idx] = row.copy(isError = isError, resultPreview = text.ifBlank { null })
                } else {
                    rows.add(ChatRow.Tool("tool", "", isError, text.ifBlank { null }))
                }
            }
            // turn/* step/* assistant/attempt developer/message request/* session/end-seed → 不渲染
        }
    }
    return rows
}

data class PendingApproval(val rpcId: String, val approvalId: String, val toolName: String, val reason: String)
data class PendingQuestion(val rpcId: String, val id: String, val question: String, val header: String?, val options: List<String>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(sessionId: String, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<ChatRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var approval by remember { mutableStateOf<PendingApproval?>(null) }
    var question by remember { mutableStateOf<PendingQuestion?>(null) }
    // 流式 live 状态（assistant/live-chunk 瞬态事件）
    var liveText by remember { mutableStateOf("") }
    var liveReasoning by remember { mutableStateOf("") }
    var lastAssistantSeq by remember { mutableStateOf(-1L) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    suspend fun reload() {
        try {
            val v = DshClient.sessionHistory(sessionId)
            val events = v["events"]?.jsonArray ?: JsonArray(emptyList())
            rows = foldEvents(events)
            var maxAssistantSeq = -1L
            for (el in events) {
                val o = el as? JsonObject ?: continue
                val event = o["event"] as? JsonObject ?: continue
                if (event["type"]?.jsonPrimitive?.contentOrNull == "assistant/message") {
                    maxAssistantSeq = event["seq"]?.jsonPrimitive?.longOrNull ?: maxAssistantSeq
                }
            }
            if (maxAssistantSeq > lastAssistantSeq) {
                liveText = ""
                liveReasoning = ""
                lastAssistantSeq = maxAssistantSeq
            }
            error = null
        } catch (e: Exception) {
            error = e.message?.take(200)
        }
    }

    LaunchedEffect(sessionId) { reload() }

    // ---------- mux WebSocket 流 ----------
    LaunchedEffect(sessionId) {
        var pendingJob: Job? = null
        DshClient.stream("/api/events.mux").collect { (rpcId, frame) ->
            when (frame["type"]?.jsonPrimitive?.contentOrNull) {
                "session/event" -> {
                    val sid = frame["sessionId"]?.jsonPrimitive?.contentOrNull
                    val event = frame["event"] as? JsonObject ?: return@collect
                    val etype = event["type"]?.jsonPrimitive?.contentOrNull
                    if (sid == sessionId) {
                        when (etype) {
                            "assistant/live-chunk" -> {
                                val chunk = (event["data"] as? JsonObject)?.get("chunk") as? JsonObject
                                when (chunk?.get("type")?.jsonPrimitive?.contentOrNull) {
                                    "text-delta" -> liveText += chunk?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
                                    "reasoning-delta" -> liveReasoning += chunk?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
                                }
                                running = true
                            }
                            "assistant/message", "tool/call", "tool/result", "user/message" -> {
                                pendingJob?.cancel()
                                pendingJob = launch { delay(200); reload() }
                            }
                        }
                    }
                }
                "approval/requested" -> if (frame["sessionId"]?.jsonPrimitive?.contentOrNull == sessionId) {
                    approval = PendingApproval(
                        rpcId = rpcId,
                        approvalId = frame["approvalId"]?.jsonPrimitive?.contentOrNull ?: "",
                        toolName = frame["toolName"]?.jsonPrimitive?.contentOrNull ?: "",
                        reason = frame["reason"]?.jsonPrimitive?.contentOrNull ?: ""
                    )
                }
                "approval/resolved" -> if (frame["approvalId"]?.jsonPrimitive?.contentOrNull == approval?.approvalId) approval = null
                "question/requested" -> if (frame["sessionId"]?.jsonPrimitive?.contentOrNull == sessionId) {
                    val qs = frame["questions"]?.jsonArray?.firstOrNull() as? JsonObject
                    if (qs != null) {
                        question = PendingQuestion(
                            rpcId = rpcId,
                            id = qs["id"]?.jsonPrimitive?.contentOrNull ?: "",
                            question = qs["question"]?.jsonPrimitive?.contentOrNull ?: "",
                            header = qs["header"]?.jsonPrimitive?.contentOrNull,
                            options = qs["options"]?.jsonArray?.mapNotNull {
                                (it as? JsonObject)?.get("label")?.jsonPrimitive?.contentOrNull
                            } ?: emptyList()
                        )
                    }
                }
                "question/resolved" -> if (frame["questionRpcId"]?.jsonPrimitive?.contentOrNull == question?.rpcId) question = null
                "stream/error" -> error = frame["error"]?.jsonObject.toString().take(200)
            }
        }
    }

    LaunchedEffect(rows.size, liveText.length) {
        val count = rows.size + if (liveText.isNotEmpty() || liveReasoning.isNotEmpty()) 1 else 0
        if (count > 0) listState.animateScrollToItem((count - 1).coerceAtLeast(0))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("会话", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (running) {
                        IconButton(onClick = {
                            scope.launch { try { DshClient.sessionCancel(sessionId) } catch (_: Exception) {} }
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消运行")
                        }
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(it, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }

            approval?.let { a ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("需要你的批准", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Text("工具: ${a.toolName}" + if (a.reason.isNotBlank()) "\n原因: ${a.reason}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val cur = a
                                scope.launch {
                                    try {
                                        DshClient.resolveApproval(cur.rpcId, sessionId, cur.approvalId, "allowed-once")
                                        approval = null
                                    } catch (e: Exception) { error = e.message?.take(200) }
                                }
                            }) { Text("允许一次") }
                            OutlinedButton(onClick = {
                                val cur = a
                                scope.launch {
                                    try {
                                        DshClient.resolveApproval(cur.rpcId, sessionId, cur.approvalId, "rejected")
                                        approval = null
                                    } catch (e: Exception) { error = e.message?.take(200) }
                                }
                            }) { Text("拒绝") }
                        }
                    }
                }
            }

            question?.let { q ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.medium
                ) {
                    var customInput by remember(q.rpcId) { mutableStateOf("") }
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(q.header ?: "Agent 提问", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(q.question, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        if (q.options.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                q.options.forEach { label ->
                                    Button(onClick = {
                                        val cur = q
                                        scope.launch {
                                            try {
                                                DshClient.answerQuestion(cur.rpcId, cur.id, listOf(label))
                                                question = null
                                            } catch (e: Exception) { error = e.message?.take(200) }
                                        }
                                    }) { Text(label, maxLines = 1) }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedTextField(
                                value = customInput,
                                onValueChange = { customInput = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("或输入自定义回答…") },
                                maxLines = 2,
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                            IconButton(onClick = {
                                val cur = q
                                val text = customInput.trim()
                                if (text.isEmpty()) return@IconButton
                                scope.launch {
                                    try {
                                        DshClient.answerQuestion(cur.rpcId, cur.id, emptyList(), custom = text)
                                        question = null
                                    } catch (e: Exception) { error = e.message?.take(200) }
                                }
                            }) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送回答")
                            }
                        }
                    }
                }
            }

            // 消息列表
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(rows) { row -> ChatRowView(row) }
                if (liveText.isNotEmpty() || liveReasoning.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (liveReasoning.isNotEmpty()) {
                                Text(
                                    liveReasoning.take(800),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                                        .padding(10.dp)
                                )
                            }
                            Bubble(text = liveText.ifBlank { "…" }, isUser = false, streaming = true)
                        }
                    }
                }
            }

            // 输入区
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(8.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("发送消息…") },
                        maxLines = 5
                    )
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(40.dp).padding(8.dp))
                    } else {
                        IconButton(
                            onClick = {
                                val text = input.trim()
                                if (text.isEmpty()) return@IconButton
                                input = ""
                                sending = true
                                scope.launch {
                                    try {
                                        DshClient.sessionPrompt(sessionId, text)
                                        delay(200)
                                        reload()
                                    } catch (e: Exception) {
                                        error = e.message?.take(200)
                                        input = text
                                    } finally {
                                        sending = false
                                    }
                                }
                            },
                            enabled = input.isNotBlank()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRowView(row: ChatRow) {
    when (row) {
        is ChatRow.Bubble -> {
            val isUser = row.role == "user"
            val isSystem = row.role == "system"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
            ) {
                Bubble(text = row.text, isUser = isUser, dim = isSystem, reasoning = row.reasoning)
            }
        }
        is ChatRow.Tool -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                Surface(
                    color = if (row.isError) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(Modifier.padding(8.dp)) {
                        Text(
                            (if (row.isError) "✗ " else "🔧 ") + row.name,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = if (row.isError) MaterialTheme.colorScheme.onErrorContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (row.arguments.isNotBlank()) {
                            Text(
                                row.arguments.take(120),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 2
                            )
                        }
                        row.resultPreview?.let {
                            Text(
                                it.take(200),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 4
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Bubble(
    text: String,
    isUser: Boolean,
    dim: Boolean = false,
    streaming: Boolean = false,
    reasoning: String? = null
) {
    Surface(
        color = when {
            isUser -> MaterialTheme.colorScheme.primaryContainer
            dim -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.widthIn(max = 330.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            reasoning?.let {
                Text(
                    "💭 思考过程",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    it.take(2000),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 8
                )
                Spacer(Modifier.height(6.dp))
            }
            Markdownish(text)
            if (streaming) {
                Text("▍", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
            }
        }
    }
}

/** 极简 Markdown 呈现：``` 代码块用等宽深色框，其余普通文本。 */
@Composable
private fun Markdownish(text: String) {
    val parts = text.split("```")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1) {
            val body = part.substringAfter('\n', part)
            Text(
                body.trimEnd('\n'),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    .padding(8.dp)
            )
        } else if (part.isNotEmpty()) {
            Text(
                part,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
