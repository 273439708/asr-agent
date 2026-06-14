package com.example.asrdemo.agent

import com.example.asrdemo.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** server /chat 一次调用的结构化结果(对齐 app.py ChatResponse)。 */
data class AgentToolCall(val name: String, val args: String, val result: String)

data class AgentReply(
    val reply: String,
    val toolCalls: List<AgentToolCall>,
    val changes: List<String>,
)

/**
 * 客户端 Agent 接入:把 endpoint 定稿整句 POST 到 server `/chat`。
 * 同步阻塞调用,需在工作线程使用;连接 3s / 读取 8s 超时,超时或异常抛出供上层兜底。
 */
object AgentApiClient {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    @Throws(Exception::class)
    fun chat(text: String): AgentReply {
        val payload = JSONObject().put("text", text).toString()
        val request = Request.Builder()
            .url("${BuildConfig.SERVER_BASE_URL}/chat")
            .post(payload.toRequestBody(JSON))
            .build()

        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw RuntimeException("server ${resp.code}: ${body.take(200)}")
            }
            return parse(body)
        }
    }

    private fun parse(body: String): AgentReply {
        val root = JSONObject(body)
        val calls = root.optJSONArray("tool_calls")?.let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AgentToolCall(
                    name = o.optString("name"),
                    args = o.opt("args")?.toString().orEmpty(),
                    result = o.optString("result"),
                )
            }
        } ?: emptyList()
        val changes = root.optJSONArray("changes")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList()
        return AgentReply(
            reply = root.optString("reply"),
            toolCalls = calls,
            changes = changes,
        )
    }
}
