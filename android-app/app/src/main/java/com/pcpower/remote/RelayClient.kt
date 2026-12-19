package com.pcpower.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class PcStatus(
    val power: Power,
    val agent: Boolean = false,
    val hostname: String? = null,
    val pendingShutdown: Boolean = false,
)

enum class Power { ON, OFF }

class RelayException(message: String) : Exception(message)

/** 사용자에게 보여 줄 실제 원인: 예) "SocketTimeoutException: connect timed out" */
internal fun describe(e: Throwable): String {
    val root = generateSequence(e) { it.cause }.last()
    return "${root.javaClass.simpleName}: ${root.message ?: "원인 정보 없음"}"
}

/** Talks to the NAS relay over HTTP (via Tailscale outside home). */
class RelayClient(private val baseUrl: String, private val token: String) {

    suspend fun status(): PcStatus {
        val json = request("GET", "/api/status", timeoutMs = 10000)
        return PcStatus(
            power = if (json.optString("power") == "on") Power.ON else Power.OFF,
            agent = json.optBoolean("agent"),
            hostname = json.optString("hostname").takeIf { it.isNotBlank() && it != "null" },
            pendingShutdown = json.optBoolean("pendingShutdown"),
        )
    }

    suspend fun wake() { request("POST", "/api/wake") }

    suspend fun shutdown(delaySeconds: Int) {
        request("POST", "/api/shutdown", JSONObject().put("delaySeconds", delaySeconds))
    }

    suspend fun cancelShutdown() { request("POST", "/api/cancel") }

    private suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        timeoutMs: Int = 8000,
    ): JSONObject = withContext(Dispatchers.IO) {
        val conn = try {
            URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw RelayException("NAS 주소 형식이 올바르지 않습니다")
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            if (method == "POST") {
                conn.doOutput = true
                conn.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            when {
                code == 401 -> throw RelayException("토큰이 맞지 않습니다. 설정을 확인하세요")
                code !in 200..299 -> throw RelayException(json.optString("error", "NAS 오류 ($code)"))
            }
            json
        } catch (e: RelayException) {
            throw e
        } catch (e: IOException) {
            throw RelayException(
                "NAS에 연결할 수 없습니다. Tailscale 연결을 확인하세요\n(${describe(e)})"
            )
        } catch (e: RuntimeException) {
            // 예: 토큰에 헤더로 보낼 수 없는 문자가 있거나, 앱 네트워크 권한이 막힌 경우
            throw RelayException("요청을 보낼 수 없습니다\n(${describe(e)})")
        } finally {
            conn.disconnect()
        }
    }
}
