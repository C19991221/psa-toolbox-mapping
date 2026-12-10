package com.bandwa.openadb.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bandwa.openadb.presentation.ui.AppTheme
import com.bandwa.openadb.util.FuelLedger
import kotlin.math.abs

// ─────────────────────────────────────────────────────────────────────────────
// 数字轮盘的唯一样式。
//
// 这里刻意把尺寸、字号、圆角、按钮高度全部做成常量：补录弹窗、加油后弹窗、
// 油箱容量弹窗必须长得一模一样。之前三处各写各的（62×52 / 34×52 / 92×92，
// 按钮一会儿上下叠、一会儿左右排，字号一会儿 displayLarge 一会儿 headlineLarge），
// 同一个人打开三个框会以为是三个软件。
//
// 结构统一为「每位数字一列：上面 +、中间数字、下面 −」——加油金额离不开逐位进位
// （把百位从 2 拨到 3），所以不能退化成「整行一个 ±1 分」。
// ─────────────────────────────────────────────────────────────────────────────
private val DigitBoxWidth = 48.dp
private val DigitBoxHeight = 48.dp
private val DigitSpacing = 4.dp
private val StepButtonHeight = 20.dp
private val DigitCorner = 12.dp

/**
 * 辅助行（油价 / 加油量）的固定总宽。
 *
 * 不能靠内容自适应：两行内容宽窄不同（油价那行多一个「清空」），又都居中，
 * 结果两行的标签一个在 x=833、一个在 x=879 —— 视觉上就是没对齐的两列。
 * 给同一个固定宽度 + 左对齐，两行才咬在一条竖线上。
 */
private val AuxRowWidth = 400.dp

/**
 * 加油记账的表单值。金额单位是**分**，油价是**分/升**，升数是**0.01 升**。
 *
 * 三者互相联动（见 [FuelEntryForm]）：改任意一项，剩下两项里已知的那项参与换算。
 * 油价与升数都可以留空（null）—— 用户可能只记得「加了两百块」。
 */
data class FuelEntryValue(
    val amountCents: Int = 0,
    val pricePerLiterCents: Int? = null,
    val litersCenti: Int? = null,
)

/**
 * 加油记账表单：金额（精确到分）＋ 可选的油价、加油量。
 *
 * 为什么全是加减按钮而不是输入框：车机上弹窗里没法可靠地起软键盘
 * （之前几次实车都是点不出键盘），旋钮/加减是唯一稳的交互。
 * 数字本身**同时支持上下拖动**，手指从下往上滑是加、从上往下滑是减，
 * 保留原来滚轮的手感，按钮只是给点按留的退路。
 */
