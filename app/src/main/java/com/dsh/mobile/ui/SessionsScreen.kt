package com.dsh.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.mobile.DshClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** 会话摘要（来自 session.list）。 */
data class SessionRow(
    val sessionId: String,
    val updatedAt: Long,
    val running: Boolean,
    val blank: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(onOpenSession: (String) -> Unit, onReconfigure: () -> Unit) {
    var sessions by remember { mutableStateOf<List<SessionRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun reload() {
        try {
            val v = DshClient.sessionList()
            val items = v["items"]?.jsonArray ?: return
            sessions = items.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                SessionRow(
                    sessionId = o["sessionId"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                    updatedAt = o["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    running = o["running"]?.jsonPrimitive?.booleanOrNull ?: false,
                    blank = o["blank"]?.jsonPrimitive?.booleanOrNull ?: true
                )
            }.sortedByDescending { it.updatedAt }
            error = null
        } catch (e: Exception) {
            error = e.message?.take(200)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            reload()
            delay(3000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("会话") },
                actions = {
                    IconButton(onClick = onReconfigure) {
                        Icon(Icons.Filled.Settings, contentDescription = "服务器设置")
                    }
                }
            )
        },
        floatingActionButton = {
            if (creating) {
                CircularProgressIndicator(Modifier.size(48.dp))
            } else {
                FloatingActionButton(onClick = {
                    creating = true
                    scope.launch {
                        try {
                            val ws = DshClient.workspaceList()
                            val wid = (ws["items"]?.jsonArray?.firstOrNull() as? JsonObject)
                                ?.get("workspaceId")?.jsonPrimitive?.content
                            if (wid == null) {
                                error = "没有可用的工作区，请先在网页端创建"
                            } else {
                                val sid = DshClient.sessionCreate(wid)
                                reload()
                                onOpenSession(sid)
                            }
                        } catch (e: Exception) {
                            error = e.message?.take(200)
                        } finally {
                            creating = false
                        }
                    }
                }) {
                    Icon(Icons.Filled.Add, contentDescription = "新建会话")
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            error?.let {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        it,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            if (sessions.isEmpty() && error == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(sessions, key = { it.sessionId }) { s ->
                        Card(
                            onClick = { onOpenSession(s.sessionId) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.size(10.dp).then(
                                            Modifier.padding(0.dp)
                                        ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        StatusDot(running = s.running, blank = s.blank)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        when {
                                            s.running -> "运行中"
                                            s.blank -> "新会话"
                                            else -> "已完成"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        formatTime(s.updatedAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    s.sessionId,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusDot(running: Boolean, blank: Boolean) {
    val color = when {
        running -> Color(0xFF2196F3)   // 蓝：运行中
        blank -> MaterialTheme.colorScheme.outline // 灰：空白
        else -> Color(0xFF4CAF50)      // 绿：完成
    }
    Surface(color = color, shape = MaterialTheme.shapes.extraSmall) {
        Box(Modifier.size(10.dp))
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return ""
    val d = java.time.Instant.ofEpochMilli(ms)
        .atZone(java.time.ZoneId.systemDefault())
    val today = java.time.LocalDate.now()
    return when (d.toLocalDate()) {
        today -> String.format("%02d:%02d", d.hour, d.minute)
        else -> String.format("%02d-%02d %02d:%02d", d.monthValue, d.dayOfMonth, d.hour, d.minute)
    }
}
