package com.Johnny.wcx

import com.Johnny.wcx.features.items.chat.ANIME_DRAW_DEDUP_MAX_SIZE
import com.Johnny.wcx.features.items.chat.AnimeDrawDedupCache
import com.Johnny.wcx.features.items.chat.buildAnimeDrawRequestJson
import com.Johnny.wcx.features.items.chat.classifyAnimeDrawError
import com.Johnny.wcx.features.items.chat.classifyAnimeDrawErrorEn
import com.Johnny.wcx.features.items.chat.evaluateAnimeDrawTrigger
import com.Johnny.wcx.features.items.chat.extractAnimeDrawPort
import com.Johnny.wcx.features.items.chat.formatAnimeDrawHealthSummary
import com.Johnny.wcx.features.items.chat.formatAnimeDrawStatusMessage
import com.Johnny.wcx.features.items.chat.isAnimeDrawCooldownActive
import com.Johnny.wcx.features.items.chat.normalizeAnimeDrawBaseUrl
import com.Johnny.wcx.features.items.chat.parseAnimeDrawCommand
import com.Johnny.wcx.features.items.chat.resolveAnimeDrawFormat
import com.Johnny.wcx.features.items.chat.sanitizeAnimeDrawReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

/**
 * Pure JVM unit tests for AnimeDrawBot top-level helpers.
 * Never loads BaseFeature / Xposed / Android <clinit>.
 */
class AnimeDrawBotTests {

    // -------------------------------------------------------------------------
    // Prefix parsing, WeChat mention stripping & aspect shortcuts
    // -------------------------------------------------------------------------

    @Test
    fun parseCommand_mentionStrippingAndWhitespaceVariants() {
        val c1 = parseAnimeDrawCommand("@小明\u2005/画 一只猫", stripMentions = true)
        assertNotNull(c1)
        assertEquals("一只猫", c1!!.prompt)
        assertNull(c1.widthOverride)
        assertNull(c1.heightOverride)

        val c2 = parseAnimeDrawCommand("@小明 /画  girl", stripMentions = true)
        assertNotNull(c2)
        assertEquals("girl", c2!!.prompt)

        val c3 = parseAnimeDrawCommand("/画 一只猫 @小明\u2005", stripMentions = true)
        assertNotNull(c3)
        assertEquals("一只猫", c3!!.prompt)

        val c4 = parseAnimeDrawCommand("@Xiao Ming\u2005/画\u3000anime girl", stripMentions = true)
        assertNotNull(c4)
        assertEquals("anime girl", c4!!.prompt)

        val c5 = parseAnimeDrawCommand("@小明\u2005/画 @小红\u2005 星空", stripMentions = true)
        assertNotNull(c5)
        assertEquals("星空", c5!!.prompt)

        // Email address inside prompt must be preserved
        val c6 = parseAnimeDrawCommand("/画 poster for artist@example.com", stripMentions = true)
        assertNotNull(c6)
        assertEquals("poster for artist@example.com", c6!!.prompt)

        // Multi-line / tab whitespace after prefix
        val c7 = parseAnimeDrawCommand("/画\tcyberpunk\ncity", stripMentions = false)
        assertNotNull(c7)
        assertEquals("cyberpunk\ncity", c7!!.prompt)
    }

    @Test
    fun parseCommand_rejectsNonWhitespaceSuffixAndEmpty() {
        assertNull(parseAnimeDrawCommand("/画质更好", stripMentions = false))
        assertNull(parseAnimeDrawCommand("/画面太暗", stripMentions = false))
        assertNull(parseAnimeDrawCommand("/画", stripMentions = false))
        assertNull(parseAnimeDrawCommand("/画   \u3000\u2005\t", stripMentions = false))
        assertNull(parseAnimeDrawCommand("@小明\u2005/画   ", stripMentions = true))
        assertNull(parseAnimeDrawCommand("@小明\u2005/画质很好", stripMentions = true))
        assertNull(parseAnimeDrawCommand("普通聊天 /画 一只猫", stripMentions = false))
        assertNull(parseAnimeDrawCommand("/画", prefix = "  ", stripMentions = false))
    }

