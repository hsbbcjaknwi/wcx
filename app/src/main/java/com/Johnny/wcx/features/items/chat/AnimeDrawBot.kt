package com.Johnny.wcx.features.items.chat

import android.annotation.SuppressLint
import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.core.models.MessageType
import com.Johnny.wcx.features.api.core.models.WeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Visibility
import com.composables.icons.materialsymbols.outlined.Visibility_off
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// =============================================================================
// Pure top-level JVM-safe helpers (MUST NOT reference BaseFeature/Xposed/Android)
// =============================================================================

internal const val ANIME_DRAW_DEFAULT_BASE_URL = "http://192.168.137.1:8200"
internal const val ANIME_DRAW_DEFAULT_PREFIX = "/画"
internal const val ANIME_DRAW_DEFAULT_PORT = 8200
internal const val ANIME_DRAW_DEDUP_MAX_SIZE = 128
internal const val ANIME_DRAW_FILEHELPER_WXID = "filehelper"
internal const val ANIME_DRAW_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
internal const val ANIME_DRAW_CACHE_MAX_BYTES = 50L * 1024L * 1024L

internal val ANIME_DRAW_JSON = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

private val WECHAT_MENTION_WITH_FOUR_PER_EM_REGEX = Regex("""@[^@\u2005\r\n]+?\u2005""")
private val WECHAT_LEADING_MENTION_REGEX = Regex("""^(?:@[^\s\u2005\u3000]+[\s\u3000]+)+""")
private val GROUP_SENDER_PREFIX_REGEX = Regex("""^[^\s:]+:\r?\n""")

internal data class AnimeDrawParsedCommand(
    val prompt: String,
    val widthOverride: Int? = null,
    val heightOverride: Int? = null,
    val shortcutLabel: String? = null,
)

internal data class AnimeDrawTriggerDecision(
    val matched: Boolean,
    val isSelfTrigger: Boolean = false,
    val command: AnimeDrawParsedCommand? = null,
)

@Serializable
internal data class AnimeDrawHealthResponse(
    val ok: Boolean = false,
    val comfy_online: Boolean = false,
    val queue_size: Int = 0,
    val busy: Boolean = false,
    val mode: String = "",
    val default_width: Int = 0,
    val default_height: Int = 0,
    val default_steps: Int = 0,
    val encoder: String = "",
)

@Serializable
internal data class AnimeDrawErrorResponse(
    val ok: Boolean = false,
    val error: String = "",
    val detail: String = "",
)

internal fun isAnimeDrawGroupWxId(talker: String): Boolean =
    talker.endsWith("@chatroom") || talker.endsWith("@im.chatroom")

internal fun isAnimeDrawCommandWhitespace(ch: Char): Boolean =
    ch == ' ' || ch == '\u3000' || ch == '\u2005' || ch == '\n' || ch == '\t' || ch == '\r'

internal fun normalizeAnimeDrawBaseUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host ?: return null
    if (host.isBlank()) return null
    if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val port = uri.port
    if (port != -1 && port !in 1..65535) return null

    val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    val portPart = if (port != -1) ":$port" else ""
    val pathPart = uri.rawPath.orEmpty().trimEnd('/')
    return "$scheme://$hostPart$portPart$pathPart"
}

internal fun extractAnimeDrawPort(normalizedUrl: String): Int {
    val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return ANIME_DRAW_DEFAULT_PORT
    return when {
        uri.port in 1..65535 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }
}

internal fun stripAnimeDrawGroupSenderPrefix(rawContent: String): String =
    GROUP_SENDER_PREFIX_REGEX.replaceFirst(rawContent, "")

internal fun stripAnimeDrawWeChatMentions(text: String): String {
    var result = WECHAT_MENTION_WITH_FOUR_PER_EM_REGEX.replace(text, " ")
    result = result.trimStart { isAnimeDrawCommandWhitespace(it) }
    result = WECHAT_LEADING_MENTION_REGEX.replaceFirst(result, "")
    return result
}

internal fun parseAnimeDrawCommand(
    rawText: String,
    prefix: String = ANIME_DRAW_DEFAULT_PREFIX,
    stripMentions: Boolean = false,
): AnimeDrawParsedCommand? {
    val cleanPrefix = prefix.trim()
    if (cleanPrefix.isEmpty()) return null

    val cleaned = if (stripMentions) stripAnimeDrawWeChatMentions(rawText) else rawText
    val trimmedStart = cleaned.trimStart { isAnimeDrawCommandWhitespace(it) }
    if (!trimmedStart.startsWith(cleanPrefix)) return null

    val afterPrefix = trimmedStart.substring(cleanPrefix.length)
    // Must be followed by whitespace so `/画质` or `/画面` are strictly rejected
    if (afterPrefix.isEmpty() || !isAnimeDrawCommandWhitespace(afterPrefix[0])) return null

    val body = afterPrefix.trim { isAnimeDrawCommandWhitespace(it) }
    if (body.isEmpty()) return null

    // Reject bare aspect shortcut with no prompt (e.g. "/画 横" or "/画 竖   ")
    if (body.length == 1 && (body[0] == '横' || body[0] == '竖' || body[0] == '方')) return null

    // Optional aspect shortcut token right after prefix: 横 / 竖 / 方 + whitespace
    if (body.length >= 2 && isAnimeDrawCommandWhitespace(body[1])) {
        val shortcut = when (body[0]) {
            '横' -> Triple(1152, 896, "横图")
            '竖' -> Triple(896, 1152, "竖图")
            '方' -> Triple(1024, 1024, "方图")
            else -> null
        }
        if (shortcut != null) {
            val rest = body.substring(1).trim { isAnimeDrawCommandWhitespace(it) }
            if (rest.isEmpty()) return null
            return AnimeDrawParsedCommand(
                prompt = rest,
                widthOverride = shortcut.first,
                heightOverride = shortcut.second,
                shortcutLabel = shortcut.third,
            )
        }
    }

    return AnimeDrawParsedCommand(prompt = body)
}

