package com.Johnny.wcx.features.items.moments

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.isVisible
import com.tencent.mm.plugin.sns.ui.SnsUserUI
import com.tencent.mm.plugin.sns.ui.improve.ImproveSnsTimelineUI
import com.tencent.mm.ui.widget.imageview.WeImageView
import com.tencent.mm.view.recyclerview.WxRecyclerView
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.dexkit.dsl.dexField
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.findViewWhich
import com.Johnny.wcx.ui.utils.findViewsWhich
import com.Johnny.wcx.ui.utils.rootView
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.formatEpoch
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap

@Feature(
    name = "底部详细信息", categories = ["朋友圈"],
    description = "在朋友圈列表项底部显示详情信息"
)
object DisplayDetails : ClickableFeature(), IResolveDex {

    private const val TAG = "DisplayDetails"
    private val ATTACH_DELAYS_MS = longArrayOf(0L, 200L, 800L, 2000L)

    /** Per-root/container attach guards so at most one OnGlobalLayoutListener attaches. */
    private val attachedRoots: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
    private val attachedContainers: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    private class ProcessedItemEntry(
        val snsId: Long,
        val builtText: String,
        val timeViewRef: WeakReference<TextView>,
        val iconHidden: Boolean,
    )

    private val processedItems = WeakHashMap<View, ProcessedItemEntry>()

    private var textFormat by prefOption("moments_details_text_format", DEFAULT_TEXT_FORMAT)
    private var timeFormat by prefOption("moments_details_time_format", DEFAULT_TIME_FORMAT)
    private var hideGroupIcon by prefOption("moments_details_hide_group", false)

    private const val DEFAULT_TEXT_FORMAT = $$"$time | $originalText"
    private const val DEFAULT_TIME_FORMAT = "yyyy-MM-dd HH:mm:ss"

    private const val PH_ORIGINAL = $$"$originalText"
    private const val PH_TIME = $$"$time"
    private const val PH_TYPE = $$"$type"
    private const val PH_SNS_ID = $$"$snsId"
    private const val PH_USER_NAME = $$"$userName"

    private val TIMESTAMP_REGEX = Regex(
        """^\d+分钟前$|^\d+小时前$|^\d+天前$|^刚刚$|^昨天$|^\d+\s*mins?\s*ago$|^\d+\s*hrs?\s*ago$|^\d+\s*days?\s*ago$|^yesterday$""",
        RegexOption.IGNORE_CASE
    )

