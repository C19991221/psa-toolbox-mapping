package com.bandwa.openadb.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bandwa.openadb.presentation.ui.AppTheme
import com.bandwa.openadb.preview.CombinedThemePreviews

@Composable
fun SwitchGroup(
    modifier: Modifier = Modifier,
    check: Boolean,
    title: String,
    isEnable: Boolean = true,
    description: String? = null,
    onCheckedChange: (Boolean) -> Unit = {}
) {
    // 整行可点：车机上 54×32dp 的开关本体太好点歪，而「点标题文字没反应」是最常见的挫败点。
    // 关闭时不给点击（isEnable=false），水波纹也不画，视觉上就是"点不动"。
    Row(
        modifier = modifier
            .wrapContentSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = if (isEnable) ripple(color = AppTheme.colors.colorBrand) else null,
                enabled = isEnable,
            ) {
                onCheckedChange(!check)
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        SquareSwitch(
            isSelect = check,
            isEnable = isEnable,
            // 点击交给外层 Row 统一处理，开关本体只负责显示。
            interactive = false,
            onCheckedChange = onCheckedChange
        )
        Column(modifier = Modifier.padding(start = 16.dp)) {
            Text(
                text = title,
                color = AppTheme.colors.textColorPrimary,
                style = AppTheme.typography.titleMedium
            )
            if (description?.isNotEmpty() == true) {
                Text(
                    text = description,
                    color = AppTheme.colors.textColorSecondary,
                    style = AppTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
@CombinedThemePreviews
fun SwitchGroupPreview() {
    SwitchGroup(
        check = false,
        title = "开启ADB开关",
        description = "ADB调试已关闭"
    )
}
