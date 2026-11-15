package com.dsh.mobile

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * DSH 网页端同源协议客户端（依据 deepseek-harness 源码逆向）。
 *
 * - 鉴权: GET /?token=<launchToken> → 303 + Set-Cookie(dsh-auth-*, HttpOnly, SameSite=Strict)
 *   之后所有请求由 CookieJar 自动携带 Cookie；URL 参数保留兜底。
 * - Unary RPC:  POST /api/{method}  body={type:"client-request",rpcId,method,payload}
 *   resp={type:"server-response",rpcId,result:{ok,value|error}}
 * - 事件流: WebSocket /api/events.mux（mux 帧）/ /api/events.host（host 帧）
 *   文本帧 = {type:"server-request",rpcId,payload:<MuxFrame|HostFrame>}
 * - 应答: POST /api/respond {type:"client-response",rpcId,result:{ok,value}}
 *   审批 value={sessionId,approvalId,outcome:"allowed-once"|"rejected"}
 *   提问 value={answers:[{id,selected:[label...],custom?}]}
 *
 * 会话事件类型（SessionEventMap 权威词汇表）:
 *   turn/start turn/end step/start step/end
 *   user/message assistant/message assistant/attempt developer/message system/message
 *   tool/call{callId,name,arguments} tool/result{message, error?, meta?}
 *   request/context request/header session/end-seed
 * 流式瞬态事件: assistant/live-chunk{attemptId,turn,step,chunk}
 *   chunk: block-start | text-delta{text} | reasoning-delta{text} | tool-call-delta | block-end | usage | finish
 * 内容块: text | reasoning | image | file | tool-call | tool-addition | tool-removal
 */
object DshClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val cookieJar = object : CookieJar {
        private val store = LinkedHashMap<String, List<Cookie>>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            store[url.host] = cookies
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host] ?: emptyList()
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .cookieJar(cookieJar)
        .build()

    @Volatile var baseUrl: String = ""
    @Volatile var token: String = ""
    @Volatile var hostVersion: String = ""

    fun isConfigured() = baseUrl.isNotBlank()

    fun configure(url: String, tokenValue: String = "") {
        baseUrl = url.trimEnd('/')
        token = tokenValue.trim()
    }

    private fun buildUrl(path: String, ws: Boolean = false): String {
        val builder = (baseUrl + path).toHttpUrlOrNull()?.newBuilder()
            ?: return baseUrl + path
        if (token.isNotBlank()) builder.addQueryParameter("token", token)
        if (ws) builder.scheme(if (builder.build().isHttps) "wss" else "ws")
        return builder.build().toString()
    }

    /** 鉴权引导：带 token 访问首页 → 303 + Set-Cookie（源码 authorizeIndex 流程）。 */
    fun bootstrap() {
        val req = Request.Builder().url(buildUrl("/")).get().build()
        client.newCall(req).execute().use { resp ->
            if (resp.code >= 500) throw IOException("服务异常：HTTP ${resp.code}")
        }
    }

    /** 一键配置：粘贴完整网址（含 ?token=...）或纯地址，自动拆分。 */
    fun parseAndConfigure(input: String) {
        val s = input.trim()
        val full = if (s.contains("://")) s else "http://$s"
        val url = full.toHttpUrlOrNull() ?: throw IllegalArgumentException("无法解析这个地址")
        val explicitPort = Regex("://[^/]+:(\\d+)").find(full)?.groupValues?.get(1)?.toIntOrNull()
        val port = explicitPort ?: 3080
        baseUrl = "${url.scheme}://${url.host}:$port"
        token = url.queryParameter("token") ?: ""
    }

    private fun post(path: String, body: JsonObject): JsonObject {
        val req = Request.Builder()
            .url(buildUrl(path))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: throw IOException("HTTP ${resp.code}: 空响应")
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${text.take(300)}")
            return json.parseToJsonElement(text).jsonObject
        }
    }

    /** 发起一次 unary RPC 调用，成功返回 value (JsonObject)，失败抛 IOException。 */
    suspend fun rpc(method: String, payload: JsonObject = JsonObject(emptyMap())): JsonObject =
        withContext(Dispatchers.IO) {
            val message = buildJsonObject {
                put("type", "client-request")
                put("rpcId", UUID.randomUUID().toString())
                put("method", method)
                put("payload", payload)
            }
            val full = post("/api/$method", message)
            val result = full["result"]?.jsonObject
                ?: throw IOException("响应缺少 result: ${full.toString().take(300)}")
            if (result["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                throw IOException("RPC $method 失败: ${result.toString().take(300)}")
            }
            result["value"]?.jsonObject ?: JsonObject(emptyMap())
        }

    /** 回应服务端发起的请求（审批 / 提问）。 */
    suspend fun respond(rpcId: String, value: JsonObject) = withContext(Dispatchers.IO) {
        val message = buildJsonObject {
            put("type", "client-response")
            put("rpcId", rpcId)
            put("result", buildJsonObject {
                put("ok", true)
                put("value", value)
            })
        }
        post("/api/respond", message)
    }

    /** WebSocket 重连专用作用域。 */
    private val wsScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** 打开 WebSocket 事件流，文本帧解析为 (rpcId, frame)；断线自动重连。 */
    fun stream(path: String): Flow<Pair<String, JsonObject>> = callbackFlow {
        var socket: WebSocket? = null
        var closed = false

        fun connect() {
            if (closed) return
            val request = Request.Builder().url(buildUrl(path, ws = true)).build()
            socket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val full = json.parseToJsonElement(text).jsonObject
                        val rpcId = full["rpcId"]?.jsonPrimitive?.content ?: return
                        val payload = full["payload"]?.jsonObject ?: return
                        trySend(rpcId to payload)
                    } catch (_: Exception) {}
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!closed) wsScope.launch { delay(2000); connect() }
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!closed) wsScope.launch { delay(2000); connect() }
                }
            })
        }

        connect()
        awaitClose {
            closed = true
            socket?.close(1000, null)
        }
    }

    // ---------- 便捷封装 ----------

    suspend fun hostDescribe(): JsonObject = rpc("host.describe")
    suspend fun workspaceList(): JsonObject = rpc("workspace.list")
    suspend fun sessionList(): JsonObject = rpc("session.list")

    suspend fun sessionCreate(workspaceId: String): String {
        val v = rpc("session.create", buildJsonObject { put("workspaceId", workspaceId) })
        return v["sessionId"]?.jsonPrimitive?.content
            ?: throw IOException("session.create 未返回 sessionId")
    }

    suspend fun sessionHistory(sessionId: String): JsonObject =
        rpc("session.history", buildJsonObject {
            put("sessionId", sessionId)
            put("maxMessages", 400)
        })

    suspend fun sessionPrompt(sessionId: String, text: String) {
        rpc("session.prompt", buildJsonObject {
            put("sessionId", sessionId)
            put("mode", "queue")
            put("content", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", text)
                })
            })
        })
    }

    suspend fun sessionCancel(sessionId: String) {
        rpc("session.cancel", buildJsonObject { put("sessionId", sessionId) })
    }

    /** 审批应答（源码 approvals.schema：outcome ∈ allowed-once | rejected）。 */
    suspend fun resolveApproval(rpcId: String, sessionId: String, approvalId: String, outcome: String) {
        respond(rpcId, buildJsonObject {
            put("sessionId", sessionId)
            put("approvalId", approvalId)
            put("outcome", outcome)
        })
    }

    /** 提问应答（源码 ui-user-questions：answers[].selected = 选中 label 数组；custom = 自定义文本）。 */
    suspend fun answerQuestion(rpcId: String, questionId: String, selectedLabels: List<String>, custom: String? = null) {
        respond(rpcId, buildJsonObject {
            put("answers", buildJsonArray {
                add(buildJsonObject {
                    put("id", questionId)
                    put("selected", buildJsonArray { selectedLabels.forEach { add(JsonPrimitive(it)) } })
                    if (!custom.isNullOrBlank()) put("custom", custom)
                })
            })
        })
    }
}

// ---------- JSON 便捷工具 ----------
// jsonObject / jsonArray 直接使用 kotlinx.serialization.json 内置扩展。

/** 递归收集某 type 内容块的 text 字段。 */
fun collectTextBlocks(el: JsonElement?, blockType: String = "text", out: MutableList<String> = mutableListOf()): MutableList<String> {
    when (el) {
        is JsonObject -> {
            if (el["type"]?.jsonPrimitive?.contentOrNull == blockType) {
                el["text"]?.jsonPrimitive?.contentOrNull?.let { out.add(it) }
            }
            for ((_, v) in el) collectTextBlocks(v, blockType, out)
        }
        is JsonArray -> for (v in el) collectTextBlocks(v, blockType, out)
        else -> {}
    }
    return out
}