internal fun evaluateAnimeDrawTrigger(
    rawContent: String,
    talker: String,
    isTextMessage: Boolean,
    isSelfSender: Boolean,
    isAtMe: Boolean,
    selfEnabled: Boolean,
    selfTalkers: Set<String>,
    groupEnabled: Boolean,
    groupTalkers: Set<String>,
    prefix: String = ANIME_DRAW_DEFAULT_PREFIX,
): AnimeDrawTriggerDecision {
    if (!isTextMessage || talker.isBlank() || rawContent.isBlank()) {
        return AnimeDrawTriggerDecision(false)
    }

    return if (isSelfSender) {
        if (!selfEnabled || talker !in selfTalkers) return AnimeDrawTriggerDecision(false)
        val cmd = parseAnimeDrawCommand(rawContent, prefix = prefix, stripMentions = false)
            ?: return AnimeDrawTriggerDecision(false)
        AnimeDrawTriggerDecision(matched = true, isSelfTrigger = true, command = cmd)
    } else {
        if (!groupEnabled || !isAnimeDrawGroupWxId(talker) || talker !in groupTalkers || !isAtMe) {
            return AnimeDrawTriggerDecision(false)
        }
        val body = stripAnimeDrawGroupSenderPrefix(rawContent)
        val cmd = parseAnimeDrawCommand(body, prefix = prefix, stripMentions = true)
            ?: return AnimeDrawTriggerDecision(false)
        AnimeDrawTriggerDecision(matched = true, isSelfTrigger = false, command = cmd)
    }
}

internal fun sanitizeAnimeDrawReply(
    text: String,
    prefix: String = ANIME_DRAW_DEFAULT_PREFIX,
): String {
    val cleanPrefix = prefix.trim()
    if (cleanPrefix.isEmpty() || !text.contains(cleanPrefix)) return text
    val replacement = if (cleanPrefix == "「指令」") "[cmd]" else "「指令」"
    var out = text
    while (out.contains(cleanPrefix)) {
        out = out.replace(cleanPrefix, replacement)
    }
    return out
}

internal class AnimeDrawDedupCache(private val maxEntries: Int = ANIME_DRAW_DEDUP_MAX_SIZE) {
    private val map = object : LinkedHashMap<String, Boolean>(maxEntries + 1, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > maxEntries
    }

    fun markIfNew(talker: String, serverId: Long, msgId: Long): Boolean {
        val key = when {
            serverId > 0L -> "s:$talker:$serverId"
            msgId > 0L -> "m:$talker:$msgId"
            else -> return true
        }
        synchronized(map) {
            if (map.containsKey(key)) return false
            map[key] = true
            return true
        }
    }

    fun clear() {
        synchronized(map) { map.clear() }
    }

    fun size(): Int = synchronized(map) { map.size }
}

internal fun isAnimeDrawCooldownActive(
    lastTimestampMs: Long?,
    nowMs: Long,
    cooldownSeconds: Int,
): Boolean {
    if (cooldownSeconds <= 0 || lastTimestampMs == null) return false
    if (nowMs < lastTimestampMs) return false
    return (nowMs - lastTimestampMs) < cooldownSeconds * 1000L
}

internal fun resolveAnimeDrawFormat(xFormatHeader: String?, contentType: String?, requestedFormat: String): String {
    val hint = xFormatHeader?.trim()?.lowercase().orEmpty()
    if (hint == "png") return "png"
    if (hint == "jpg" || hint == "jpeg") return "jpg"
    val ct = contentType?.trim()?.lowercase().orEmpty()
    if (ct.contains("image/png")) return "png"
    if (ct.contains("image/jpeg") || ct.contains("image/jpg")) return "jpg"
    return if (requestedFormat.equals("png", ignoreCase = true)) "png" else "jpg"
}

internal fun buildAnimeDrawRequestJson(
    prompt: String,
    width: Int?,
    height: Int?,
    steps: Int?,
    format: String,
    timeoutSeconds: Int,
): String = buildJsonObject {
    put("prompt", prompt)
    if (width != null && height != null) {
        put("width", width)
        put("height", height)
    }
    if (steps != null && steps in 4..20) {
        put("steps", steps)
    }
    put("format", if (format.equals("png", ignoreCase = true)) "png" else "jpg")
    put("auto_start_comfy", true)
    put("timeout_s", timeoutSeconds.coerceIn(15, 240))
}.toString()

internal fun formatAnimeDrawHealthSummary(jsonBody: String, latencyMs: Long): String {
    val parsed = runCatching {
        ANIME_DRAW_JSON.decodeFromString(AnimeDrawHealthResponse.serializer(), jsonBody)
    }.getOrNull() ?: return "服务已响应（${latencyMs}ms），但返回格式异常。"

    val comfyState = if (parsed.comfy_online) "在线" else "离线（生图时将尝试自动启动）"
    val busyState = if (parsed.busy) "生成中" else "空闲"
    val encoderLabel = parsed.encoder.ifBlank { "未知" }
    val sizeLabel = if (parsed.default_width > 0 && parsed.default_height > 0) {
        "${parsed.default_width}×${parsed.default_height}"
    } else {
        "默认"
    }
    return buildString {
        append("连接成功（${latencyMs}ms）\n")
        append("ComfyUI：$comfyState | 状态：$busyState\n")
        append("队列：${parsed.queue_size} | 编码：$encoderLabel | 默认尺寸：$sizeLabel")
        if (parsed.default_steps > 0) append(" | 步数：${parsed.default_steps}")
    }
}

