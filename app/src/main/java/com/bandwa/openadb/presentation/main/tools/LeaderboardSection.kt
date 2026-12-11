package com.bandwa.openadb.presentation.main.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bandwa.openadb.component.SelectionText
import com.bandwa.openadb.component.SwitchGroup
import com.bandwa.openadb.component.TextButton
import com.bandwa.openadb.presentation.ui.AppTheme
import com.bandwa.openadb.presentation.ui.LiquidDialog
import com.bandwa.openadb.presentation.ui.LiquidInputDialog
import com.bandwa.openadb.util.lb.LbBoard
import com.bandwa.openadb.util.lb.LbJson

/**
 * 诊断页「实际总里程」后面的排行榜入口（用户 m25755）。
 *
 * 只有服务端部署过才显示；开关默认关，关着的时候不上传也不取榜。
 * 上传的是「装机随机 ID + 自填昵称 + 总里程」，车架号与位置一概不传。
 */
@Composable
fun LeaderboardSection(
    available: Boolean,
    enabled: Boolean,
    nick: String,
    totalMileageKm: Int,
    loading: Boolean,
    board: LbBoard,
    error: String,
    onEnabledChange: (Boolean) -> Unit,
    onNickChange: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    if (!available) return

    var showBoard by remember { mutableStateOf(false) }
    var editingNick by remember { mutableStateOf(false) }
    var showConsent by remember { mutableStateOf(false) }
    // 从「看排行」点出来的同意框：同意后直接把榜单打开，不用再点一次。
    var showBoardAfterConsent by remember { mutableStateOf(false) }

    SelectionText(
        modifier = Modifier.padding(top = 32.dp),
        text = "总里程排行榜",
        showInfoButton = true,
        infoClickListen = { showConsent = true }
    )

    // 打开开关前先把「传什么、不传什么」摆明白，让人有得选（默认还是关）。
    // 描述里带上当前读到的里程：让人一眼看见"传上去的就是这个数"，不是黑箱。
    SwitchGroup(
        check = enabled,
        title = "同意上传总里程，参加排行榜",
        // 里程读不到就不让打开：否则开关打开了却永远传不上去，人只会以为坏了。
        isEnable = totalMileageKm >= 0,
        description = when {
            totalMileageKm < 0 -> "还没读到本车总里程，读到后才能参与"
            enabled -> "已开启，上传的是 $totalMileageKm KM"
            else -> "当前本车 $totalMileageKm KM，打开后上传这个数字"
        },
        onCheckedChange = { want ->
            if (want) showConsent = true else onEnabledChange(false)
        }
    )

    Row(
        modifier = Modifier.padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "昵称：${if (nick.isBlank()) "未设置" else nick}",
            color = AppTheme.colors.textColorSecondary,
            fontSize = 14.sp
        )
        TextButton(
            modifier = Modifier,
            text = if (nick.isBlank()) "设置昵称" else "改昵称",
            onclickListener = { editingNick = true }
        )
        TextButton(
            modifier = Modifier,
            text = if (loading) "加载中…" else "看排行",
            selected = true,
            onclickListener = {
                // 开关没开时不偷偷替人取榜：先问要不要参加。
                if (!enabled) {
                    showBoardAfterConsent = true
                    showConsent = true
                } else {
                    showBoard = true
                    onRefresh()
                }
            }
        )
    }

    if (error.isNotBlank()) {
        Text(
            modifier = Modifier.padding(top = 8.dp),
            text = error,
            color = AppTheme.colors.textColorError,
            fontSize = 13.sp
        )
    }

    if (showConsent) {
        LiquidDialog(
            onDismissRequest = {
                showConsent = false
                showBoardAfterConsent = false
            },
            title = "参加总里程排行榜",
            content = "打开后会上传三样东西：\n\n" +
                "· 本机随机编号（装机时生成，跟车架号无关，重装就换）\n" +
                "· 你自己填的昵称\n" +
                "· 当前总里程\n\n" +
                "不上传车架号、位置、账号，也不会上传任何其它车辆数据。\n" +
                "随时可以关掉这个开关，关掉就不再上传、也不再取榜。",
            confirmText = "同意并开启",
            onConfirm = {
                onEnabledChange(true)
                if (showBoardAfterConsent) {
                    showBoard = true
                    onRefresh()
                }
                showBoardAfterConsent = false
            },
            cancelText = "取消",
        )
    }

    if (editingNick) {
        LiquidInputDialog(
            onDismissRequest = { editingNick = false },
            title = "设置昵称",
            hint = "榜上显示的名字（最多 ${LbJson.MAX_NICK_LENGTH} 个字）",
            initialValue = nick,
            onConfirm = { onNickChange(it) },
        )
    }

    if (showBoard) {
        val body = buildString {
            if (loading && board.top.isEmpty()) {
                append("正在读取…")
            } else if (board.top.isEmpty()) {
                append("还没有人上榜。")
            } else {
                board.top.forEachIndexed { index, entry ->
                    append(index + 1)
                    append(".  ")
                    append(entry.nick)
                    append("    ")
                    append(entry.km)
                    append(" KM\n")
                }
                append("\n共 ")
                append(board.total)
                append(" 人参与")
                if (board.myRank > 0) {
                    append("，你排第 ")
                    append(board.myRank)
                    append(" 名")
                }
            }
        }
        LiquidDialog(
            onDismissRequest = { showBoard = false },
            title = "总里程排行榜",
            content = body,
            confirmText = "关闭",
            onConfirm = { showBoard = false },
        )
    }
}
