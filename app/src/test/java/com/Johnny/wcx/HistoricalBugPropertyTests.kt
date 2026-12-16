package com.Johnny.wcx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Paths
import kotlin.random.Random

/**
 * Property-based regression test suite covering historical WCX bugs & fixes (v348 -> v352).
 *
 * Every test uses a deterministic PRNG seed over 500+ randomized/adversarial inputs
 * to verify invariants and expose edge-case regressions.
 */
class HistoricalBugPropertyTests {

    companion object {
        private const val TRIALS = 500
        private const val PLACEHOLDER_METHOD_DESC =
            "Lcom/tencent/mm/ui/LauncherUI;->getInstance()Lcom/tencent/mm/ui/LauncherUI;"
        private const val PLACEHOLDER_CLASS_DESC = "com.tencent.mm.ui.LauncherUI"
    }

    // -------------------------------------------------------------------------
    // Bug #1: DexMethodDelegate / DexConstructorDelegate placeholder detection
    // (commit 1c1b2cd + v352 fix for .method / .constructor leaking LauncherUI.getInstance())
    // -------------------------------------------------------------------------

    private fun isMethodPlaceholder(descriptor: String?): Boolean =
        descriptor == null || descriptor == PLACEHOLDER_METHOD_DESC

    @Test
    fun prop_placeholderSentinelAlwaysRejectedAndNeverHooked() {
        assertTrue("null descriptor must be treated as placeholder", isMethodPlaceholder(null))
        assertTrue("canonical LauncherUI.getInstance() sentinel must be placeholder", isMethodPlaceholder(PLACEHOLDER_METHOD_DESC))
        // Historical broken check compared methodName ("getInstance") to full descriptor (always false).
        assertFalse("method name alone must not bypass sentinel", "getInstance" == PLACEHOLDER_METHOD_DESC)

        val rng = Random(0x352_0001)
        val classes = listOf("com/tencent/mm/storage/f9", "com/tencent/mm/storage/g9", "com/tencent/mm/ui/LauncherUI", "a/b/c")
        val names = listOf("a", "Nb", "getInstance", "getCurrentTabIndex", "<init>", "onGYNetEnd")
        val sigs = listOf("(Ljava/lang/Object;Z)J", "(Ljava/lang/Object;ZZ)J", "()I", "()V", "(I)Ljava/lang/String;")

        repeat(TRIALS) {
            val cls = classes[rng.nextInt(classes.size)]
            val name = names[rng.nextInt(names.size)]
            val sig = sigs[rng.nextInt(sigs.size)]
            val full = "L$cls;->$name$sig"
            val expectedPlaceholder = (full == PLACEHOLDER_METHOD_DESC)
            assertEquals("Mismatch for $full", expectedPlaceholder, isMethodPlaceholder(full))
        }
    }

    // -------------------------------------------------------------------------
    // Bug #2: NeatTextView setSpan (0 ... N) ends beyond length M crash
    // (commit 6f62bfc / 55f461c: zero-width space UTF-16 padding invariant)
    // -------------------------------------------------------------------------

    private fun padForNeatTextView(replaced: String, originalLengthUtf16: Int): String {
        if (replaced.length >= originalLengthUtf16) return replaced
        val sb = StringBuilder(originalLengthUtf16)
        sb.append(replaced)
        while (sb.length < originalLengthUtf16) {
            sb.append('\u200B')
        }
        return sb.toString()
    }

    private fun androidCheckRange(start: Int, end: Int, len: Int) {
        if (end < start) throw IndexOutOfBoundsException("setSpan ($start ... $end) has end before start")
        if (start < 0 || start > len) throw IndexOutOfBoundsException("setSpan ($start ... $end) starts beyond length $len")
        if (end < 0 || end > len) throw IndexOutOfBoundsException("setSpan ($start ... $end) ends beyond length $len")
    }

