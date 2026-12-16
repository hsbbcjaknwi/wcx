package com.Johnny.wcx.features.items.chat_input_bar_menu

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Send_time_extension
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.ui.WeChatInputBarMenuApi
import com.Johnny.wcx.features.api.ui.WeCurrentConversationApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AiInputField
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.style.WxPalette
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 发送卡片消息。
 *
 * 两种用法：
 * 1. 点一下弹表单，只填「标题 / 描述 / 图片网址」（跳转网址可选，留空就跳图片地址），
 *    先把图片下载成字节，再走微信官方的「分享网页」接口发出。微信会自己把缩略图上传到
 *    自己的图片服务器，所以接收方的手机也能正常显示图；
 *    （早前是手拼 appmsg XML 直接塞外链缩略图，发送方本地能加载出来、接收方加载不到，
 *     对方手机上只会显示一张默认占位图）
 * 2. 兼容老用法：输入框里已经是一段完整 `<msg><appmsg>…</appmsg></msg>` 时，
 *    直接发送它，不弹表单。
 *
 * 注意 UI 必须用 `ui.content` 这套（AlertDialogContent + AiInputField），
 * 和输入栏菜单本体同一套宿主；早前用自绘 Column + material3 输入框时，
 * 弹窗在 wrapContentSize 的 Dialog 里测不出高度，点菜单项看起来完全没反应。
 */
@Feature(
    name = "发送卡片消息",
    categories = ["聊天"],
    description = "输入栏长按菜单里填标题、描述、图片网址，自动生成卡片消息发出"
)
object SendCardMessage : SwitchFeature() {

    private const val TAG = "SendCardMessage"

    private val provider = WeChatInputBarMenuApi.IActionItemsProvider {
        listOf(
            WeChatInputBarMenuApi.ActionItem(
                id = "send_card_message",
                icon = MaterialSymbols.Outlined.Send_time_extension,
                label = "发送卡片消息",
                onClick = { context, chatFooter ->
                    // 菜单点击的任何异常都必须让用户看见，否则表现就是「点了没反应」
                    runCatching { openComposer(context, chatFooter) }
                        .onFailure {
                            WeLogger.e(TAG, "发送卡片消息失败", it)
                            showToast(context, "发送卡片消息失败：${it.message ?: "未知错误"}")
                        }
                }
            )
        )
    }

    override fun onEnable() {
        WeChatInputBarMenuApi.addProvider(provider)
    }

    override fun onDisable() {
        WeChatInputBarMenuApi.removeProvider(provider)
    }

    /**
     * 打开卡片消息表单（也供「聊天输入栏增强」的旧菜单调用 —— 那个菜单此前自己实现了一份
     * 「直接发输入框内容」的逻辑，输入框为空时只提示「输入内容为空!」，用户点菜单项像没反应）。
     */
    internal fun openComposer(context: Context, chatFooter: ChatFooter) {
        val talker = runCatching { WeCurrentConversationApi.value }.getOrNull().orEmpty()
        if (talker.isBlank()) {
            showToast(context, "请先进入一个聊天再发送卡片消息")
            return
        }

        // 老用法：输入框里已经是完整 XML，原样发出去
        val typed = runCatching { chatFooter.lastText }.getOrNull().orEmpty()
        if (typed.contains("<appmsg>")) {
            val ok = runCatching { WeMessageApi.sendXmlAppMsg(talker, typed) }.getOrDefault(false)
            if (ok) {
                showToast(context, "卡片消息已发送")
                runCatching { chatFooter.lastText = "" }
            } else {
                showToast(context, "发送失败，请检查 XML（需要有 title 和 appmsg 节点）")
            }
            return
        }

        showComposeDialog(context) {
            CardComposer(
                onCancel = { onDismiss() },
                onSend = { title, desc, thumb, link ->
                    val target = link.ifBlank { thumb }
                    WeLogger.i(TAG, "发送卡片消息 -> $talker")
                    CoroutineScope(Dispatchers.IO).launch {
                        val result = runCatching {
                            val xml = buildCardXml(title, desc, target, thumb)
                            val ok = WeMessageApi.sendXmlAppMsg(talker, xml)
                            if (ok) "卡片消息已发送" else "发送失败：微信卡片接口不可用"
                        }.getOrElse { "发送异常：${it.message ?: "未知错误"}" }
                        withContext(Dispatchers.Main) {
                            showToast(context, result)
                            if (result == "卡片消息已发送") {
                                runCatching { chatFooter.lastText = "" }
                                onDismiss()
                            }
                        }
                    }
                }
            )
        }
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun buildCardXml(title: String, desc: String, url: String, thumbUrl: String): String =
        "<msg><appmsg appid=\"\" sdkver=\"0\">" +
            "<title>${escapeXml(title)}</title>" +
            "<des>${escapeXml(desc)}</des>" +
            "<action>view</action><type>5</type>" +
            "<url>${escapeXml(url)}</url>" +
            "<thumburl>${escapeXml(thumbUrl)}</thumburl>" +
            "</appmsg></msg>"

    @Composable
    private fun CardComposer(
        onCancel: () -> Unit,
        onSend: (title: String, desc: String, thumb: String, link: String) -> Unit
    ) {
        var title by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var thumb by remember { mutableStateOf("") }
        var link by remember { mutableStateOf("") }
        val ctx = LocalContext.current

        AlertDialogContent(
            title = { Text("发送卡片消息") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "填标题、描述、图片网址就能发；图片会先下载再交给微信上传，对方手机也能看到。跳转网址不填时默认跳到图片地址。",
                        fontSize = 12.sp,
                        color = WxPalette.textSecondary()
                    )
                    Spacer(Modifier.height(10.dp))
                    AiInputField("标题", title, "例如：WCX 更新了", { title = it })
                    Spacer(Modifier.height(10.dp))
                    AiInputField("描述", desc, "一句话说明这张卡片", { desc = it })
                    Spacer(Modifier.height(10.dp))
                    AiInputField("图片网址", thumb, "https://…/cover.jpg", { thumb = it })
                    Spacer(Modifier.height(10.dp))
                    AiInputField("跳转网址（可选）", link, "不填就跳图片地址", { link = it })
                }
            },
            confirmButton = {
                Button(onClick = {
                    when {
                        title.isBlank() -> showToast(ctx, "请填写标题")
                        desc.isBlank() -> showToast(ctx, "请填写描述")
                        thumb.isBlank() -> showToast(ctx, "请填写图片网址")
                        else -> onSend(title.trim(), desc.trim(), thumb.trim(), link.trim())
                    }
                }) { Text("发送") }
            },
            dismissButton = {
                Button(onClick = onCancel) { Text("取消") }
            }
        )
    }
}