@Composable
fun FuelEntryForm(
    initial: FuelEntryValue,
    onValueChange: (FuelEntryValue) -> Unit,
    modifier: Modifier = Modifier,
    showAuxiliary: Boolean = true,
) {
    var amountCents by remember(initial) { mutableStateOf(initial.amountCents.coerceAtLeast(0)) }
    var priceCents by remember(initial) { mutableStateOf(initial.pricePerLiterCents?.takeIf { it > 0 }) }
    var litersCenti by remember(initial) { mutableStateOf(initial.litersCenti?.takeIf { it > 0 }) }

    fun emit(newAmount: Int, newPrice: Int?, newLiters: Int?) {
        onValueChange(FuelEntryValue(newAmount, newPrice, newLiters))
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // ── 金额：百十个元 . 角分 ──
        CentsStepperRow(
            cents = amountCents,
            onChange = { newCents ->
                amountCents = newCents
                // 金额变了：油价已知就用油价算升数，否则用升数算油价；都空则都不动。
                when {
                    priceCents != null -> litersCenti = FuelLedger.litersCentiFromCents(newCents, priceCents)
                    litersCenti != null -> priceCents = FuelLedger.priceCentsFromCents(newCents, litersCenti)
                }
                emit(amountCents, priceCents, litersCenti)
            },
        )

        Spacer(Modifier.height(4.dp))
        Text(
            text = "¥ " + FuelLedger.formatYuan(amountCents),
            style = AppTheme.typography.headlineLarge,
            color = AppTheme.colors.textColorAccent,
        )

        if (!showAuxiliary) {
            return@Column
        }

        Spacer(Modifier.height(10.dp))

        // ── 油价（可空）──
        AuxiliaryStepperRow(
            label = "油价",
            unit = "元/L",
            cents = priceCents,
            integerDigits = 2,
            defaultCents = 799,
            onCentsChange = { newPrice ->
                priceCents = newPrice
                if (newPrice != null) {
                    if (litersCenti != null) {
                        amountCents = (newPrice.toLong() * litersCenti!! / 100L).toInt()
                    } else if (amountCents > 0) {
                        litersCenti = FuelLedger.litersCentiFromCents(amountCents, newPrice)
                    }
                }
                emit(amountCents, priceCents, litersCenti)
            },
        )

        Spacer(Modifier.height(8.dp))

        // ── 加油量（可空）──
        AuxiliaryStepperRow(
            label = "加油量",
            unit = "L",
            cents = litersCenti,
            integerDigits = 2,
            defaultCents = 3000,
            onCentsChange = { newLiters ->
                litersCenti = newLiters
                if (newLiters != null) {
                    if (priceCents != null) {
                        amountCents = (priceCents!!.toLong() * newLiters / 100L).toInt()
                    } else if (amountCents > 0) {
                        priceCents = FuelLedger.priceCentsFromCents(amountCents, newLiters)
                    }
                }
                emit(amountCents, priceCents, litersCenti)
            },
        )

        Spacer(Modifier.height(6.dp))
        Text(
            text = "油价和加油量可以不填；填了任意两项，第三项会自动算出来。",
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.textColorSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 金额轮盘：`元元元 . 角分`，五位数字，每位上下加减、也能上下拖动。
 *
 * [cents] 是唯一真值来源（组件本身不存金额），所以父级换算出的新金额会立刻反映到数字上。
 */
@Composable
fun CentsStepperRow(
    cents: Int,
    onChange: (Int) -> Unit,
) {
    // 从「百元」到「分」的单位，单位是分。
    val units = listOf(10000, 1000, 100, 10, 1)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DigitSpacing)) {
        units.forEachIndexed { index, unit ->
            if (index == 3) {
                Text(
                    text = ".",
                    style = AppTheme.typography.headlineLarge,
                    color = AppTheme.colors.textColorPrimary,
                )
            }
            val digit = (cents / unit) % 10
            DigitColumn(
                digit = digit,
                onStep = { delta -> onChange(stepUnit(cents, unit, digit, delta)) },
            )
        }
    }
}

/**
 * 三位整数轮盘（油箱容量）。与金额轮盘同一套尺寸，只是没有小数点。
 */
@Composable
fun DigitStepperRow(
    initialValue: Int,
    onValueChange: (Int) -> Unit,
) {
    var value by remember(initialValue) { mutableStateOf(initialValue.coerceAtLeast(0)) }
    val units = listOf(100, 10, 1)
    Row(horizontalArrangement = Arrangement.spacedBy(DigitSpacing)) {
        units.forEach { unit ->
            val digit = (value / unit) % 10
            DigitColumn(
                digit = digit,
                onStep = { delta ->
                    value = stepUnit(value, unit, digit, delta)
                    onValueChange(value)
                },
            )
        }
    }
}

/** 只改当前这一位：9 再 +1 回到 0、0 再 -1 回到 9，不向高位进位/借位。 */
private fun stepUnit(value: Int, unit: Int, digit: Int, delta: Int): Int {
    val newDigit = ((digit + delta) % 10 + 10) % 10
    val next = value - digit * unit + newDigit * unit
    return next.coerceAtLeast(0)
}

/**
 * 一个数字位：上面加号、下面减号，中间数字可以上下拖动。
 *
 * 三个弹窗（补录、加油后提醒、油箱容量）都用这一个，尺寸不接受外部覆盖 —— 要改一起改。
 */
@Composable
private fun DigitColumn(
    digit: Int,
    onStep: (Int) -> Unit,
    dimmed: Boolean = false,
    boxWidth: Dp = DigitBoxWidth,
    boxHeight: Dp = DigitBoxHeight,
    textStyle: TextStyle = AppTheme.typography.headlineLarge,
) {
    var increasing by remember { mutableStateOf(true) }
    var accumulated by remember { mutableFloatStateOf(0f) }
    val colors = AppTheme.colors
    // 每滑过 22dp 走一格，让拖动距离和数字变化绑定，手感比连点按钮顺。
    val threshold = 22f
    // pointerInput(Unit) 不会随重组重启，闭包里必须拿「最新」的 onStep，
    // 否则拖动两下之后改的还是首次组合时那个旧金额（数字不跟手）。
    val currentOnStep by rememberUpdatedState(onStep)

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        StepButton(symbol = "+", width = boxWidth) {
            increasing = true
            onStep(1)
        }
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .width(boxWidth)
                .height(boxHeight)
                .clip(RoundedCornerShape(DigitCorner))
                .background(colors.tabBackgroundColor)
                .border(2.dp, colors.glassBorderColor, RoundedCornerShape(DigitCorner))
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { accumulated = 0f },
                        onDragCancel = { accumulated = 0f },
                    ) { _, dragAmount ->
                        accumulated += dragAmount
                        while (abs(accumulated) >= threshold) {
                            val step = if (accumulated < 0) 1 else -1
                            accumulated -= step * threshold
                            increasing = step > 0
                            currentOnStep(step)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = digit,
                transitionSpec = {
                    if (increasing) {
                        (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut())
                    } else {
                        (slideInVertically { -it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut())
                    }
                },
                label = "fuelDigit",
            ) { d ->
                Text(
                    text = d.toString(),
                    style = textStyle,
                    textAlign = TextAlign.Center,
                    color = if (dimmed) colors.textColorSecondary else colors.textColorPrimary,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        StepButton(symbol = "−", width = boxWidth) {
            increasing = false
            onStep(-1)
        }
    }
}

@Composable
private fun StepButton(
    symbol: String,
    width: Dp,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    Box(
        modifier = Modifier
            .width(width)
            .height(StepButtonHeight)
            .clip(RoundedCornerShape(DigitCorner))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            style = AppTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = colors.textColorPrimary,
        )
    }
}

/**
 * 一行可留空的数值，例如 `油价  [+][+][+][+]  元/L  清空`（每位数字自带上下加减）。
 *
 * 两个要点（都是实机踩出来的）：
 * 1. **未填时也把数字轮盘画出来**（灰字、按默认值），用户直接加减就能输入 ——
 *    原来未填时只显示「--」和一个「填入」，等于这一项没法输。
 * 2. 数字列与金额轮盘**同一套尺寸与字号**，不再单独做一套「左右横排」的样式。
 */
@Composable
private fun AuxiliaryStepperRow(
    label: String,
    unit: String,
    cents: Int?,
    integerDigits: Int,
    defaultCents: Int,
    onCentsChange: (Int?) -> Unit,
) {
    val colors = AppTheme.colors
    val unset = cents == null || cents <= 0
    // 未填时用默认值把轮盘撑起来，但保持「未填」的语义（不参与换算，直到用户真的改一位）。
    val value: Int = cents?.takeIf { it > 0 } ?: defaultCents

    Row(
        modifier = Modifier.width(AuxRowWidth),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = AppTheme.typography.titleMedium,
            color = colors.textColorSecondary,
            modifier = Modifier.width(64.dp),
        )

        // 单位按「分」切片：整数部分 integerDigits 位，小数固定两位。
        // place 是「第几位小数」的偏移：整数位 place≥0，Decimal 后 place<0。
        val units = ArrayList<Int>()
        for (place in (integerDigits - 1) downTo -2) {
            var unitValue = 1
            repeat(place + 2) { unitValue *= 10 }
            units.add(unitValue)
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DigitSpacing)) {
            units.forEachIndexed { index, unitValue ->
                if (index == integerDigits) {
                    Text(
                        text = ".",
                        style = AppTheme.typography.headlineLarge,
                        color = if (unset) colors.textColorSecondary else colors.textColorPrimary,
                    )
                }
                val digit = (value / unitValue) % 10
                DigitColumn(
                    digit = digit,
                    onStep = { delta ->
                        val next = stepUnit(value, unitValue, digit, delta)
                        // 未填时第一下就从默认值开始算，用户不必先点「填入」。
                        onCentsChange(if (next <= 0) 0 else next)
                    },
                    dimmed = unset,
                )
            }
        }

        Spacer(Modifier.width(10.dp))
        Text(
            text = if (unset) "$unit 未填" else unit,
            style = AppTheme.typography.bodyMedium,
            color = colors.textColorSecondary,
            modifier = Modifier.widthIn(min = 56.dp),
        )

        if (!unset) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(DigitCorner))
                    .clickable { onCentsChange(null) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "清空",
                    style = AppTheme.typography.bodyMedium,
                    color = colors.textColorSecondary,
                )
            }
        }
    }
}
