package com.Johnny.wcx.features.items.entertain

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.features.api.core.WeApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.SelfProfileField
import com.Johnny.wcx.features.api.net.WePacketHelper
import com.Johnny.wcx.features.api.net.models.protobuf.ModProfileProto
import com.Johnny.wcx.features.api.net.models.protobuf.OpLog
import com.Johnny.wcx.features.api.net.models.protobuf.OpLogRespProto
import com.Johnny.wcx.features.api.net.models.protobuf.UserNameProto
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "清空资料信息", categories = ["娱乐"], description = "清空当前用户的地区与性别等资料信息")
object ClearProfileDetails : ClickableFeature() {

    private const val TAG = "ClearProfileDetails"

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var clearSignature by remember { mutableStateOf(false) }
            AlertDialogContent(
                title = { Text("清空资料信息") },
                text = {
                    Column {
                        Text("确定清空地区与性别吗？清空后仍可重新选择。")
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { clearSignature = !clearSignature }
                        ) {
                            Checkbox(checked = clearSignature, onCheckedChange = { clearSignature = it })
                            Spacer(Modifier.width(4.dp))
                            Text("同时清空个性签名")
                        }
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    Button(onClick = {
                        val selfWxId = runCatching { WeApi.selfWxId }.getOrDefault("")
                        val selfNick = WeDatabaseApi.getSelfProfileField(SelfProfileField.NAME, "")?.toString().orEmpty()
                        val keptSignature = if (clearSignature) {
                            ""
                        } else {
                            WeDatabaseApi.getSelfProfileField(SelfProfileField.SIGNATURE, "")?.toString().orEmpty()
                        }

                        // oplog cmd 1 (ModUserInfo / ri4):
                        // - flag=128 (0x80) + personalCard=1 (field 14) 告知服务端按完整资料卡字段覆盖
                        // - sex=0 (field 10), province="" (11), city="" (12), country="" (27)
                        val profile = ModProfileProto(
                            flag = 128,
                            userName = UserNameProto(selfWxId),
                            nickName = UserNameProto(selfNick),
                            sex = 0,
                            province = "",
                            city = "",
                            signature = keptSignature,
                            personalCard = 1,
                            country = "",
                        )
                        val reqBytes = OpLog.encodeRequest(
                            listOf(OpLog.operationWithDefaults(OpLog.CMD_MOD_PROFILE, profile))
                        )

                        WePacketHelper.sendCgiRaw(
                            "/cgi-bin/micromsg-bin/oplog",
                            681, 0, 0,
                            reqBytes = reqBytes
                        ) {
                            onSuccess { bytes ->
                                val resp = bytes?.let {
                                    runCatching { OpLogRespProto.decode(it) }
                                        .onFailure { err -> WeLogger.w(TAG, "decode oplog resp failed", err) }
                                        .getOrNull()
                                }
                                WeLogger.i(TAG, "success: ret=${resp?.ret}, opRet=${resp?.firstOpRet}")

                                var localSynced = false
                                if (resp?.isSuccess == true) {
                                    localSynced = syncLocalProfileCache(clearSignature)
                                }

                                val detail = buildString {
                                    append("服务器返回码: ${resp?.ret ?: "未知"}")
                                    resp?.firstOpRet?.let { append("\n操作结果码: $it") }
                                    if (resp?.isSuccess == true) {
                                        append("\n本地资料缓存同步: ${if (localSynced) "已更新" else "未就绪"}")
                                        append("\n\n说明：通讯录名片若仍显示旧地区，重启微信或从好友视角查看即可刷新；若微信服务端禁止将已选性别重置为未知，性别栏可能由服务端保留原值。")
                                    }
                                }
                                showComposeDialog(context) {
                                    AlertDialogContent(
                                        title = { Text(if (resp?.isSuccess == true) "清空请求已生效" else "请求已返回") },
                                        text = { Text(detail) },
                                        confirmButton = {
                                            TextButton(onClick = onDismiss) { Text("关闭") }
                                        }
                                    )
                                }
                            }

                            onFailure { type, code, msg ->
                                WeLogger.e(TAG, "clear profile failed: type=$type, code=$code, msg=$msg")
                                showComposeDialog(context) {
                                    AlertDialogContent(
                                        title = { Text("发送失败") },
                                        text = { Text("type: $type, code: $code, msg: $msg") },
                                        confirmButton = {
                                            TextButton(onClick = onDismiss) { Text("关闭") }
                                        }
                                    )
                                }
                            }
                        }
                        onDismiss()
                    }) { Text("确定") }
                })
        }
    }

    private fun syncLocalProfileCache(clearSignature: Boolean): Boolean {
        val updates = mutableListOf<Pair<SelfProfileField, Any>>(
            SelfProfileField.GENDER to 0,
            SelfProfileField.CITY to "",
            SelfProfileField.PROVINCE to "",
            SelfProfileField.COUNTRY_CODE to "",
            SelfProfileField.PROVINCE_CODE to "",
            SelfProfileField.CITY_CODE to "",
        )
        if (clearSignature) {
            updates += SelfProfileField.SIGNATURE to ""
        }
        return updates.all { (field, value) ->
            WeDatabaseApi.setSelfProfileField(field, value)
        }
    }

    override val noSwitchWidget: Boolean
        get() = true
}
