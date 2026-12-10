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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
    val scrollState = rememberScrollState()
    val maxHeight = (LocalConfiguration.current.screenHeightDp - 32).dp

    Column(
        modifier = modifier
            .widthIn(max = 620.dp)
            .fillMaxWidth(0.94f)
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(28.dp))
            .background(colors.backgroundColor)
            .padding(start = 32.dp, end = 32.dp, top = 16.dp),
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

        // 内容自然高度；只有屏幕真的放不下时才滚动（外层 heightIn 兜底）。
        Column(
            modifier = Modifier.verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )

        Row(
            modifier = Modifier
                .width(360.dp)
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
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