    @Test
    fun parseCommand_aspectShortcuts() {
        val land = parseAnimeDrawCommand("@小明\u2005/画 横 海边日落", stripMentions = true)
        assertNotNull(land)
        assertEquals("海边日落", land!!.prompt)
        assertEquals(1152, land.widthOverride)
        assertEquals(896, land.heightOverride)
        assertEquals("横图", land.shortcutLabel)

        val port = parseAnimeDrawCommand("/画 竖 赛博少女", stripMentions = false)
        assertNotNull(port)
        assertEquals("赛博少女", port!!.prompt)
        assertEquals(896, port.widthOverride)
        assertEquals(1152, port.heightOverride)

        val sq = parseAnimeDrawCommand("/画 方\u3000q版猫咪", stripMentions = false)
        assertNotNull(sq)
        assertEquals("q版猫咪", sq!!.prompt)
        assertEquals(1024, sq.widthOverride)
        assertEquals(1024, sq.heightOverride)

        // Word starting with shortcut char but NOT followed by whitespace must NOT be stripped
        val keepWord = parseAnimeDrawCommand("/画 横着跑的猫", stripMentions = false)
        assertNotNull(keepWord)
        assertEquals("横着跑的猫", keepWord!!.prompt)
        assertNull(keepWord.widthOverride)

        // Shortcut with empty remaining prompt is rejected
        assertNull(parseAnimeDrawCommand("/画 横", stripMentions = false))
        assertNull(parseAnimeDrawCommand("/画 竖   ", stripMentions = false))
    }

    // -------------------------------------------------------------------------
    // Trigger matrix: self / group / whitelist / isAtMe / anti-loop
    // -------------------------------------------------------------------------

    @Test
    fun triggerMatrix_selfAndGroupWhitelistAndAtMe() {
        val selfSet = setOf("filehelper", "wxid_self_note")
        val groupSet = setOf("12345@chatroom")

        // Self in whitelisted filehelper -> MATCH
        val selfOk = evaluateAnimeDrawTrigger(
            rawContent = "/画 一只橘猫",
            talker = "filehelper",
            isTextMessage = true,
            isSelfSender = true,
            isAtMe = false,
            selfEnabled = true,
            selfTalkers = selfSet,
            groupEnabled = false,
            groupTalkers = groupSet,
        )
        assertTrue(selfOk.matched)
        assertTrue(selfOk.isSelfTrigger)
        assertEquals("一只橘猫", selfOk.command?.prompt)

        // Self disabled -> REJECT
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "/画 一只橘猫",
                talker = "filehelper",
                isTextMessage = true,
                isSelfSender = true,
                isAtMe = false,
                selfEnabled = false,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )

        // Self in non-whitelisted talker -> REJECT
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "/画 一只橘猫",
                talker = "wxid_friend",
                isTextMessage = true,
                isSelfSender = true,
                isAtMe = false,
                selfEnabled = true,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )

        // Group @me with sender prefix (including non-wxid custom sender) -> MATCH
        val groupOk = evaluateAnimeDrawTrigger(
            rawContent = "zhangsan:\n@小明\u2005/画 竖 星夜少女",
            talker = "12345@chatroom",
            isTextMessage = true,
            isSelfSender = false,
            isAtMe = true,
            selfEnabled = false,
            selfTalkers = selfSet,
            groupEnabled = true,
            groupTalkers = groupSet,
        )
        assertTrue(groupOk.matched)
        assertFalse(groupOk.isSelfTrigger)
        assertEquals("星夜少女", groupOk.command?.prompt)
        assertEquals(896, groupOk.command?.widthOverride)
        assertEquals(1152, groupOk.command?.heightOverride)

        // Group without native isAtMe -> REJECT even if text looks like "@小明"
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "wxid_abc:\n@小明\u2005/画 一只猫",
                talker = "12345@chatroom",
                isTextMessage = true,
                isSelfSender = false,
                isAtMe = false,
                selfEnabled = true,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )

        // Group not in whitelist -> REJECT
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "wxid_abc:\n@小明\u2005/画 一只猫",
                talker = "99999@chatroom",
                isTextMessage = true,
                isSelfSender = false,
                isAtMe = true,
                selfEnabled = true,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )

        // Non-group private incoming msg even if isAtMe=true -> REJECT
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "@小明\u2005/画 一只猫",
                talker = "wxid_stranger",
                isTextMessage = true,
                isSelfSender = false,
                isAtMe = true,
                selfEnabled = true,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )

        // Non-text message -> REJECT
        assertFalse(
            evaluateAnimeDrawTrigger(
                rawContent = "/画 一只猫",
                talker = "filehelper",
                isTextMessage = false,
                isSelfSender = true,
                isAtMe = false,
                selfEnabled = true,
                selfTalkers = selfSet,
                groupEnabled = true,
                groupTalkers = groupSet,
            ).matched
        )
    }

    @Test
    fun antiLoop_sanitizeReplyRemovesPrefix() {
        val raw = "生图失败：请使用 /画 一只猫 重新尝试，不要输入 /画 空内容"
        val sanitized = sanitizeAnimeDrawReply(raw, "/画")
        assertFalse("Sanitized reply must never contain command prefix: $sanitized", sanitized.contains("/画"))

        // Custom prefix
        val customSanitized = sanitizeAnimeDrawReply("请用 !draw cat", "!draw")
        assertFalse(customSanitized.contains("!draw"))

        // Clean message untouched
        val clean = "生图失败：队列已满（429），请稍后再试。"
        assertEquals(clean, sanitizeAnimeDrawReply(clean, "/画"))
    }

    // -------------------------------------------------------------------------
    // Bounded dedup cache (max 128) & cooldown
    // -------------------------------------------------------------------------

    @Test
    fun dedupCache_boundedAt128AndPrefersServerId() {
        val cache = AnimeDrawDedupCache(ANIME_DRAW_DEDUP_MAX_SIZE)
        assertEquals(128, ANIME_DRAW_DEDUP_MAX_SIZE)

        assertTrue(cache.markIfNew("filehelper", serverId = 1001L, msgId = 1L))
        assertFalse("Duplicate serverId must be rejected", cache.markIfNew("filehelper", serverId = 1001L, msgId = 2L))

        // Falls back to msgId when serverId <= 0
        assertTrue(cache.markIfNew("filehelper", serverId = 0L, msgId = 55L))
        assertFalse(cache.markIfNew("filehelper", serverId = 0L, msgId = 55L))

        // Fill well past capacity -> size never exceeds 128 and oldest is evicted
        cache.clear()
        for (i in 1L..200L) {
            assertTrue(cache.markIfNew("g@chatroom", serverId = i, msgId = i))
            assertTrue("Cache size exceeded 128: ${cache.size()}", cache.size() <= 128)
        }
        assertEquals(128, cache.size())
        // Newest entry (200) must still be present (deduped)
        assertFalse(cache.markIfNew("g@chatroom", serverId = 200L, msgId = 200L))
        // Oldest entry (1) must have been evicted
        assertTrue(cache.markIfNew("g@chatroom", serverId = 1L, msgId = 1L))
    }

    @Test
    fun cooldown_respectsZeroAndWindowAndClockSkew() {
        assertFalse(isAnimeDrawCooldownActive(1000L, 1001L, cooldownSeconds = 0))
        assertFalse(isAnimeDrawCooldownActive(null, 5000L, cooldownSeconds = 5))
        assertTrue(isAnimeDrawCooldownActive(1000L, 5999L, cooldownSeconds = 5))
        assertFalse(isAnimeDrawCooldownActive(1000L, 6000L, cooldownSeconds = 5))
        assertFalse("Clock rollback must not lock out user", isAnimeDrawCooldownActive(10000L, 5000L, cooldownSeconds = 5))
    }

    // -------------------------------------------------------------------------
    // URL normalization, contract JSON, format fallback & error classification
    // -------------------------------------------------------------------------

    @Test
    fun normalizeBaseUrl_httpAndHttpsOnlyAndStripsTrailingSlash() {
        assertEquals("http://192.168.137.1:8200", normalizeAnimeDrawBaseUrl("http://192.168.137.1:8200"))
        assertEquals("http://192.168.137.1:8200", normalizeAnimeDrawBaseUrl("  http://192.168.137.1:8200///  "))
        assertEquals("https://draw.example.com:8443", normalizeAnimeDrawBaseUrl("HTTPS://draw.example.com:8443/"))
        assertEquals("http://10.0.0.2:8200/prefix", normalizeAnimeDrawBaseUrl("http://10.0.0.2:8200/prefix/"))

        assertEquals(8200, extractAnimeDrawPort("http://192.168.137.1:8200"))
        assertEquals(443, extractAnimeDrawPort("https://draw.example.com"))
        assertEquals(80, extractAnimeDrawPort("http://draw.example.com"))

        assertNull(normalizeAnimeDrawBaseUrl(""))
        assertNull(normalizeAnimeDrawBaseUrl("192.168.137.1:8200"))
        assertNull(normalizeAnimeDrawBaseUrl("ftp://192.168.137.1:8200"))
        assertNull(normalizeAnimeDrawBaseUrl("file:///etc/passwd"))
        assertNull(normalizeAnimeDrawBaseUrl("javascript:alert(1)"))
        assertNull(normalizeAnimeDrawBaseUrl("http://user:pass@192.168.137.1:8200"))
        assertNull(normalizeAnimeDrawBaseUrl("http://192.168.137.1:8200?foo=bar"))
        assertNull(normalizeAnimeDrawBaseUrl("http://192.168.137.1:99999"))
    }

    @Test
    fun contractHelpers_jsonFormatHealthAndErrorHints() {
        val json = buildAnimeDrawRequestJson(
            prompt = "anime cat",
            width = 896,
            height = 1152,
            steps = 8,
            format = "jpg",
            timeoutSeconds = 120,
        )
        assertTrue(json.contains("\"prompt\":\"anime cat\""))
        assertTrue(json.contains("\"width\":896"))
        assertTrue(json.contains("\"height\":1152"))
        assertTrue(json.contains("\"steps\":8"))
        assertTrue(json.contains("\"format\":\"jpg\""))
        assertTrue(json.contains("\"auto_start_comfy\":true"))
        assertTrue(json.contains("\"timeout_s\":120"))

        val defaultJson = buildAnimeDrawRequestJson("cat", null, null, null, "png", 90)
        assertFalse(defaultJson.contains("\"width\""))
        assertFalse(defaultJson.contains("\"steps\""))
        assertTrue(defaultJson.contains("\"format\":\"png\""))

        // Server contract timeout_s bounds: [15, 240]
        assertTrue(buildAnimeDrawRequestJson("cat", null, null, null, "jpg", 999).contains("\"timeout_s\":240"))
        assertTrue(buildAnimeDrawRequestJson("cat", null, null, null, "jpg", 1).contains("\"timeout_s\":15"))

        // Server response header wins over requested format (JPEG fallback to PNG)
        assertEquals("png", resolveAnimeDrawFormat("png", "image/png", "jpg"))
        assertEquals("jpg", resolveAnimeDrawFormat("jpeg", "image/jpeg", "png"))
        assertEquals("png", resolveAnimeDrawFormat(null, "image/png", "jpg"))

        val health = formatAnimeDrawHealthSummary(
            """{"ok":true,"comfy_online":true,"queue_size":1,"busy":false,"mode":"krea2","default_width":1024,"default_height":1024,"default_steps":8,"encoder":"jpeg"}""",
            latencyMs = 42L,
        )
        assertTrue(health.contains("42ms"))
        assertTrue(health.contains("在线"))
        assertTrue(health.contains("jpeg"))

        // Error hints cover CLEARTEXT, 401, timeout, firewall
        assertTrue(
            classifyAnimeDrawError(null, null, IOException("CLEARTEXT communication to 192.168.137.1 not permitted"))
                .contains("CLEARTEXT")
        )
        assertTrue(classifyAnimeDrawError(401, """{"ok":false,"error":"unauthorized"}""", null).contains("Token"))
        assertTrue(classifyAnimeDrawError(null, null, SocketTimeoutException("timeout"), 8200).contains("8200"))
        assertTrue(classifyAnimeDrawError(null, null, ConnectException("refused"), 8200).contains("8200"))
        assertTrue(classifyAnimeDrawError(429, """{"ok":false,"error":"queue_full"}""", null).contains("429"))
    }

    @Test
    fun statusMessages_englishFormattingAndErrors() {
        assertEquals(
            "Queued (#2). Waiting for current job...",
            formatAnimeDrawStatusMessage("queued", queuePos = 2),
        )
        assertEquals("Starting ComfyUI...", formatAnimeDrawStatusMessage("starting_comfy"))
        assertEquals(
            "Generating (896x1152, 8 steps)...",
            formatAnimeDrawStatusMessage("generating", width = 896, height = 1152, steps = 8),
        )
        assertEquals("Generating...", formatAnimeDrawStatusMessage("generating"))
        assertEquals("Done! (12.4s)", formatAnimeDrawStatusMessage("done", elapsedS = "12.4"))
        assertEquals("Done!", formatAnimeDrawStatusMessage("done"))
        assertEquals(
            "Failed: queue full (429)",
            formatAnimeDrawStatusMessage("failed", errorReason = "queue full (429)"),
        )
        assertTrue(classifyAnimeDrawErrorEn(401, null, null).contains("401"))
        assertTrue(classifyAnimeDrawErrorEn(429, null, null).contains("queue full"))
        assertTrue(classifyAnimeDrawErrorEn(null, null, SocketTimeoutException("timeout"), 8200).contains("8200"))
        assertTrue(
            classifyAnimeDrawErrorEn(null, null, IOException("CLEARTEXT not permitted")).contains("CLEARTEXT")
        )
    }
}
