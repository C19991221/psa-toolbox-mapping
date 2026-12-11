package com.bandwa.openadb.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bandwa.openadb.presentation.ui.AppTheme

/**
 * 加油记账三个弹窗（补录 / 加油后提醒 / 油箱容量）的公共外壳。
 *
 * 这三个框原来是各写各的：一个 `width(560.dp)` 写死，两个 `widthIn(620).fillMaxWidth(0.94f)`；
 * 标题字号 28.sp 与 headlineLarge 混用；按钮行一个带上下 padding、一个不带。
 * 在手机横屏上一比就是三个软件。样式只在这里定义一次，三个调用点只提供内容。
 *
 * 高度上限按屏幕算（`屏高 − 32dp`）：车机 720px 屏约 432dp、手机横屏约 518dp，
 * 写死任何一个数都会让另一头把按钮顶出屏幕。
 */
@Composable
fun FuelDialogCard(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    confirmText: String = "确认",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = AppTheme.colors
    val maxHeight = (LocalConfiguration.current.screenHeightDp - 32).dp

    Column(
        modifier = modifier
            .widthIn(max = 1000.dp)
            .fillMaxWidth(0.94f)
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(28.dp))
            .background(colors.backgroundColor)
            .padding(start = 40.dp, end = 40.dp, top = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = AppTheme.typography.headlineLarge,
            color = colors.textColorPrimary,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = AppTheme.typography.bodyLarge,
                color = colors.textColorSecondary,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(10.dp))

        // 内容槽挂 weight(fill = false)：这份剩余高度是**预算**，内容按自然高度画、
        // 不撑开，按钮因此永远被压在框内（车机屏只有 384dp 高，去掉 weight 会把按钮顶出屏幕）。
        // ⚠ 空白不是这里造成的：真因是分隔线写死 height(200dp)+padding(48dp×2)=296dp
        //   把 Row 撑到 555px（见 FuelAmountInput.kt 的 FuelEntryForm）。那条已修，
        //   现在内容自然高度≈预算，槽里只剩几 dp。
        // 不要加 verticalScroll —— 滚动容器会把数字位的上下拖动当成翻页吞掉（m24745）。
        Column(
            modifier = Modifier.weight(1f, fill = false),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )

        // ⚠ 这里**不能**先写 widthIn 再写 fillMaxWidth：widthIn 会先把父约束夹到上限，
        //   后面的 fillMaxWidth(比例) 就按那个夹过的值算。之前 `widthIn(max=640.dp)
        //   .fillMaxWidth(0.72f)` 实际只得到 0.72×640dp＝460dp，车机上量到 612px、
        //   每个按钮仅 290px（用户 m25372「取消和确定按钮太窄了」）。
        //   现在只按父宽取比例，不再夹上限。
        Row(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            TextButton(
                modifier = Modifier.weight(1f),
                text = "取消",
                onclickListener = onDismiss,
            )
            TextButton(
                modifier = Modifier.weight(1f),
                text = confirmText,
                onclickListener = onConfirm,
            )
        }
    }
}
