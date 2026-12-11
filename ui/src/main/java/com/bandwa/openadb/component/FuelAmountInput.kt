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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
// 数字轮盘的唯一样式。补录弹窗、加油后弹窗、油箱容量弹窗共用这一套尺寸。
//
// 宽度不写死：每位数字拿 `weight(1f)`，跟着弹窗宽度一起伸缩 —— 之前写死 48dp
// 时两组数字加起来只占弹窗的 3/4，两边空一大块（用户 m24813「控件都不占满弹窗」）。
// ─────────────────────────────────────────────────────────────────────────────
private val DigitBoxHeight = 72.dp
private val DigitSpacing = 6.dp
private val StepButtonHeight = 40.dp
private val DigitCorner = 12.dp

/**
 * 加油记账的表单值。金额单位是**分**，油价是**分/升**，升数是**0.01 升**。
 *
 * 表单只让用户填「总金额」和「油价」两项，升数由前两者算出来
 * （`升数 = 金额 ÷ 油价`）—— 它只是记账要存的一个派生值，不再是可输入的字段。
 */
data class FuelEntryValue(
    val amountCents: Int = 0,
    val pricePerLiterCents: Int? = null,
    val litersCenti: Int? = null,
)

/**
 * 加油记账表单：**总金额**与**油价**左右并列，各自独立调，互不联动。
 *
 * 为什么全是加减按钮而不是输入框：车机上弹窗里没法可靠地起软键盘
 * （之前几次实车都是点不出键盘），加减是唯一稳的交互。数字本身**同时支持上下拖动**，
 * 手指从下往上滑是加、从上往下滑是减，保留原来滚轮的手感。
 *
 * 为什么不再联动：早先三项互相倒推（改金额就反算油价、改油价就反算升数），
 * 用户反馈「动一个其他的跟着变」，数字会自己跳。现在只有两个输入项，
 * 升数在 [onValueChange] 里一次性算出来交给调用方，界面上不再回写任何一项。
 */