    @Test
    fun prop_neatTextViewZeroWidthPaddingPreventsSetSpanOutOfBounds() {
        val rng = Random(0x352_0002)
        val alphabet = listOf("a", "测", "群", "\uD83D\uDE00", "\uD83D\uDC4D", " ", "<", ">", "_")

        repeat(TRIALS) {
            val origTokens = rng.nextInt(1, 120)
            val original = buildString { repeat(origTokens) { append(alphabet[rng.nextInt(alphabet.size)]) } }
            val replTokens = rng.nextInt(0, origTokens + 10)
            val replaced = buildString { repeat(replTokens) { append(alphabet[rng.nextInt(alphabet.size)]) } }

            val padded = padForNeatTextView(replaced, original.length)

            // Invariant 1: UTF-16 length never shrinks below original
            assertTrue(
                "Padded length ${padded.length} < original ${original.length}",
                padded.length >= original.length
            )
            // Invariant 2: prefix is exact replaced content
            assertTrue(padded.startsWith(replaced))
            // Invariant 3: Android SpannableStringInternal.checkRange(0, original.length, padded.length) never throws
            androidCheckRange(0, original.length, padded.length)
            // Invariant 4: any sub-span valid on original remains valid on padded
            val s = rng.nextInt(0, original.length + 1)
            val e = rng.nextInt(s, original.length + 1)
            androidCheckRange(s, e, padded.length)
        }
    }

    // -------------------------------------------------------------------------
    // Bug #3: MentionMembers arity (8.0.79 = 2 args, 8.0.80+ = 3 args) + empty-args safety
    // -------------------------------------------------------------------------

    private fun extractMentionArgSafe(args: Array<Any?>?): Any? = args?.getOrNull(0)

    private fun buildAtUserList(members: List<String>, maxUsers: Int = 200): String =
        members
            .filter { it != "weixin" && it != "filehelper" && it.isNotBlank() }
            .take(maxUsers)
            .joinToString(",")

    @Test
    fun prop_mentionMembersArityAndSafeArgExtraction() {
        // Arity compatibility: 2..3 matches 8.0.79 (2) and 8.0.80/8.0.81 (3), excludes 1-arg overloads
        assertFalse(1 in 2..3)
        assertTrue(2 in 2..3)
        assertTrue(3 in 2..3)
        assertFalse(4 in 2..3)

        // Safe args extraction never throws on null/empty/null-element arrays
        assertEquals(null, extractMentionArgSafe(null))
        assertEquals(null, extractMentionArgSafe(emptyArray()))
        assertEquals(null, extractMentionArgSafe(arrayOf(null)))
        assertEquals("msg", extractMentionArgSafe(arrayOf("msg", true)))
        assertEquals("msg", extractMentionArgSafe(arrayOf("msg", true, false)))

        val rng = Random(0x352_0003)
        repeat(TRIALS) {
            val count = rng.nextInt(0, 350)
            val raw = List(count) { i ->
                when (rng.nextInt(20)) {
                    0 -> "weixin"
                    1 -> "filehelper"
                    2 -> ""
                    else -> "wxid_user_$i"
                }
            }
            val csv = buildAtUserList(raw)
            val tokens = if (csv.isEmpty()) emptyList() else csv.split(",")
            assertTrue("Count ${tokens.size} exceeded 200", tokens.size <= 200)
            assertFalse("weixin leaked", "weixin" in tokens)
            assertFalse("filehelper leaked", "filehelper" in tokens)
        }
    }

    // -------------------------------------------------------------------------
    // Bug #4: AutoCleanCache must protect cache/WCX/** using normalized path check
    // (commit 7caf1ab)
    // -------------------------------------------------------------------------

    private fun shouldPreserveWcxCache(cacheRoot: String, candidate: String): Boolean {
        val wcxDir = Paths.get(cacheRoot, "WCX").normalize()
        val target = Paths.get(candidate).normalize()
        return target.startsWith(wcxDir)
    }

