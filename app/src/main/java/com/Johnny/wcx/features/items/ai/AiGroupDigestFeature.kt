package com.Johnny.wcx.features.items.ai

import com.Johnny.wcx.ai.group.GroupDigestScheduler
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.HostInfo

/**
 * 群总结的后台入口与首页按钮开关（默认关闭，避免在微信首页顶栏常驻悬浮按钮和 400ms 轮询）。
 */
@Feature(
    name = "群聊总结",
    categories = ["聊天"],
    description = "按设定频率把群消息整理成摘要，并在首页标题栏显示群总结入口（默认关闭）",
)
object AiGroupDigestFeature : SwitchFeature() {

    override fun onEnable() {
        GroupDigestScheduler.onEnable()
        GroupDigestEntry.register(HostInfo.application)
    }

    override fun onDisable() {
        GroupDigestEntry.unregister()
        GroupDigestScheduler.onDisable()
    }
}