@Composable
fun FuelEntryForm(
    initial: FuelEntryValue,
    onValueChange: (FuelEntryValue) -> Unit,
    modifier: Modifier = Modifier,
) {
    var amountCents by remember(initial) { mutableStateOf(initial.amountCents.coerceAtLeast(0)) }
    var priceCents by remember(initial) { mutableStateOf(initial.pricePerLiterCents?.takeIf { it > 0 }) }

    fun emit() {
        onValueChange(
            FuelEntryValue(
                amountCents = amountCents,
                pricePerLiterCents = priceCents,
                litersCenti = FuelLedger.litersCentiFromCents(amountCents, priceCents),
            )
        )
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            // IntrinsicSize.Min：行高由「最高的那一列」决定（数字列 = 加减钮 + 数字格），
            // 分隔线只在这段高度里居中画一条，不再反过来撑高整行。
        .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.Top,
    ) {
        // ── 总金额：百十个元 . 角分 ──
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FieldLabel("总金额")
            Spacer(Modifier.height(6.dp))
            CentsStepperRow(
                modifier = Modifier.fillMaxWidth(),
                cents = amountCents,
                onChange = { newCents ->
                    amountCents = newCents
                    emit()
                },
            )
        }

        // ── 中间短分隔线：两组数字靠在一起时容易看串，一条细竖线就分得开 ──
        // ⚠ 高度**不能**写死：之前是 height(200.dp) + padding(vertical=48.dp)，
        //   合计 296dp，而两侧数字列只有 ~156dp ⇒ 多出的 140dp 全变成
        //   数字与按钮之间的大片空白（用户 m25249「还大量空白」的真因）。
        //   现在 fillMaxHeight() 只吃 Row 的高度（Row 由 IntrinsicSize.Min 定高），
        //   上下各留 12dp 内边距，线永远跟数字列等高。
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .width(1.dp)
                .background(AppTheme.colors.glassBorderColor),
        )

        // ── 油价：整数两位 + 小数两位 ──
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FieldLabel("油价（元/L）")
            Spacer(Modifier.height(6.dp))
            PriceStepperRow(
                modifier = Modifier.fillMaxWidth(),
                cents = priceCents,
                onChange = { newPrice ->
                    priceCents = newPrice
                    emit()
                },
            )
            Spacer(Modifier.height(4.dp))
            // 油价可以不填（只记得加了两块百）；填了清空可回到「未填」。
            Text(
                text = if (priceCents == null) "未填" else "清空",
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.textColorSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(DigitCorner))
                    .clickable(enabled = priceCents != null) {
                        priceCents = null
                        emit()
                    }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        style = AppTheme.typography.titleMedium,
        color = AppTheme.colors.textColorSecondary,
        maxLines = 1,
    )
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
    modifier: Modifier = Modifier,
) {
    // 从「百元」到「分」的单位，单位是分。
    val units = listOf(10000, 1000, 100, 10, 1)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DigitSpacing),
    ) {
        units.forEachIndexed { index, unit ->
            if (index == 3) {
                DecimalPoint()
            }
            val digit = (cents / unit) % 10
            DigitColumn(
                digit = digit,
                onStep = { delta -> onChange(stepUnit(cents, unit, digit, delta)) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 油价轮盘：`元元 . 角分`，四位数字。未填时按 [defaultCents] 画灰字，
 * 第一下加减就从默认值起步（用户不必先点「填入」）。
 */
@Composable
private fun PriceStepperRow(
    cents: Int?,
    onChange: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    defaultCents: Int = 799,
) {
    val unset = cents == null || cents <= 0
    val value = cents?.takeIf { it > 0 } ?: defaultCents
    // 整数两位 + 小数两位，单位是分：1000、100、10、1。
    val units = listOf(1000, 100, 10, 1)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DigitSpacing),
    ) {
        units.forEachIndexed { index, unitValue ->
            if (index == 2) {
                DecimalPoint(dimmed = unset)
            }
            val digit = (value / unitValue) % 10
            DigitColumn(
                digit = digit,
                onStep = { delta ->
                    val next = stepUnit(value, unitValue, digit, delta)
                    // 减到 0 就当作「未填」：不然会画成灰字默认价，看着像自己跳了。
                    onChange(if (next <= 0) null else next)
                },
                dimmed = unset,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DecimalPoint(dimmed: Boolean = false) {
    Text(
        text = ".",
        style = AppTheme.typography.titleMedium,
        color = if (dimmed) AppTheme.colors.textColorSecondary else AppTheme.colors.textColorPrimary,
    )
}

/**
 * 油箱容量轮盘：`十位 个位 . 十分位 百分位`，四位数字，单位 0.01 L。
 *
 * 用户 m24885：「油箱容量两位数就行，小数点后两位」⇒ 整数只留两位（最大 99.99 L，
 * 覆盖这台车的 53 L 与绝大多数乘用车油箱），小数两位。
 */
@Composable
fun TankStepperRow(
    initialCentiLiters: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var value by remember(initialCentiLiters) { mutableStateOf(initialCentiLiters.coerceAtLeast(0)) }
    // 十位、个位、十分位、百分位（单位都是 0.01 L）。
    val units = listOf(1000, 100, 10, 1)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DigitSpacing),
    ) {
        units.forEachIndexed { index, unit ->
            if (index == 2) {
                DecimalPoint()
            }
            val digit = (value / unit) % 10
            DigitColumn(
                digit = digit,
                onStep = { delta ->
                    value = stepUnit(value, unit, digit, delta)
                    onValueChange(value)
                },
                modifier = Modifier.weight(1f),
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
 * 宽度跟着 [Modifier.weight] 走（由外层 Row 决定），三个弹窗都用这一个。
 */
@Composable
private fun DigitColumn(
    digit: Int,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
    dimmed: Boolean = false,
    boxHeight: Dp = DigitBoxHeight,
    textStyle: TextStyle = AppTheme.typography.displayLarge,
) {
    var increasing by remember { mutableStateOf(true) }
    var accumulated by remember { mutableFloatStateOf(0f) }
    val colors = AppTheme.colors
    // 每滑过 22dp 走一格，让拖动距离和数字变化绑定，手感比连点按钮顺。
    val threshold = 22f
    // pointerInput(Unit) 不会随重组重启，闭包里必须拿「最新」的 onStep，
    // 否则拖动两下之后改的还是首次组合时那个旧金额（数字不跟手）。
    val currentOnStep by rememberUpdatedState(onStep)

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        StepButton(symbol = "+", modifier = Modifier.fillMaxWidth()) {
            increasing = true
            onStep(1)
        }
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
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
                        // ⚠ 这里曾经写成 `accumulated -= step * threshold`：向下拖时
                        // accumulated 为正、step 为 -1，减负数等于越加越大 ⇒ while 永不退出，
                        // 主线程卡死（实测 ANR「Input dispatching timed out … Waited 5000ms」）。
                        // 正确写法是加，方向语义：上拖（负）增、下拖（正）减。
                        while (abs(accumulated) >= threshold) {
                            val step = if (accumulated < 0) 1 else -1
                            accumulated += step * threshold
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
        StepButton(symbol = "−", modifier = Modifier.fillMaxWidth()) {
            increasing = false
            onStep(-1)
        }
    }
}

@Composable
private fun StepButton(
    symbol: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    Box(
        modifier = modifier
            .height(StepButtonHeight)
            .clip(RoundedCornerShape(DigitCorner))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            style = AppTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = colors.textColorPrimary,
        )
    }
}