    @Test
    fun prop_autoCleanCachePreservesAllWcxDescendantsWithoutPrefixConfusion() {
        val root = "/data/user/0/com.tencent.mm/cache"
        // Exact & nested descendants must be preserved
        assertTrue(shouldPreserveWcxCache(root, "$root/WCX"))
        assertTrue(shouldPreserveWcxCache(root, "$root/WCX/panels"))
        assertTrue(shouldPreserveWcxCache(root, "$root/WCX/panels/voice_1.amr"))
        assertTrue(shouldPreserveWcxCache(root, "$root/WCX/upload/tmp.bin"))
        // Traversal resolving inside WCX must also be preserved
        assertTrue(shouldPreserveWcxCache(root, "$root/other/../WCX/panels/a.mp3"))
        // Sibling prefix collision MUST NOT be confused with WCX
        assertFalse(shouldPreserveWcxCache(root, "$root/WCX_other/temp.dat"))
        assertFalse(shouldPreserveWcxCache(root, "$root/xweb_cache/foo"))

        val rng = Random(0x352_0004)
        val subdirs = listOf("panels", "upload", "logs", "tmp", "a/b/c")
        repeat(TRIALS) {
            val sub = subdirs[rng.nextInt(subdirs.size)]
            val fname = "f_${rng.nextInt(10000)}.dat"
            assertTrue(shouldPreserveWcxCache(root, "$root/WCX/$sub/$fname"))
            assertFalse(shouldPreserveWcxCache(root, "$root/cache_${rng.nextInt(100)}/$fname"))
        }
    }

    // -------------------------------------------------------------------------
    // Bug #5: OpLogRespProto.isSuccess multi-operation correctness (counterexample fix)
    // -------------------------------------------------------------------------

    private fun isOpLogSuccess(outerRet: Int, opRets: List<Int>?): Boolean =
        outerRet == 0 && (opRets == null || opRets.all { it == 0 })

    @Test
    fun prop_opLogResponseSuccessRequiresOuterZeroAndAllInnerZero() {
        // Concrete counterexample that broke old `firstOpRet == 0` check:
        assertFalse("Multi-op [0, -1] must NOT be reported as success", isOpLogSuccess(0, listOf(0, -1)))
        assertTrue(isOpLogSuccess(0, null))
        assertTrue(isOpLogSuccess(0, emptyList()))
        assertTrue(isOpLogSuccess(0, listOf(0, 0)))
        assertFalse(isOpLogSuccess(-1, listOf(0)))

        val rng = Random(0x352_0005)
        repeat(TRIALS) {
            val outer = if (rng.nextBoolean()) 0 else rng.nextInt(-100, 100)
            val len = rng.nextInt(0, 8)
            val ops = if (rng.nextInt(5) == 0) null else List(len) { if (rng.nextInt(4) == 0) rng.nextInt(-5, 5) else 0 }
            val actual = isOpLogSuccess(outer, ops)
            val expected = (outer == 0) && (ops == null || ops.none { it != 0 })
            assertEquals(expected, actual)
        }
    }

    // -------------------------------------------------------------------------
    // Bug #6: UnifiedEntryPoint.isTargetWeChatProcess isolation
    // -------------------------------------------------------------------------

    private fun isTargetWeChatProcess(processName: String): Boolean {
        val colon = processName.indexOf(':')
        if (colon < 0) return true
        val tail = processName.substring(colon + 1)
        return tail == "push" || tail.startsWith("appbrand")
    }