internal fun classifyAnimeDrawError(
    statusCode: Int?,
    errorBody: String?,
    throwable: Throwable?,
    port: Int = ANIME_DRAW_DEFAULT_PORT,
): String {
    if (throwable != null) {
        val msg = throwable.message.orEmpty()
        if (msg.contains("CLEARTEXT", ignoreCase = true)) {
            return "系统拦截了明文 HTTP（CLEARTEXT）。需检查微信网络配置（network_security_config）是否放行局域网明文流量，或改用 HTTPS。"
        }
        return when (throwable) {
            is SocketTimeoutException ->
                "连接或响应超时，请确认手机与电脑处于同一热点/局域网，且电脑防火墙已放行 TCP $port 端口。"
            is ConnectException, is NoRouteToHostException, is UnknownHostException ->
                "无法连接服务器，请确认地址正确、电脑端 bot_server.py 已启动（端口 $port），且防火墙已放行。"
            else ->
                "网络异常：${throwable.javaClass.simpleName}" + if (msg.isNotBlank()) "（${msg.take(80)}）" else ""
        }
    }

    val parsedDetail = errorBody?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching {
            val err = ANIME_DRAW_JSON.decodeFromString(AnimeDrawErrorResponse.serializer(), raw)
            listOf(err.error, err.detail).filter { it.isNotBlank() }.joinToString(": ")
        }.getOrNull()
    }.orEmpty().take(80)

    return when (statusCode) {
        401 -> "Token 校验失败（401），请核对与电脑端 bot_config.json 一致的 X-Bot-Token。"
        413 -> "请求内容过长（413），请缩短提示词。"
        429 -> "生图队列已满（429），请稍后再试。"
        503 -> "ComfyUI 暂不可用（503），请确认电脑端 AnimeStudio / ComfyUI 状态。"
        504 -> "生图超时（504），可稍后重试或调大超时时间。"
        400 -> if (parsedDetail.isNotBlank()) "参数无效（400）：$parsedDetail" else "请求参数无效（400）。"
        null -> "未知错误。"
        else -> if (parsedDetail.isNotBlank()) "服务返回 HTTP $statusCode：$parsedDetail" else "服务返回 HTTP $statusCode。"
    }
}

internal fun formatAnimeDrawStatusMessage(
    stage: String,
    width: Int? = null,
    height: Int? = null,
    steps: Int? = null,
    queuePos: Int = 0,
    elapsedS: String? = null,
    errorReason: String? = null,
): String = when (stage) {
    "queued" -> "Queued (#${queuePos.coerceAtLeast(1)}). Waiting for current job..."
    "starting_comfy" -> "Starting ComfyUI..."
    "generating" -> {
        val w = width ?: 0
        val h = height ?: 0
        val s = steps ?: 0
        when {
            w > 0 && h > 0 && s > 0 -> "Generating (${w}x${h}, ${s} steps)..."
            w > 0 && h > 0 -> "Generating (${w}x${h})..."
            s > 0 -> "Generating (${s} steps)..."
            else -> "Generating..."
        }
    }
    "done" -> {
        val cleanElapsed = elapsedS?.trim().orEmpty()
        if (cleanElapsed.isNotEmpty()) "Done! (${cleanElapsed}s)" else "Done!"
    }
    "failed" -> "Failed: ${errorReason?.trim()?.ifEmpty { "unknown error" }?.take(120) ?: "unknown error"}"
    else -> "Working..."
}

internal fun classifyAnimeDrawErrorEn(
    statusCode: Int?,
    errorBody: String?,
    throwable: Throwable?,
    port: Int = ANIME_DRAW_DEFAULT_PORT,
): String {
    if (throwable != null) {
        val msg = throwable.message.orEmpty()
        if (msg.contains("CLEARTEXT", ignoreCase = true)) {
            return "CLEARTEXT HTTP blocked by Android network policy"
        }
        return when (throwable) {
            is SocketTimeoutException -> "request timed out (check PC port $port)"
            is ConnectException, is NoRouteToHostException, is UnknownHostException ->
                "cannot reach PC bridge (port $port)"
            else -> throwable.javaClass.simpleName + if (msg.isNotBlank()) ": ${msg.take(60)}" else ""
        }
    }
    val parsedDetail = errorBody?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching {
            val err = ANIME_DRAW_JSON.decodeFromString(AnimeDrawErrorResponse.serializer(), raw)
            listOf(err.error, err.detail).filter { it.isNotBlank() }.joinToString(": ")
        }.getOrNull()
    }.orEmpty().take(80)
    return when (statusCode) {
        401 -> "invalid X-Bot-Token (401)"
        413 -> "prompt too large (413)"
        429 -> "queue full (429), try again later"
        503 -> "ComfyUI unavailable (503)"
        504 -> "generation timed out (504)"
        400 -> if (parsedDetail.isNotBlank()) "bad request (400): $parsedDetail" else "bad request (400)"
        null -> "unknown error"
        else -> if (parsedDetail.isNotBlank()) "HTTP $statusCode: $parsedDetail" else "HTTP $statusCode"
    }
}

// =============================================================================
// Feature Implementation
// =============================================================================

