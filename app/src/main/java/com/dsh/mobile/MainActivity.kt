package com.dsh.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.navigation.compose.*
import com.dsh.mobile.ui.ConnectScreen
import com.dsh.mobile.ui.ChatScreen
import com.dsh.mobile.ui.SessionsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 启动时恢复上次保存的连接配置
        val prefs = getSharedPreferences("dsh", MODE_PRIVATE)
        DshClient.baseUrl = prefs.getString("base", "") ?: ""
        DshClient.token = prefs.getString("token", "") ?: ""
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(
                colorScheme = if (dark) darkScheme() else lightScheme(),
                typography = Typography()
            ) {
                val nav = rememberNavController()
                val start = if (DshClient.isConfigured()) "sessions" else "connect"
                NavHost(nav, startDestination = start) {
                    composable("connect") {
                        ConnectScreen(onConnected = {
                            nav.navigate("sessions") { popUpTo("connect") { inclusive = true } }
                        })
                    }
                    composable("sessions") {
                        SessionsScreen(
                            onOpenSession = { sid -> nav.navigate("chat/$sid") },
                            onReconfigure = {
                                nav.navigate("connect") { launchSingleTop = true }
                            }
                        )
                    }
                    composable("chat/{sessionId}") { entry ->
                        val sid = entry.arguments?.getString("sessionId") ?: ""
                        ChatScreen(sessionId = sid, onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }
}

/** LibChecker 风格的 M3 配色：紫色主色 + 深浅两套。 */
private fun lightScheme() = lightColorScheme(
    primary = androidx.compose.ui.graphics.Color(0xFF6200EE),
    onPrimary = androidx.compose.ui.graphics.Color.White,
    primaryContainer = androidx.compose.ui.graphics.Color(0xFFEADDFF),
    secondary = androidx.compose.ui.graphics.Color(0xFF625B71)
)

private fun darkScheme() = darkColorScheme(
    primary = androidx.compose.ui.graphics.Color(0xFFB1B8DF),
    primaryContainer = androidx.compose.ui.graphics.Color(0xFF45456A),
    secondary = androidx.compose.ui.graphics.Color(0xFFCBC2DB)
)