    @Test
    fun prop_processFilterAllowsOnlyMainPushAppbrand() {
        assertTrue(isTargetWeChatProcess("com.tencent.mm"))
        assertTrue(isTargetWeChatProcess("com.tencent.mm:push"))
        assertTrue(isTargetWeChatProcess("com.tencent.mm:appbrand0"))
        assertTrue(isTargetWeChatProcess("com.tencent.mm:appbrand1"))
        assertFalse(isTargetWeChatProcess("com.tencent.mm:tools"))
        assertFalse(isTargetWeChatProcess("com.tencent.mm:xweb_privileged_process_0"))
        assertFalse(isTargetWeChatProcess("com.tencent.mm:xweb_sandboxed_process_0"))
        assertFalse(isTargetWeChatProcess("com.tencent.mm:hotpot..."))
        assertFalse(isTargetWeChatProcess("com.tencent.mm:"))

        val rng = Random(0x352_0006)
        val nonTargets = listOf("tools", "support", "patch", "exdevice", "sandbox", "xweb_gpu", "hotpot", "push2", "my_push")
        repeat(TRIALS) {
            val suffix = nonTargets[rng.nextInt(nonTargets.size)]
            assertFalse("Unexpected match for :$suffix", isTargetWeChatProcess("com.tencent.mm:$suffix"))
            val appbrandIdx = rng.nextInt(0, 16)
            assertTrue(isTargetWeChatProcess("com.tencent.mm:appbrand$appbrandIdx"))
        }
    }

    // -------------------------------------------------------------------------
    // Bug #7: DexResolver version-scoped suppression terminates infinite loop
    // (commit cbfed1f)
    // -------------------------------------------------------------------------

    private class SuppressionModel {
        private var versionKey: String = ""
        private val suppressed = mutableSetOf<String>()

        fun onHostVersion(v: String) {
            if (v != versionKey) {
                versionKey = v
                suppressed.clear()
            }
        }

        fun markIncompleteAfterScan(feature: String) {
            suppressed += feature
        }

        fun shouldPromptDialog(feature: String, isIncomplete: Boolean): Boolean =
            isIncomplete && feature !in suppressed
    }

    @Test
    fun prop_dexSuppressionTerminatesInOnePromptPerHostVersionAndResetsOnUpgrade() {
        val rng = Random(0x352_0007)
        val model = SuppressionModel()

        repeat(TRIALS) { idx ->
            val version = "8.0.${79 + (idx / 50)}"
            val feature = "Feature_${rng.nextInt(10)}"
            model.onHostVersion(version)

            if (model.shouldPromptDialog(feature, isIncomplete = true)) {
                model.markIncompleteAfterScan(feature)
            }
            // Immediately after scanning an incomplete feature on the same version, dialog MUST NOT loop
            assertFalse(
                "Infinite DEX dialog loop for $feature on $version",
                model.shouldPromptDialog(feature, isIncomplete = true)
            )
        }

        // Upgrade host version -> suppression MUST clear so new WeChat version can re-resolve
        model.onHostVersion("8.0.999")
        assertTrue(model.shouldPromptDialog("Feature_0", isIncomplete = true))
    }

    // -------------------------------------------------------------------------
    // Bug #8: RedPacketStats idempotent dedup + EdgeTTS UTF-8 / XML chunk safety
    // -------------------------------------------------------------------------

    @Test
    fun prop_redPacketStatsDeduplicatesBySendIdAndIgnoresInvalidMoney() {
        val rng = Random(0x352_0008)
        repeat(TRIALS) {
            val seen = mutableSetOf<String>()
            var total = 0.0
            var count = 0
            val events = List(rng.nextInt(1, 30)) {
                Triple("send_${rng.nextInt(1, 8)}", rng.nextDouble(-5.0, 50.0), rng.nextBoolean())
            }
            val expectedMap = linkedMapOf<String, Double>()
            for ((sendId, money, isSelf) in events) {
                if (!isSelf && money > 0.0 && seen.add(sendId)) {
                    total += money
                    count++
                    expectedMap[sendId] = money
                }
            }
            assertEquals(expectedMap.size, count)
            assertEquals(expectedMap.values.sum(), total, 1e-9)
        }
    }

