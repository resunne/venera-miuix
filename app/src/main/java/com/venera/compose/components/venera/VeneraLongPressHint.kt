package com.venera.compose.components.venera

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.venera.compose.ui.tokens.VeneraTokens

/**
 * 可长按按钮角上的**长按记号**：一枚符号，不是文字。
 *
 * ## 为什么是符号、且每枚钮给不同的符号
 *
 * 按钮本身已经画了主图标，"长按"两个字塞进去要么压住主图标、要么把触控位撑大；
 * 文字在窄屏上还会被裁成"长…"。角上一枚 12dp 的小符号不占一行、不吃点击 ——
 * 手势仍由按钮自己的 `combinedClickable` 处理。
 *
 * 符号要**代表这一枚钮长按真正会做的事**，而不是统一画一根手指：
 * 下载长按 = 重新下载 ⇒ 循环箭头；复制长按 = 分享 ⇒ 分享图标；连播长按 = 调速度 ⇒ 速度表；
 * 收藏长按 = 仅收藏 ⇒ 书签加号。统一的"手指"只说了"能长按"，说不出"长按会怎样"。
 *
 * ## 用法
 *
 * 放在按钮那层 `Box` 里即可，记号自己贴右上角：
 *
 * ```
 * Box(Modifier.size(VeneraIconButtonTouchSize).combinedClickable(...)) {
 *     Icon(主图标, ...)
 *     VeneraLongPressHint(Icons.Outlined.Refresh)   // 有长按就画，没有就不画
 * }
 * ```
 *
 * 颜色走 `textTertiary`：它是**辅助信息**，不与主图标（textPrimary）或
 * "已开启"染色（primary / actionFavorite）抢视线。无障碍描述交给主图标的
 * `contentDescription`（那里已经写清"点做什么、长按做什么"），这里默认不发声，
 * 免得读屏把同一件事念两遍；只有在主图标没写清第二层手势时才传 [contentDescription]。
 */
@Composable
fun BoxScope.VeneraLongPressHint(
    imageVector: ImageVector,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = VeneraTokens
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tokens.color.textTertiary.copy(alpha = 0.78f),
        modifier = modifier
            .align(Alignment.TopEnd)
            .padding(top = tokens.spacing.space1, end = tokens.spacing.space1)
            .size(tokens.spacing.space6),
    )
}