@SuppressLint("SetTextI18n")
@Feature(
    name = "AI 生图助手",
    categories = ["聊天"],
    description = "通过局域网/热点直连 AnimeStudio (Krea-2)，支持自己会话 /画 与指定群 @我 /画 快速出图"
)
object AnimeDrawBot : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "AnimeDrawBot"
    private const val HEADER_BOT_TOKEN = "X-Bot-Token"
    private const val CACHE_SUBDIR = "WCX/anime_draw"
    private const val HEALTH_TIMEOUT_S = 5L
    private const val DRAW_MIN_TIMEOUT_S = 30
    private const val DRAW_MAX_TIMEOUT_S = 240
    private const val GROUP_COOLDOWN_MAX_S = 300

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    // ==================== 偏好设置 ====================
    private var baseUrl by prefOption("anime_draw_base_url", ANIME_DRAW_DEFAULT_BASE_URL)
    private var botToken by prefOption("anime_draw_token", "")
    private var outputFormat by prefOption("anime_draw_format", "jpg")
    private var sizePreset by prefOption("anime_draw_size_preset", "default")
    private var stepsOverride by prefOption("anime_draw_steps", 0)
    private var commandPrefix by prefOption("anime_draw_prefix", ANIME_DRAW_DEFAULT_PREFIX)
    private var groupCooldownSeconds by prefOption("anime_draw_group_cooldown", 5)
    private var selfCooldownSeconds by prefOption("anime_draw_self_cooldown", 0)
    private var timeoutSeconds by prefOption("anime_draw_timeout_s", 120)

    private var selfEnabled by prefOption("anime_draw_self_enabled", false)
    private var selfTalkers by prefOption("anime_draw_self_talkers", emptySet<String>())

    private var groupEnabled by prefOption("anime_draw_group_enabled", false)
    private var groupTalkers by prefOption("anime_draw_group_talkers", emptySet<String>())

    private var toastOnSelfTrigger by prefOption("anime_draw_toast_self", true)
    private var replyOnError by prefOption("anime_draw_reply_error", true)
    private var replyOnStart by prefOption("anime_draw_reply_status", true)

    // ==================== 运行时状态 ====================
    private val dedupCache = AnimeDrawDedupCache(ANIME_DRAW_DEDUP_MAX_SIZE)
    private val cooldownMap = HashMap<String, Long>()
    private val fileSeq = AtomicLong(0L)

    @Volatile
    private var ioScope: CoroutineScope? = null

    private val baseHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .connectTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(130, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun drawClient(readTimeoutSeconds: Long): OkHttpClient {
        val clamped = readTimeoutSeconds.coerceIn(25L, 260L)
        return if (clamped == 130L) {
            baseHttpClient
        } else {
            baseHttpClient.newBuilder()
                .readTimeout(clamped, TimeUnit.SECONDS)
                .build()
        }
    }

    private val healthClient: OkHttpClient by lazy {
        baseHttpClient.newBuilder()
            .connectTimeout(HEALTH_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(HEALTH_TIMEOUT_S, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    override fun onEnable() {
        if (ioScope == null) {
            ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        ioScope?.cancel()
        ioScope = null
        dedupCache.clear()
        synchronized(cooldownMap) { cooldownMap.clear() }
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 消息拦截（微秒级快路径） ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val prefix = commandPrefix.trim()
        if (prefix.isEmpty()) return

        // Fast-path: check raw content contains prefix BEFORE MessageInfo / XML parsing
        val rawContent = values.getAsString("content") ?: return
        if (!rawContent.contains(prefix)) return

        val rawType = values.getAsInteger("type")
        @Suppress("DEPRECATION")
        if (rawType != null && rawType != MessageType.TEXT.code) return

        val talker = values.getAsString("talker") ?: return
        if (talker.isBlank()) return

        val isSelf = (values.getAsInteger("isSend") ?: 0) != 0
        if (isSelf) {
            if (!selfEnabled || talker !in selfTalkers) return
        } else {
            if (!groupEnabled || !isAnimeDrawGroupWxId(talker) || talker !in groupTalkers) return
        }

        val msgInfo = runCatching { MessageInfo.fromContentValues(values) }.getOrNull() ?: return
        val isText = runCatching { msgInfo.type?.isText == true }.getOrDefault(false)
        if (!isText) return
        // Avoid accidental re-trigger from quoted XML payloads containing historical `/画` commands
        val typeCode = runCatching { msgInfo.typeCode }.getOrDefault(0)
        if (typeCode == MessageType.QUOTE.code) return

        val msgContent = runCatching { msgInfo.content }.getOrNull() ?: return
        val msgIsSelf = runCatching { msgInfo.isSelfSender }.getOrDefault(isSelf)
        val isAtMe = if (msgIsSelf) false else runCatching { msgInfo.isAtMe }.getOrDefault(false)
        val decision = evaluateAnimeDrawTrigger(
            rawContent = msgContent,
            talker = talker,
            isTextMessage = true,
            isSelfSender = msgIsSelf,
            isAtMe = isAtMe,
            selfEnabled = selfEnabled,
            selfTalkers = selfTalkers,
            groupEnabled = groupEnabled,
            groupTalkers = groupTalkers,
            prefix = prefix,
        )
        if (!decision.matched) return
        val cmd = decision.command ?: return

        val serverId = runCatching { msgInfo.serverId }.getOrDefault(0L)
        val msgId = runCatching { msgInfo.id }.getOrDefault(0L)
        if (!dedupCache.markIfNew(talker, serverId, msgId)) return

        val now = System.currentTimeMillis()
        val cooldown = (if (decision.isSelfTrigger) selfCooldownSeconds else groupCooldownSeconds)
            .coerceIn(0, GROUP_COOLDOWN_MAX_S)
        if (cooldown > 0) {
            synchronized(cooldownMap) {
                val lastTs = cooldownMap[talker]
                if (isAnimeDrawCooldownActive(lastTs, now, cooldown)) {
                    WeLogger.d(TAG, "cooldown active for $talker, skipped")
                    return
                }
                cooldownMap[talker] = now
                cooldownMap.entries.removeAll { (now - it.value) > 600_000L }
            }
        }

        val normalizedUrl = normalizeAnimeDrawBaseUrl(baseUrl)
        if (normalizedUrl == null) {
            WeLogger.w(TAG, "invalid baseUrl, draw skipped")
            if (decision.isSelfTrigger && toastOnSelfTrigger) {
                showToast("AI 生图助手：服务地址无效，请检查设置")
            }
            return
        }

        val scope = ioScope ?: return
        val (presetW, presetH) = presetDimensions(sizePreset)
        val finalW = cmd.widthOverride ?: presetW
        val finalH = cmd.heightOverride ?: presetH
        val finalSteps = stepsOverride.takeIf { it in 4..20 }
        val finalFormat = if (outputFormat.equals("png", ignoreCase = true)) "png" else "jpg"
        val finalTimeoutS = timeoutSeconds.coerceIn(DRAW_MIN_TIMEOUT_S, DRAW_MAX_TIMEOUT_S)
        val tokenSnapshot = botToken
        val sendStartHint = replyOnStart
        val sendErrorHint = replyOnError
        val sendSelfToast = toastOnSelfTrigger

        if (decision.isSelfTrigger && sendSelfToast) {
            val sizeHint = cmd.shortcutLabel?.let { "[$it] " }.orEmpty()
            showToast("正在绘制 ${sizeHint}${cmd.prompt.take(20)}")
        }

        scope.launch {
            executeDrawAndSend(
                talker = talker,
                isSelfTrigger = decision.isSelfTrigger,
                normalizedUrl = normalizedUrl,
                token = tokenSnapshot,
                prompt = cmd.prompt,
                width = finalW,
                height = finalH,
                steps = finalSteps,
                format = finalFormat,
                timeoutS = finalTimeoutS,
                prefix = prefix,
                sendStatusHints = sendStartHint,
                sendErrorHint = sendErrorHint,
                sendSelfToast = sendSelfToast,
            )
        }
    }

    private fun presetDimensions(preset: String): Pair<Int?, Int?> = when (preset) {
        "portrait" -> 896 to 1152
        "landscape" -> 1152 to 896
        "square" -> 1024 to 1024
        else -> null to null
    }

    private suspend fun executeDrawAndSend(
        talker: String,
        isSelfTrigger: Boolean,
        normalizedUrl: String,
        token: String,
        prompt: String,
        width: Int?,
        height: Int?,
        steps: Int?,
        format: String,
        timeoutS: Int,
        prefix: String,
        sendStatusHints: Boolean,
        sendErrorHint: Boolean,
        sendSelfToast: Boolean,
    ) {
        val port = extractAnimeDrawPort(normalizedUrl)
        val startMs = System.currentTimeMillis()
        val cleanToken = token.trim()
        var statusWatcher: kotlinx.coroutines.Job? = null
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            // Fast pre-flight health check (~12ms on hotspot) for accurate English status updates
            var effectiveW = width
            var effectiveH = height
            var effectiveSteps = steps
            if (sendStatusHints) {
                val health = fetchHealthSnapshot(normalizedUrl, cleanToken)
                if (health != null) {
                    if (effectiveW == null && health.default_width > 0) effectiveW = health.default_width
                    if (effectiveH == null && health.default_height > 0) effectiveH = health.default_height
                    if (effectiveSteps == null && health.default_steps > 0) effectiveSteps = health.default_steps
                    val initialQueue = health.queue_size
                    when {
                        !health.comfy_online -> {
                            sendSafeReply(talker, formatAnimeDrawStatusMessage("starting_comfy"), prefix)
                            statusWatcher = ioScope?.launch {
                                watchForGenerationStart(
                                    normalizedUrl = normalizedUrl,
                                    cleanToken = cleanToken,
                                    initialQueue = initialQueue,
                                    talker = talker,
                                    prefix = prefix,
                                    width = effectiveW,
                                    height = effectiveH,
                                    steps = effectiveSteps,
                                    finished = finished,
                                )
                            }
                        }
                        health.busy || initialQueue > 0 -> {
                            sendSafeReply(
                                talker,
                                formatAnimeDrawStatusMessage("queued", queuePos = initialQueue + 1),
                                prefix,
                            )
                            statusWatcher = ioScope?.launch {
                                watchForGenerationStart(
                                    normalizedUrl = normalizedUrl,
                                    cleanToken = cleanToken,
                                    initialQueue = initialQueue,
                                    talker = talker,
                                    prefix = prefix,
                                    width = effectiveW,
                                    height = effectiveH,
                                    steps = effectiveSteps,
                                    finished = finished,
                                )
                            }
                        }
                        else -> {
                            sendSafeReply(
                                talker,
                                formatAnimeDrawStatusMessage(
                                    "generating",
                                    width = effectiveW,
                                    height = effectiveH,
                                    steps = effectiveSteps,
                                ),
                                prefix,
                            )
                        }
                    }
                } else {
                    sendSafeReply(
                        talker,
                        formatAnimeDrawStatusMessage("generating", width = effectiveW, height = effectiveH, steps = effectiveSteps),
                        prefix,
                    )
                }
            }

            val bodyJson = buildAnimeDrawRequestJson(
                prompt = prompt,
                width = width,
                height = height,
                steps = steps,
                format = format,
                timeoutSeconds = timeoutS,
            )
            val requestBuilder = Request.Builder()
                .url("$normalizedUrl/api/bot/draw")
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            if (cleanToken.isNotEmpty()) {
                requestBuilder.header(HEADER_BOT_TOKEN, cleanToken)
            }

            val client = drawClient((timeoutS + 10).toLong())
            client.newCall(requestBuilder.build()).execute().use { response ->
                finished.set(true)
                statusWatcher?.cancel()
                if (!response.isSuccessful) {
                    val errText = runCatching { response.body.string() }.getOrNull()
                    val reason = classifyAnimeDrawError(response.code, errText, null, port)
                    val reasonEn = classifyAnimeDrawErrorEn(response.code, errText, null, port)
                    WeLogger.w(TAG, "draw http ${response.code} talker=$talker")
                    notifyFailure(talker, isSelfTrigger, reason, reasonEn, prefix, sendErrorHint, sendSelfToast)
                    return
                }

                val ext = resolveAnimeDrawFormat(
                    xFormatHeader = response.header("X-Format"),
                    contentType = response.header("Content-Type"),
                    requestedFormat = format,
                )
                val imgBytes = response.body.bytes()
                if (imgBytes.isEmpty()) {
                    notifyFailure(
                        talker, isSelfTrigger, "服务端返回了空图片数据。", "empty image data from server",
                        prefix, sendErrorHint, sendSelfToast,
                    )
                    return
                }

                val cacheDir = File(HostInfo.application.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
                val fileName = "draw_${System.currentTimeMillis()}_${fileSeq.incrementAndGet()}.$ext"
                val outFile = File(cacheDir, fileName)
                val tmpFile = File(cacheDir, "$fileName.tmp")
                tmpFile.writeBytes(imgBytes)
                if (!tmpFile.renameTo(outFile)) {
                    outFile.writeBytes(imgBytes)
                    runCatching { tmpFile.delete() }
                }

                val elapsedHeader = response.header("X-Elapsed-S")
                val queueHeader = response.header("X-Queue-Wait-S")
                val seedHeader = response.header("X-Seed")
                val sent = WeMessageApi.sendImage(talker, outFile.absolutePath)
                val totalMs = System.currentTimeMillis() - startMs
                WeLogger.i(
                    TAG,
                    "draw sent=$sent talker=$talker bytes=${imgBytes.size} fmt=$ext " +
                        "elapsed=${elapsedHeader ?: "-"}s queue=${queueHeader ?: "-"}s " +
                        "seed=${seedHeader ?: "-"} total=${totalMs}ms"
                )
                if (sent) {
                    if (sendStatusHints) {
                        sendSafeReply(
                            talker,
                            formatAnimeDrawStatusMessage("done", elapsedS = elapsedHeader),
                            prefix,
                        )
                    }
                } else {
                    notifyFailure(
                        talker, isSelfTrigger, "图片已生成，但调用微信发送失败。", "image generated but WeChat sendImage failed",
                        prefix, sendErrorHint, sendSelfToast,
                    )
                }

                // Prune stale/oversized cache files asynchronously (never delay send)
                ioScope?.launch { pruneCacheDir(cacheDir) }
            }
        } catch (t: Throwable) {
            finished.set(true)
            statusWatcher?.cancel()
            val reason = classifyAnimeDrawError(null, null, t, port)
            val reasonEn = classifyAnimeDrawErrorEn(null, null, t, port)
            WeLogger.e(TAG, "draw failed talker=$talker: ${t.javaClass.simpleName}")
            notifyFailure(talker, isSelfTrigger, reason, reasonEn, prefix, sendErrorHint, sendSelfToast)
        } finally {
            finished.set(true)
            statusWatcher?.cancel()
        }
    }

    private fun fetchHealthSnapshot(normalizedUrl: String, cleanToken: String): AnimeDrawHealthResponse? {
        return runCatching {
            val rb = Request.Builder().url("$normalizedUrl/api/bot/health").get()
            if (cleanToken.isNotEmpty()) rb.header(HEADER_BOT_TOKEN, cleanToken)
            healthClient.newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body.string()
                ANIME_DRAW_JSON.decodeFromString(AnimeDrawHealthResponse.serializer(), body)
            }
        }.getOrNull()
    }

    private suspend fun watchForGenerationStart(
        normalizedUrl: String,
        cleanToken: String,
        initialQueue: Int,
        talker: String,
        prefix: String,
        width: Int?,
        height: Int?,
        steps: Int?,
        finished: java.util.concurrent.atomic.AtomicBoolean,
    ) {
        var polls = 0
        while (polls < 60 && !finished.get()) {
            delay(1500L)
            if (finished.get()) return
            polls++
            val snap = fetchHealthSnapshot(normalizedUrl, cleanToken) ?: continue
            if (finished.get()) return
            if (snap.comfy_online && (snap.queue_size == 0 || snap.queue_size < initialQueue)) {
                sendSafeReply(
                    talker,
                    formatAnimeDrawStatusMessage("generating", width = width, height = height, steps = steps),
                    prefix,
                )
                return
            }
        }
    }

    private fun notifyFailure(
        talker: String,
        isSelfTrigger: Boolean,
        reason: String,
        reasonEn: String,
        prefix: String,
        sendErrorHint: Boolean,
        sendSelfToast: Boolean,
    ) {
        if (isSelfTrigger && sendSelfToast) {
            showToast("生图失败：$reason")
        }
        if (sendErrorHint) {
            sendSafeReply(talker, formatAnimeDrawStatusMessage("failed", errorReason = reasonEn), prefix)
        }
    }

    private fun sendSafeReply(talker: String, message: String, prefix: String) {
        val safe = sanitizeAnimeDrawReply(message, prefix)
        runCatching {
            WeMessageApi.sendText(talker, safe)
        }.onFailure {
            WeLogger.e(TAG, "reply send failed", it)
        }
    }

    private fun pruneCacheDir(dir: File) {
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            val now = System.currentTimeMillis()
            val survivors = mutableListOf<File>()
            for (f in files) {
                if (now - f.lastModified() > ANIME_DRAW_CACHE_MAX_AGE_MS || f.name.endsWith(".tmp")) {
                    if (now - f.lastModified() > 60_000L || !f.name.endsWith(".tmp")) {
                        runCatching { f.delete() }
                    } else {
                        survivors += f
                    }
                } else {
                    survivors += f
                }
            }
            var totalBytes = survivors.sumOf { it.length() }
            if (totalBytes > ANIME_DRAW_CACHE_MAX_BYTES) {
                val sorted = survivors.sortedBy { it.lastModified() }
                for (f in sorted) {
                    if (totalBytes <= ANIME_DRAW_CACHE_MAX_BYTES) break
                    val len = f.length()
                    if (runCatching { f.delete() }.getOrDefault(false)) {
                        totalBytes -= len
                    }
                }
            }
        }
    }

    private suspend fun testConnectivity(rawUrl: String, token: String): String = withContext(Dispatchers.IO) {
        val normalized = normalizeAnimeDrawBaseUrl(rawUrl)
            ?: return@withContext "地址格式无效：请填写以 http:// 或 https:// 开头的完整地址（如 $ANIME_DRAW_DEFAULT_BASE_URL）。"
        val port = extractAnimeDrawPort(normalized)
        val startMs = System.currentTimeMillis()
        try {
            val requestBuilder = Request.Builder()
                .url("$normalized/api/bot/health")
                .get()
            val cleanToken = token.trim()
            if (cleanToken.isNotEmpty()) {
                requestBuilder.header(HEADER_BOT_TOKEN, cleanToken)
            }
            healthClient.newCall(requestBuilder.build()).execute().use { response ->
                val latency = System.currentTimeMillis() - startMs
                val bodyStr = runCatching { response.body.string() }.getOrDefault("")
                if (!response.isSuccessful) {
                    return@withContext classifyAnimeDrawError(response.code, bodyStr, null, port)
                }
                return@withContext formatAnimeDrawHealthSummary(bodyStr, latency)
            }
        } catch (t: Throwable) {
            return@withContext classifyAnimeDrawError(null, null, t, port)
        }
    }

    // ==================== 设置界面 ====================

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val uiScope = rememberCoroutineScope()

            var localBaseUrl by remember { mutableStateOf(baseUrl) }
            var localToken by remember { mutableStateOf(botToken) }
            var tokenVisible by remember { mutableStateOf(false) }

            var localFormat by remember { mutableStateOf(outputFormat) }
            var localSizePreset by remember { mutableStateOf(sizePreset) }
            var localSteps by remember { mutableStateOf(if (stepsOverride in 4..20) stepsOverride.toString() else "") }
            var localPrefix by remember { mutableStateOf(commandPrefix) }
            var localGroupCooldown by remember { mutableStateOf(groupCooldownSeconds.toString()) }
            var localSelfCooldown by remember { mutableStateOf(selfCooldownSeconds.toString()) }
            var localTimeout by remember { mutableStateOf(timeoutSeconds.toString()) }

            var localSelfEnabled by remember { mutableStateOf(selfEnabled) }
            var localSelfTalkers by remember { mutableStateOf(selfTalkers) }
            var localGroupEnabled by remember { mutableStateOf(groupEnabled) }
            var localGroupTalkers by remember { mutableStateOf(groupTalkers) }

            var localToastSelf by remember { mutableStateOf(toastOnSelfTrigger) }
            var localReplyError by remember { mutableStateOf(replyOnError) }
            var localReplyStart by remember { mutableStateOf(replyOnStart) }

            var isTesting by remember { mutableStateOf(false) }
            var testResult by remember { mutableStateOf<String?>(null) }

            var allContacts by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var groupContacts by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                val (friends, groups) = withContext(Dispatchers.IO) {
                    val f: List<IWeContact> = runCatching<List<IWeContact>> { WeDatabaseApi.getContacts() }.getOrDefault(emptyList())
                    val g: List<IWeContact> = runCatching<List<IWeContact>> { WeDatabaseApi.getGroups() }.getOrDefault(emptyList())
                    f to g
                }
                val fileHelperContact: IWeContact = WeContact(
                    wxId = ANIME_DRAW_FILEHELPER_WXID,
                    nickname = "文件传输助手",
                    customWxId = ANIME_DRAW_FILEHELPER_WXID,
                    remarkName = "",
                    initialNickname = "W",
                    nicknamePinyin = "wenjianchuanshuzhushou",
                    avatarUrl = "",
                    encryptedUsername = "",
                    type = 0,
                )
                val withFileHelper: List<IWeContact> = if (friends.any { it.wxId == ANIME_DRAW_FILEHELPER_WXID }) {
                    friends
                } else {
                    listOf(fileHelperContact) + friends
                }
                allContacts = withFileHelper + groups
                groupContacts = groups
            }

            AlertDialogContent(
                title = { Text("AI 生图助手设置") },
                text = {
                    DefaultColumn(scrollable = true) {
                        Text(
                            "电脑端连接（AnimeStudio / Krea-2）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        OutlinedTextField(
                            value = localBaseUrl,
                            onValueChange = { localBaseUrl = it },
                            label = { Text("服务地址") },
                            placeholder = { Text(ANIME_DRAW_DEFAULT_BASE_URL) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localToken,
                            onValueChange = { localToken = it },
                            label = { Text("访问 Token（X-Bot-Token）") },
                            singleLine = true,
                            visualTransformation = if (tokenVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { tokenVisible = !tokenVisible }) {
                                    Icon(
                                        imageVector = if (tokenVisible) {
                                            MaterialSymbols.Outlined.Visibility_off
                                        } else {
                                            MaterialSymbols.Outlined.Visibility
                                        },
                                        contentDescription = if (tokenVisible) "隐藏 Token" else "显示 Token"
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                if (isTesting) return@Button
                                isTesting = true
                                testResult = "正在测试连通性…"
                                val urlSnap = localBaseUrl
                                val tokenSnap = localToken
                                uiScope.launch {
                                    val res = testConnectivity(urlSnap, tokenSnap)
                                    testResult = res
                                    isTesting = false
                                }
                            },
                            enabled = !isTesting,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isTesting) "测试中…" else "测试连通性")
                        }

                        testResult?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            "生成参数",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        Text("输出格式", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = localFormat != "png",
                                onClick = { localFormat = "jpg" },
                                label = { Text("JPG 快速") }
                            )
                            FilterChip(
                                selected = localFormat == "png",
                                onClick = { localFormat = "png" },
                                label = { Text("PNG 原图") }
                            )
                        }

                        Text("默认尺寸（指令后加 横/竖/方 可临时覆盖）", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "default" to "默认",
                                "portrait" to "竖图 896×1152",
                                "landscape" to "横图 1152×896",
                                "square" to "方图 1024×1024",
                            ).forEach { (key, label) ->
                                FilterChip(
                                    selected = localSizePreset == key,
                                    onClick = { localSizePreset = key },
                                    label = { Text(label) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = localSteps,
                            onValueChange = { v -> localSteps = v.filter { it.isDigit() }.take(2) },
                            label = { Text("步数覆盖（留空用服务端默认，范围 4–20）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localPrefix,
                            onValueChange = { localPrefix = it.take(12) },
                            label = { Text("命令前缀（默认 /画）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localGroupCooldown,
                            onValueChange = { v -> localGroupCooldown = v.filter { it.isDigit() }.take(3) },
                            label = { Text("群聊冷却（秒，0–300）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localSelfCooldown,
                            onValueChange = { v -> localSelfCooldown = v.filter { it.isDigit() }.take(3) },
                            label = { Text("自己会话冷却（秒，0–300）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localTimeout,
                            onValueChange = { v -> localTimeout = v.filter { it.isDigit() }.take(3) },
                            label = { Text("生图超时（秒，30–240）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            "自己的会话",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        ListItem(
                            modifier = Modifier.clickable { localSelfEnabled = !localSelfEnabled },
                            headlineContent = { Text("启用自己的会话 ${localPrefix.ifBlank { ANIME_DRAW_DEFAULT_PREFIX }} 生图") },
                            supportingContent = { Text("在指定会话发送指令后，图片直接发到该会话") },
                            trailingContent = { Switch(checked = localSelfEnabled, onCheckedChange = null) }
                        )

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val hasFileHelper = ANIME_DRAW_FILEHELPER_WXID in localSelfTalkers
                            FilterChip(
                                selected = hasFileHelper,
                                onClick = {
                                    localSelfTalkers = if (hasFileHelper) {
                                        localSelfTalkers - ANIME_DRAW_FILEHELPER_WXID
                                    } else {
                                        localSelfTalkers + ANIME_DRAW_FILEHELPER_WXID
                                    }
                                },
                                label = { Text(if (hasFileHelper) "✓ 文件传输助手" else "+ 文件传输助手") }
                            )
                        }

                        ListItem(
                            modifier = Modifier.clickable {
                                runCatching {
                                    showComposeDialog(context) {
                                        ContactsSelector(
                                            title = "选择自己的生图会话",
                                            contacts = allContacts,
                                            initialSelectedWxIds = localSelfTalkers,
                                            onDismiss = onDismiss,
                                            onConfirm = { selected ->
                                                localSelfTalkers = selected
                                                onDismiss()
                                            }
                                        )
                                    }
                                }.onFailure {
                                    WeLogger.e(TAG, "打开自己会话选择器失败", it)
                                    showToast("打开会话选择器失败：" + it.message)
                                }
                            },
                            headlineContent = { Text("指定允许的会话") },
                            supportingContent = {
                                val summary = when {
                                    localSelfTalkers.isEmpty() -> "未选择"
                                    ANIME_DRAW_FILEHELPER_WXID in localSelfTalkers ->
                                        "已选 ${localSelfTalkers.size} 个（含文件传输助手）"
                                    else -> "已选 ${localSelfTalkers.size} 个"
                                }
                                Text(summary)
                            }
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            "群聊触发",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        ListItem(
                            modifier = Modifier.clickable { localGroupEnabled = !localGroupEnabled },
                            headlineContent = { Text("启用指定群 @我 ${localPrefix.ifBlank { ANIME_DRAW_DEFAULT_PREFIX }} 生图") },
                            supportingContent = { Text("仅响应真实 @我 的群消息（基于 msgsource.atuserlist）") },
                            trailingContent = { Switch(checked = localGroupEnabled, onCheckedChange = null) }
                        )

                        ListItem(
                            modifier = Modifier.clickable {
                                runCatching {
                                    showComposeDialog(context) {
                                        ContactsSelector(
                                            title = "选择允许触发生图的群聊",
                                            contacts = groupContacts,
                                            initialSelectedWxIds = localGroupTalkers,
                                            onDismiss = onDismiss,
                                            onConfirm = { selected ->
                                                localGroupTalkers = selected
                                                onDismiss()
                                            }
                                        )
                                    }
                                }.onFailure {
                                    WeLogger.e(TAG, "打开群聊选择器失败", it)
                                    showToast("打开群聊选择器失败：" + it.message)
                                }
                            },
                            headlineContent = { Text("指定允许的群聊") },
                            supportingContent = {
                                Text(if (localGroupTalkers.isEmpty()) "未选择" else "已选 ${localGroupTalkers.size} 个群")
                            }
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            "反馈选项",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        ListItem(
                            modifier = Modifier.clickable { localToastSelf = !localToastSelf },
                            headlineContent = { Text("自己触发时显示 Toast 提示") },
                            trailingContent = { Switch(checked = localToastSelf, onCheckedChange = null) }
                        )

                        ListItem(
                            modifier = Modifier.clickable { localReplyError = !localReplyError },
                            headlineContent = { Text("异常或队列满时回复文字提示") },
                            supportingContent = { Text("回复自动过滤命令前缀，防止死循环") },
                            trailingContent = { Switch(checked = localReplyError, onCheckedChange = null) }
                        )

                        ListItem(
                            modifier = Modifier.clickable { localReplyStart = !localReplyStart },
                            headlineContent = { Text("实时发送英文状态（Queued / Generating / Done!）") },
                            supportingContent = { Text("收到即提示队列/启动状态，开始生成发送 Generating，完成后发送 Done!") },
                            trailingContent = { Switch(checked = localReplyStart, onCheckedChange = null) }
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("取消") }
                },
                confirmButton = {
                    Button(onClick = {
                        val normalized = normalizeAnimeDrawBaseUrl(localBaseUrl)
                        if (normalized == null) {
                            showToast(context, "服务地址无效，请使用 http:// 或 https:// 开头")
                            return@Button
                        }
                        val cleanPrefix = localPrefix.trim()
                        if (cleanPrefix.isEmpty()) {
                            showToast(context, "命令前缀不能为空")
                            return@Button
                        }
                        val parsedSteps = localSteps.toIntOrNull()
                        if (localSteps.isNotBlank() && (parsedSteps == null || parsedSteps !in 4..20)) {
                            showToast(context, "步数覆盖请留空或填写 4–20")
                            return@Button
                        }

                        baseUrl = normalized
                        botToken = localToken.trim()
                        outputFormat = if (localFormat == "png") "png" else "jpg"
                        sizePreset = localSizePreset
                        stepsOverride = parsedSteps ?: 0
                        commandPrefix = cleanPrefix
                        groupCooldownSeconds = (localGroupCooldown.toIntOrNull() ?: 5).coerceIn(0, GROUP_COOLDOWN_MAX_S)
                        selfCooldownSeconds = (localSelfCooldown.toIntOrNull() ?: 0).coerceIn(0, GROUP_COOLDOWN_MAX_S)
                        timeoutSeconds = (localTimeout.toIntOrNull() ?: 120).coerceIn(DRAW_MIN_TIMEOUT_S, DRAW_MAX_TIMEOUT_S)
                        selfEnabled = localSelfEnabled
                        selfTalkers = localSelfTalkers
                        groupEnabled = localGroupEnabled
                        groupTalkers = localGroupTalkers
                        toastOnSelfTrigger = localToastSelf
                        replyOnError = localReplyError
                        replyOnStart = localReplyStart
                        showToast(context, "设置已保存")
                        onDismiss()
                    }) { Text("保存") }
                }
            )
        }
    }
}