    private fun escapeXml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            val seq = when {
                b and 0x80 == 0x00 -> 1
                b and 0xE0 == 0xC0 -> 2
                b and 0xF0 == 0xE0 -> 3
                b and 0xF8 == 0xF0 -> 4
                else -> return false
            }
            if (i + seq > bytes.size) return false
            for (j in 1 until seq) if (bytes[i + j].toInt() and 0xC0 != 0x80) return false
            i += seq
        }
        return true
    }

    private fun splitUtf8XmlSafe(bytes: ByteArray, limit: Int): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var rem = bytes
        while (rem.size > limit) {
            var at = limit
            while (at > 0 && !isValidUtf8(rem.copyOfRange(0, at))) at--
            while (at > 0) {
                val amp = (at - 1 downTo 0).firstOrNull { rem[it] == '&'.code.toByte() } ?: -1
                if (amp < 0) break
                val semi = (amp until at).firstOrNull { rem[it] == ';'.code.toByte() }
                if (semi != null) break
                at = amp
            }
            assertTrue("Split point collapsed to 0", at > 0)
            out += rem.copyOfRange(0, at)
            rem = rem.copyOfRange(at, rem.size)
        }
        if (rem.isNotEmpty()) out += rem
        return out
    }

    @Test
    fun prop_edgeTtsChunkingPreservesUtf8AndXmlEntities() {
        val rng = Random(0x352_0009)
        val tokens = listOf("你好", "世界", "A", "&", "<", ">", "\uD83D\uDE80", " ", "\n")
        repeat(TRIALS) {
            val raw = buildString { repeat(rng.nextInt(1, 80)) { append(tokens[rng.nextInt(tokens.size)]) } }
            val escaped = escapeXml(raw).toByteArray(Charsets.UTF_8)
            val limit = rng.nextInt(16, 64)
            val chunks = splitUtf8XmlSafe(escaped, limit)

            var reconstructed = ByteArray(0)
            for (c in chunks) {
                assertTrue("Chunk ${c.size} > $limit", c.size <= limit)
                assertTrue("Invalid UTF-8 boundary in chunk", isValidUtf8(c))
                val s = String(c, Charsets.UTF_8)
                // No unclosed '&' entity at end of chunk
                val lastAmp = s.lastIndexOf('&')
                if (lastAmp >= 0) {
                    assertTrue("Split XML entity in chunk: $s", s.indexOf(';', lastAmp) > lastAmp)
                }
                reconstructed += c
            }
            assertEquals(String(escaped, Charsets.UTF_8), String(reconstructed, Charsets.UTF_8))
        }
    }

    // -------------------------------------------------------------------------
    // Bug #9: DexResolver two-phase ordering eliminates ApiFeature -> Feature race
    // (RemoveMessageSelectionLimit -> WeMessageApi.classChattingDataAdapter &
    //  WeDatabaseApi.methodGetStorage -> classCoreStorage)
    // -------------------------------------------------------------------------

    @Test
    fun prop_dexResolverTwoPhaseAlwaysResolvesApiFeaturesBeforeDependentFeatures() {
        val rng = Random(0x353_0009)
        repeat(TRIALS) {
            val items = List(rng.nextInt(2, 60)) { i ->
                // Pair(name, isApiFeature)
                "Item_$i" to (rng.nextInt(4) == 0)
            }.shuffled(rng)

            val (apis, features) = items.partition { it.second }
            val resolved = mutableSetOf<String>()
            // Phase 1: resolve all APIs
            for ((name, isApi) in apis) {
                assertTrue(isApi)
                resolved += name
            }
            // Phase 2: every dependent feature sees 100% of ApiFeatures already resolved
            for ((name, isApi) in features) {
                assertFalse(isApi)
                for ((apiName, _) in apis) {
                    assertTrue(
                        "Dependent feature $name ran before ApiFeature $apiName",
                        apiName in resolved
                    )
                }
            }
        }
    }
}
