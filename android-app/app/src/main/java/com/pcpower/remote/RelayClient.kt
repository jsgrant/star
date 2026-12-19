package com.pcpower.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class PcStatus(
    val power: Power,
    val agent: Boolean = false,
    val hostname: String? = null,
    val pendingShutdown: Boolean = false,
    /** "shutdown" 또는 "restart" */
    val pendingAction: String? = null,
    /** 예약된 종료/다시 시작 시각 (epoch ms) */
    val shutdownAtMs: Long? = null,
    /** PC 화면 보기가 가능한지 (화면 도우미 실행 중) */
    val screen: Boolean = false,
    /** 에이전트 토큰 불일치 등, 에이전트가 응답하지 않는 이유 */
    val agentError: String? = null,
)

enum class Power { ON, OFF }

data class Metrics(
    val cpu: Double?,
    val gpu: Double?,
    val ramPercent: Double?,
    val ramUsedGb: Double?,
    val ramTotalGb: Double?,
    val netDownBps: Double?,
    val netUpBps: Double?,
    val uptimeSeconds: Long?,
)

data class PcApp(val id: Int, val name: String, val hasIcon: Boolean)

/** PC 에서 열려 있는 창 (작업 표시줄 항목) */
data class PcWindow(val id: Long, val title: String, val process: String?, val active: Boolean, val minimized: Boolean)

data class ScreenFrame(val jpeg: ByteArray, val screenWidth: Int, val screenHeight: Int)

class RelayException(message: String) : Exception(message)

/** 사용자에게 보여 줄 실제 원인: 예) "SocketTimeoutException: connect timed out" */
internal fun describe(e: Throwable): String {
    val root = generateSequence(e) { it.cause }.last()
    return "${root.javaClass.simpleName}: ${root.message ?: "원인 정보 없음"}"
}

private fun JSONObject.optDoubleOrNull(name: String): Double? =
    if (has(name) && !isNull(name)) optDouble(name).takeIf { !it.isNaN() } else null

private fun JSONObject.optStringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotBlank() } else null

/** Talks to the NAS relay over HTTP (via Tailscale outside home). */
class RelayClient(private val baseUrl: String, private val token: String) {

    suspend fun status(): PcStatus {
        val json = request("GET", "/api/status", timeoutMs = 10000).json()
        return PcStatus(
            power = if (json.optString("power") == "on") Power.ON else Power.OFF,
            agent = json.optBoolean("agent"),
            hostname = json.optStringOrNull("hostname"),
            pendingShutdown = json.optBoolean("pendingShutdown"),
            pendingAction = json.optStringOrNull("pendingAction"),
            shutdownAtMs = json.optStringOrNull("shutdownAt")?.let {
                runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
            },
            screen = json.optBoolean("screen"),
            agentError = json.optStringOrNull("agentError"),
        )
    }

    suspend fun metrics(): Metrics {
        val j = request("GET", "/api/metrics").json()
        val ram = j.optJSONObject("ram") ?: JSONObject()
        return Metrics(
            cpu = j.optDoubleOrNull("cpu"),
            gpu = j.optDoubleOrNull("gpu"),
            ramPercent = ram.optDoubleOrNull("percent"),
            ramUsedGb = ram.optDoubleOrNull("usedGb"),
            ramTotalGb = ram.optDoubleOrNull("totalGb"),
            netDownBps = j.optDoubleOrNull("netDownBps"),
            netUpBps = j.optDoubleOrNull("netUpBps"),
            uptimeSeconds = j.optDoubleOrNull("uptimeSeconds")?.toLong(),
        )
    }

    suspend fun wake() { request("POST", "/api/wake") }

    suspend fun shutdown(delaySeconds: Int) {
        request("POST", "/api/shutdown", JSONObject().put("delaySeconds", delaySeconds))
    }

    suspend fun restart(delaySeconds: Int) {
        request("POST", "/api/restart", JSONObject().put("delaySeconds", delaySeconds))
    }

    suspend fun cancelShutdown() { request("POST", "/api/cancel") }
    suspend fun sleep() { request("POST", "/api/sleep") }
    suspend fun lock() { request("POST", "/api/lock") }

    suspend fun apps(): List<PcApp> {
        val items = request("GET", "/api/apps").json().optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            PcApp(o.optInt("id", i), o.optString("name", "?"), o.optBoolean("hasIcon"))
        }
    }

    suspend fun appIcon(id: Int): ByteArray = request("GET", "/api/apps/$id/icon").body

    suspend fun launch(id: Int) { request("POST", "/api/launch", JSONObject().put("id", id), timeoutMs = 15000) }

    suspend fun screen(width: Int, quality: Int): ScreenFrame {
        val r = request("GET", "/api/screen?w=$width&q=$quality", timeoutMs = 10000)
        return ScreenFrame(
            r.body,
            r.headers["X-Screen-Width"]?.toIntOrNull() ?: 0,
            r.headers["X-Screen-Height"]?.toIntOrNull() ?: 0,
        )
    }

    suspend fun windows(): List<PcWindow> {
        val items = request("GET", "/api/windows").json().optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            PcWindow(
                id = o.optLong("id"),
                title = o.optString("title"),
                process = o.optStringOrNull("process"),
                active = o.optBoolean("active"),
                minimized = o.optBoolean("minimized"),
            )
        }
    }

    suspend fun windowIcon(id: Long): ByteArray = request("GET", "/api/windows/$id/icon").body

    /** action: activate / minimize / maximize / close */
    suspend fun windowAction(id: Long, action: String) { request("POST", "/api/windows/$id/$action") }

    suspend fun input(event: JSONObject) { request("POST", "/api/input", event, timeoutMs = 5000) }

    private class Response(val body: ByteArray, val headers: Map<String, String>) {
        fun json(): JSONObject = runCatching { JSONObject(String(body)) }.getOrDefault(JSONObject())
    }

    private suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        timeoutMs: Int = 8000,
    ): Response = withContext(Dispatchers.IO) {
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
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                val err = runCatching { JSONObject(String(bytes)).optString("error") }.getOrNull()
                throw RelayException(
                    when {
                        code == 401 -> "앱 토큰이 맞지 않습니다. 설정을 확인하세요"
                        // 중계 서버가 이 기능을 모름 = NAS 의 relay.py 가 예전 버전
                        code == 404 && err == "not found" ->
                            "NAS 중계 서버가 예전 버전입니다. 새 relay.py 를 올리고 작업 스케줄러 작업을 다시 실행하세요"
                        !err.isNullOrBlank() -> err
                        else -> "NAS 오류 ($code)"
                    }
                )
            }
            val headers = conn.headerFields.orEmpty()
                .filterKeys { it != null }
                .mapValues { it.value.firstOrNull().orEmpty() }
                .mapKeys { it.key!! }
            Response(bytes, java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply { putAll(headers) })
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
