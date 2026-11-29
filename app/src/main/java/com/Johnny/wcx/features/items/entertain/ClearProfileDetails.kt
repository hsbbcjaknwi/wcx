package com.Johnny.wcx.features.items.entertain

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import com.Johnny.wcx.features.api.net.WePacketHelper
import com.Johnny.wcx.features.api.net.models.protobuf.ModProfileProto
import com.Johnny.wcx.features.api.net.models.protobuf.OpLog
import com.Johnny.wcx.features.api.net.models.protobuf.OpLogRespProto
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
            AlertDialogContent(
                title = { Text("清空资料信息") },
                text = { Text("确定清空吗？清空后你仍然可以重新选择资料信息") },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    Button(onClick = {
                        // oplog cmd 1 (ModUserInfo / ri4) 必须经标准 OperationProto(cmdId=1, OpBufProto(len, buf)) 封包，
                        // 且 ModProfileProto 需要 encodeDefaults=true 显式写入空值字段以清空地区与性别。
                        val reqBytes = OpLog.encodeRequest(
                            listOf(OpLog.operationWithDefaults(OpLog.CMD_MOD_PROFILE, ModProfileProto()))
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
                                val detail = buildString {
                                    append("服务器返回码: ${resp?.ret ?: "未知"}")
                                    resp?.firstOpRet?.let { append("\n操作结果码: $it") }
                                    if (resp?.isSuccess == true) {
                                        append("\n\n若本地资料页未立即刷新，重新进入个人资料页或重启微信即可同步。")
                                    }
                                }
                                showComposeDialog(context) {
                                    AlertDialogContent(
                                        title = { Text(if (resp?.isSuccess == true) "清空成功" else "请求已返回") },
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

    override val noSwitchWidget: Boolean
        get() = true
}
