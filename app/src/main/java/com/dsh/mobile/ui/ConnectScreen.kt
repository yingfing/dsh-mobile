package com.dsh.mobile.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dsh.mobile.DshClient
import kotlinx.coroutines.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(onConnected: () -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(DshClient.baseUrl.ifBlank { "http://" }) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save() {
        ctx.getSharedPreferences("dsh", Context.MODE_PRIVATE).edit()
            .putString("base", DshClient.baseUrl)
            .putString("token", DshClient.token)
            .apply()
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("连接到 DSH") }) }
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "电脑上启动 DSH 后，会打印一条网址（含 ?token=...）。\n把那条完整网址复制过来粘贴到下面即可，一步搞定。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("粘贴 DSH 网址") },
                placeholder = { Text("http://192.168.0.5:3080/?token=...") },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    busy = true
                    status = "连接中…"
                    scope.launch {
                        try {
                            DshClient.parseAndConfigure(url)
                            withContext(Dispatchers.IO) { DshClient.bootstrap() }
                            val v = DshClient.hostDescribe()
                            DshClient.hostVersion =
                                v["version"]?.toString()?.trim('"') ?: "未知"
                            save()
                            status = "已连接 · DSH ${DshClient.hostVersion}"
                            onConnected()
                        } catch (e: Exception) {
                            status = "连接失败：${e.message?.take(160)}\n提示：网址必须包含完整的 ?token=..."
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && url.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "连接中…" else "连接") }
            if (status.isNotEmpty()) {
                Text(status, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