    override fun onEnable() {
        // SnsUserUI 不含 WxRecyclerView，仅在 ImproveSnsTimelineUI 挂列表监听，避免 4x 无效重试刷屏。
        // SnsUserUI 的底部时间格式仍由下方的 methodGetTimeString hook 覆盖。
        ImproveSnsTimelineUI::class.java.reflekt().firstMethod {
            name = "onCreate"
            parameters(Bundle::class)
        }.hookAfter {
            val activity = thisObject as Activity
            scheduleAttach(activity)
        }

        if (!methodGetTimeString.isPlaceholder) methodGetTimeString.hookAfter {
            val snsInfo = thisObject
            val snsId = (fieldSnsId.field.get(snsInfo) as? Number)?.toLong() ?: return@hookAfter
            val userName = (fieldUserName.field.get(snsInfo) as? String).orEmpty()
            val createTime = (fieldCreateTime.field.get(snsInfo) as? Number)?.toInt() ?: 0
            val type = (fieldType.field.get(snsInfo) as? Number)?.toInt() ?: 0
            val originalText = result as? String ?: ""
            result = buildBottomText(snsId, userName, createTime, type, originalText)
        }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var textFormatInput by remember { mutableStateOf(textFormat) }
            var timeFormatInput by remember { mutableStateOf(timeFormat) }
            var hideGroupIconInput by remember { mutableStateOf(hideGroupIcon) }

            AlertDialogContent(
                title = { Text("朋友圈底部信息详细") },
                text = {
                    DefaultColumn {
                        Text($$"占位符: $originalText $time $type $snsId $userName")
                        OutlinedTextField(
                            value = textFormatInput,
                            onValueChange = { textFormatInput = it },
                            label = { Text("文本格式") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = timeFormatInput,
                            onValueChange = { timeFormatInput = it },
                            label = { Text("时间格式") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        ListItem(
                            modifier = Modifier.clickable { hideGroupIconInput = !hideGroupIconInput },
                            trailingContent = {
                                Switch(
                                    checked = hideGroupIconInput,
                                    onCheckedChange = null
                                )
                            },
                            headlineContent = { Text("隐藏可见范围图标") },
                        )
                    }
                },
                dismissButton = {
                    TextButton(onDismiss) { Text("取消") }
                },
                confirmButton = {
                    Button(onClick = {
                        textFormat = textFormatInput.ifBlank { DEFAULT_TEXT_FORMAT }
                        timeFormat = timeFormatInput.ifBlank { DEFAULT_TIME_FORMAT }
                        hideGroupIcon = hideGroupIconInput
                        showToast("已保存, 重新进入朋友圈后生效")
                        onDismiss()
                    }) {
                        Text("保存")
                    }
                }
            )
        }
    }

    private fun scheduleAttach(activity: Activity) {
        if (activity is SnsUserUI) return
        val root = activity.rootView
        if (attachedRoots.contains(root)) return
        scheduleAttachAttempt(activity, root, attemptIndex = 0)
    }

    private fun scheduleAttachAttempt(activity: Activity, root: ViewGroup, attemptIndex: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (attachedRoots.contains(root)) return
        val delay = if (attemptIndex == 0) {
            ATTACH_DELAYS_MS[0]
        } else {
            ATTACH_DELAYS_MS[attemptIndex] - ATTACH_DELAYS_MS[attemptIndex - 1]
        }
        root.postDelayed({
            if (activity.isFinishing || activity.isDestroyed) return@postDelayed
            if (attachedRoots.contains(root)) return@postDelayed
            val attached = runCatching { attachToLists(root) }.getOrDefault(false)
            if (attached) {
                attachedRoots.add(root)
                return@postDelayed
            }
            if (attemptIndex + 1 < ATTACH_DELAYS_MS.size) {
                scheduleAttachAttempt(activity, root, attemptIndex + 1)
            } else {
                WeLogger.w(TAG, "attach failed after ${ATTACH_DELAYS_MS.size} attempts (${activity.javaClass.simpleName})")
            }
        }, delay)
    }

    private fun attachToLists(root: ViewGroup): Boolean {
        val container = root.findViewWhich<WxRecyclerView> { it is WxRecyclerView } ?: return false
        if (!attachedContainers.add(container)) return true
        container.viewTreeObserver.addOnGlobalLayoutListener {
            for (i in 0 until container.childCount) {
                runCatching {
                    processItemView(container.getChildAt(i))
                }
            }
        }
        return true
    }

    private fun processItemView(itemView: View) {
        val snsInfo = locateSnsInfo(itemView) ?: return

        val snsId = (fieldSnsId.field.get(snsInfo) as? Number)?.toLong() ?: return
        val cached = processedItems[itemView]
        if (cached != null && cached.snsId == snsId) {
            val cachedTv = cached.timeViewRef.get()
            if (cachedTv != null && cachedTv.isVisible) {
                val curText = cachedTv.text?.toString().orEmpty()
                val textReady = curText == cached.builtText || !TIMESTAMP_REGEX.matches(curText.trim())
                if (textReady && (!hideGroupIcon || cached.iconHidden)) {
                    return
                }
            }
        }

        val userName = (fieldUserName.field.get(snsInfo) as? String).orEmpty()
        val createTime = (fieldCreateTime.field.get(snsInfo) as? Number)?.toInt() ?: 0
        val type = (fieldType.field.get(snsInfo) as? Number)?.toInt() ?: 0

        val timeText = formatEpoch(createTime.toLong() * 1000, timeFormat)
        val itemGroup = itemView as ViewGroup
        val timeTextView = itemGroup.findViewWhich<TextView> { view ->
            if (view !is TextView || !view.isVisible) return@findViewWhich false
            val text = view.text?.toString().orEmpty()
            TIMESTAMP_REGEX.matches(text.trim()) || timeText.isNotEmpty() && text.contains(timeText)
        } ?: return

        // The getTimeString hook keeps the time view on the detail text; only fill the bare relative-time gap here.
        val originalText = timeTextView.text?.toString().orEmpty()
        val finalText = if (TIMESTAMP_REGEX.matches(originalText.trim())) {
            val built = buildBottomText(
                snsId = snsId,
                userName = userName,
                createTime = createTime,
                type = type,
                originalText = originalText
            )
            if (originalText != built) {
                timeTextView.text = built
            }
            built
        } else {
            originalText
        }

        var iconHidden = cached?.takeIf { it.snsId == snsId }?.iconHidden ?: false
        if (hideGroupIcon && !iconHidden) {
            val buttons = (timeTextView.parent as? ViewGroup).findViewsWhich<View> {
                it is WeImageView
            }.toList()
            if (buttons.size > 1) {
                WeLogger.i(TAG, "hid visibility button")
                buttons[0].isVisible = false
                iconHidden = true
            }
        }

        processedItems[itemView] = ProcessedItemEntry(
            snsId = snsId,
            builtText = finalText,
            timeViewRef = WeakReference(timeTextView),
            iconHidden = iconHidden,
        )
    }

    private fun buildBottomText(
        snsId: Long,
        userName: String,
        createTime: Int,
        type: Int,
        originalText: String,
    ): String {
        val timeText = formatEpoch(createTime.toLong() * 1000, timeFormat)
        val typeText = "0x" + type.toString(16).uppercase(Locale.ROOT)

        val format = if (CustomDetails.isEnabled) {
            CustomDetails.getCustomText(snsId) ?: textFormat
        } else {
            textFormat
        }
        return format
            .replace(PH_ORIGINAL, originalText)
            .replace(PH_TIME, timeText)
            .replace(PH_TYPE, typeText)
            .replace(PH_SNS_ID, snsId.toString())
            .replace(PH_USER_NAME, userName)
    }

    private val classImproveSnsInfo by dexClass {
        matcher {
            usingEqStrings("ImproveInfo(name=")
        }
    }

    private val classImproveInteractionLayout by dexClass {
        matcher {
            usingEqStrings("MicroMsg.Improve.InteractionLayout")
        }
    }

    private val fieldInteractionSnsInfo by dexField {
        matcher {
            declaredClass(classImproveInteractionLayout.clazz)
            type(classImproveSnsInfo.clazz)
        }
    }

    private val fieldSnsId by dexField {
        matcher {
            declaredClass(classImproveSnsInfo.clazz.superclass!!)
            name = "field_snsId"
        }
    }

    private val fieldUserName by dexField {
        matcher {
            declaredClass(classImproveSnsInfo.clazz.superclass!!)
            name = "field_userName"
        }
    }

    private val fieldCreateTime by dexField {
        matcher {
            declaredClass(classImproveSnsInfo.clazz.superclass!!)
            name = "field_createTime"
        }
    }

    private val fieldType by dexField {
        matcher {
            declaredClass(classImproveSnsInfo.clazz.superclass!!)
            name = "field_type"
        }
    }

    private val methodGetTimeString by dexMethod(allowFailure = true) {
        matcher {
            declaredClass(classImproveSnsInfo.clazz)
            usingEqStrings("getTimeString")
        }
    }

    private fun locateSnsInfo(itemView: View): Any? {
        val interactionView = itemView.findViewWhich<View> {
            classImproveInteractionLayout.clazz.isInstance(it)
        } ?: return null

        return fieldInteractionSnsInfo.field.get(interactionView)
    }
}
