package com.venera.compose.gallery.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.venera.compose.components.venera.VeneraIconButtonTouchSize
import com.venera.compose.components.venera.VeneraLongPressHint
import com.venera.compose.components.venera.VeneraSlider
import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.ui.tokens.VeneraTokens
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text

/**
 * 把 HD / 下载 / 信息 / 复制链接（长按 = 分享）/ 连播 收进底部**同一行**右端的一条。
 * ♥ 已搬到左下角那条常驻行里（与返回、上一页/下一页、页码同排），所以这里从六格缩到五格。
 * 这条栏住在底部操作区的布局流里（不再浮在图上）：点图只收起它，图片随即向上长回来；
 * 它与左下角常驻行、页码**处在同一行**（宿主把它们放进同一个 Row），不再上下各占一行。
 * 之前"pill + 右边独立 FAB"那两截的排法作废 —— 现在只有一截，图才是页面上唯一的主角。
 *
 * [buttonSize] 由宿主按可用宽度挑档：宽屏 28dp（pill 高 32dp，这一行被压到很薄），
 * 窄屏再收紧到 24 / 22dp；[iconSize] 同步缩小（16 / 14 / 14）。
 * 这样「左下常驻组合 + 页码 + 这条 dock」在 360dp 上也能挤进一行，不必退回两行。
 *
 * **摆出来的每一个钮都必须有真事可做**（用户红线：零容忍假按钮）：
 * - `HD` —— 在 large 档与 `file_url` 原图档之间换档（逐张记忆，见调用点）。
 *   **视频条目不摆这一钮**：实测站方对视频没有更小的转码档，
 *   `large_file_url` 就是原片，"切高清"对它是假开关。
 * - `下载` —— **点 = 普通下载**：原样存下来（[com.venera.compose.gallery.data.GallerySaver]），
 *   本机已有且文件还在就交回旧落点；**长按 = 重新下载**：走 `force = true`，连下两道
 *   "本机已下过"的判据（队列的 COMPLETED 复用与存图台账的命中）都不看，原档必重新取一遍。
 *   进行中把图标换成波浪环并吃掉点击（点按与长按都不响应），避免出现"点了没反应"的那一下。
 *   与「复制链接」「连播」一样用 Box + combinedClickable。
 * - `信息` —— 拉起 [GalleryInfoSheet]（顶栏没了，"在站点打开"也搬进那里）。
 *   撤整格 = 右边那几枚各往左挪半枚（≈25dp），这正是批 F 第 8 条当年"视频不摆 HD 但要留空位"
 *   要防的事。这里仍然撤整格而不是留空位：那条判据的前提是**同一屏会在两种形状之间翻**
 *   （图片 ↔ 视频，手按记忆伸出去落进空档），而页轴那一屏翻的是同一作的几页，全是图、
 *   形状恒定，没有"翻一页就少一枚"的那一下。
 * - `复制链接` —— 把 `post.pageUrl`（**本站帖子地址**，`site.pageUrlPrefix + id`，
 *   即 `https://yande.re/post/show/N`）原样放进剪贴板。
 *   ⚠️ **不是 `post.source`**：那是画师自己的出处（多半是 pixiv / twitter 那一条），
 *   面板「来源链接」的**第一行**摆的就是它。用户要的是"这张图在 yande.re 上的地址"，
 *   也就是那一块的**第二行**（`本站地址`）—— 两者别混（`GalleryPostParsingTest` 也钉着这条）。
 *   复制一条地址是"边看图边要走"的动作，为它开一层半模态再找那一行是三道手，所以搬到了底栏。
 *   **`pageUrl` 为空时整格不摆**：点了没东西可复制的钮就是假钮。
 *   代价写明：那种条目上**分享也跟着没有**（它俩共用这一格）。
 *   形状照抄连播那颗的 Box + combinedClickable。
 *   长按那一格：系统分享面板（原档 + 单页地址），与墙上的长按同一份实现。
 *   进行中同样把图标换成波浪环并吃掉点击 —— 视频 16~26 MB 那几秒里，
 *   一个没有任何反馈的钮就是"点了没反应"。
 * - `▶ / ⏸` —— 自动连播的开关（**点**），与这一屏的速度（**长按**展开一条滑条）。
 *   开启时染主色（与 HD 同一约定）。这一颗改的是**本次浏览**的速度，
 *   退出大图页就回到「设置 → 画廊 → 大图页 → 自动连播间隔」那一条的默认值 ——
 *   判据在 `GalleryAutoPlay`：到底停、信息面板开着不走、放大态不走、**视频页不走**
 *   （所以停在视频上时这颗不会自己起播，这是刻意的，不是漏了）。
 *   滑条本身不在这条行内（见 [GalleryAutoPlaySpeedPanel]）：它画在底栏上方，
 *   展开时不会把这一行的宽度顶出去。
 *
 * 三枚可长按的钮（下载 / 复制链接 / 连播）右上角都落一枚 [VeneraLongPressHint] ——
 * 手指按压的**符号**，不是"长按"两个字：48dp 一格放不下文字，文字还会被裁成"长…"。
 * 记号不占布局、不吃点击，无障碍描述仍由主图标那句"点做什么、长按做什么"负责。
 * 下载/分享进行中那一格的长按被吃掉时，记号也跟着收起来，不留假提示。
 */
@Composable
fun GalleryViewerToolbar(
    post: GalleryPost,
    preferHd: Boolean,
    saving: Boolean,
    sharing: Boolean,
    autoPlaySec: Int,
    onToggleAutoPlay: () -> Unit,
    onAutoPlaySecChange: (Int) -> Unit,
    onToggleHd: () -> Unit,
    /** 点「下载」：普通下载（本机已有且文件还在就复用旧落点）。 */
    onDownload: () -> Unit,
    /** 长按「下载」：强制重新下载（不看本机是否已下过，直接重新取原档）。 */
    onRedownload: () -> Unit,
    /** 摆不摆「信息」那一枚。**必填**而不是默认 true：调用点要说清这一屏的信息有没有第二条路（见文件头注）。 */
    showInfo: Boolean,
    onInfo: () -> Unit,
    /** 摆不摆「复制链接」那一枚。**必填**：`pageUrl` 为空时它必须整格不摆（见文件头注）。 */
    showCopyLink: Boolean,
    /** 点「复制链接」：把 `post.pageUrl`（本站帖子地址）原样放进剪贴板（toast 与剪贴板归调用点）。 */
    onCopyLink: () -> Unit,
    /** 长按「复制链接」：系统分享面板（原档 + 单页地址）。 */
    onShare: () -> Unit,
    /** 单枚按钮边长：宿主按可用宽度挑档（见 [GalleryPostScreen] 底栏那一块）。 */
    buttonSize: Dp = VeneraIconButtonTouchSize,
    /** 图标边长，随按钮一起收紧；与左下常驻组合同一档，整行视觉重量一致。 */
    iconSize: Dp = 24.dp,
    /** 连播速度面板是否展开；状态由宿主持有（面板画在底栏上方，不占这一行的宽度）。 */
    speedOpen: Boolean = false,
    onSpeedOpenChange: (Boolean) -> Unit = {},
) {
    val tokens = VeneraTokens
    val tight = buttonSize < 40.dp
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(tokens.shape.extraLarge))
            .background(tokens.color.surface)
            .padding(
                horizontal = if (tight) tokens.spacing.space1 else tokens.spacing.space2,
                vertical = tokens.spacing.badgeVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.space1),
    ) {
        if (!post.isVideo) {
            GalleryDockIconButton(size = buttonSize, onClick = onToggleHd) {
                Icon(
                    imageVector = Icons.Outlined.HighQuality,
                    contentDescription = if (preferHd) "切回清晰档" else "看原图档",
                    // 用主色当"已开启"的唯一信号：图标本身没有开关形态，
                    // 不染色就分不清这钮现在是开还是关（那就是个假开关）。
                    tint = if (preferHd) tokens.color.primary else tokens.color.textPrimary,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
        // ── 下载：点 = 普通下载，长按 = 重新下载（force，不看本机是否已下过）──
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(CircleShape)
                .combinedClickable(
                    // 下载进行中吃掉点击：再点一次只会重入，长按也一样。
                    enabled = !saving,
                    onClick = onDownload,
                    onLongClick = onRedownload,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (saving) {
                CircularWavyProgressIndicator(
                    modifier = Modifier.size(tokens.spacing.loaderInline),
                    color = tokens.color.primary,
                    trackColor = tokens.color.surfaceVariant,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = "原样存进相册（长按重新下载）",
                    tint = tokens.color.textPrimary,
                    modifier = Modifier.size(iconSize),
                )
            }
            // 转圈时长按也被吃掉，就不摆那个"还有一层手势"的记号 —— 不留假提示。
            if (!saving) VeneraLongPressHint(Icons.Outlined.Refresh)
        }
        if (showInfo) {
            GalleryDockIconButton(size = buttonSize, onClick = onInfo) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "关于这张图",
                    tint = tokens.color.textPrimary,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
        // ── 复制链接：点 = 复制 `post.pageUrl`（本站帖子地址），长按 = 系统分享 ──
        if (showCopyLink) {
            Box(
                modifier = Modifier
                    .size(buttonSize)
                    .clip(CircleShape)
                    .combinedClickable(
                        // 分享进行中吃掉点击：原档要先落一次盘，那几秒里再点一次只会重入。
                        enabled = !sharing,
                        onClick = onCopyLink,
                        onLongClick = onShare,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (sharing) {
                    // 与「下载」同一形态：原档要先下再落盘，那几秒必须有个在做事的读数。
                    CircularWavyProgressIndicator(
                        modifier = Modifier.size(tokens.spacing.loaderInline),
                        color = tokens.color.primary,
                        trackColor = tokens.color.surfaceVariant,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制本站链接（长按分享原图）",
                        tint = tokens.color.textPrimary,
                        modifier = Modifier.size(iconSize),
                    )
                }
                // 分享进行中这一格的长按也被吃掉，记号跟着收起来。
                if (!sharing) VeneraLongPressHint(Icons.Outlined.Share)
            }
        }
        // ── 自动连播：点 = 开/关，长按 = 展开上方那条速度 ──
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(CircleShape)
                .combinedClickable(
                    onClick = onToggleAutoPlay,
                    onLongClick = { onSpeedOpenChange(!speedOpen) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (autoPlaySec > 0) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                contentDescription = if (autoPlaySec > 0) "停止连播（长按可调速度）" else "开始连播（长按可调速度）",
                // 与 HD 那颗同一条约定：图标自己没有开关形态，不染色就读不出现在是开还是关。
                tint = if (autoPlaySec > 0) tokens.color.primary else tokens.color.textPrimary,
                modifier = Modifier.size(iconSize),
            )
            VeneraLongPressHint(Icons.Outlined.Speed)
        }
    }
}

/** dock 里一枚纯点按的钮（HD / 信息）；与可长按那几枚同一尺寸、同一圆底裁切。 */
@Composable
private fun GalleryDockIconButton(
    size: Dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * 连播速度面板（长按连播钮展开）—— 画在底栏**上方**，不占那一行的宽度。
 * 早先它在这条 dock 自己的 Column 里；底栏与左下常驻行并成一行之后，
 * 一条 160dp 滑条会把整行顶出屏外，所以挪到宿主的上方行，左右不再互相挤。
 */
@Composable
internal fun GalleryAutoPlaySpeedPanel(
    autoPlaySec: Int,
    onAutoPlaySecChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = VeneraTokens
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(tokens.shape.extraLarge))
            .background(tokens.color.surface)
            .padding(horizontal = tokens.spacing.space4, vertical = tokens.spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("连播", fontSize = tokens.type.caption, color = tokens.color.textSecondary)
        VeneraSlider(
            value = autoPlaySec.toFloat().coerceIn(AUTOPLAY_MIN_SEC.toFloat(), AUTOPLAY_MAX_SEC.toFloat()),
            onValueChange = { onAutoPlaySecChange(it.roundToInt().coerceIn(AUTOPLAY_MIN_SEC, AUTOPLAY_MAX_SEC)) },
            valueRange = AUTOPLAY_MIN_SEC.toFloat()..AUTOPLAY_MAX_SEC.toFloat(),
            steps = AUTOPLAY_MAX_SEC - AUTOPLAY_MIN_SEC - 1,
            modifier = Modifier
                .width(160.dp)
                .padding(horizontal = tokens.spacing.space3),
        )
        Text("${autoPlaySec} 秒", fontSize = tokens.type.caption, color = tokens.color.textPrimary)
    }
}

/**
 * 连播速度的上下界（秒）。地板 1 秒：再快就不是"看图"而是放幻灯片；
 * 上限 15 秒比设置页那条（0~30，0=关）窄 —— 底栏这颗是"看着看着顺手调快调慢"，
 * 不是拿它当"每半分钟翻一张"的定时器，那种需求归设置页。
 */
private const val AUTOPLAY_MIN_SEC = 1
private const val AUTOPLAY_MAX_SEC = 15

/**
 * 连播那条**进度线** —— "还有多久翻到下一张"在屏上唯一的说法。
 *
 * ## 为什么是一条线，不是一个秒数
 * 连播开着的时候人正在看图，屏上不该多一个需要读的数字；线长本身就是读数。
 * 走到头 = 翻页，线从 0 重新长。
 *
 * ## 它与连播判据是**同一条**判据
 * 线出现的含义是"这一张会自动翻走"，所以摆不摆跟 [GalleryAutoPlay.shouldAdvance] 完全一致：
 * 视频页 / 放大中 / 弹层开着时**根本不摆** —— 那时不会翻，摆一条线就是在说假话。
 *
 * ## 为什么收 lambda 而不是 Float
 * 它每帧都变。当数值参数传进来会让整页每帧重走一遍组合；收函数则只有这一块重绘
 * （与 [GalleryPostScreen] 里 `fly.value` / `handoff.value` 同一条口径）。
 *
 * ## 位置
 * 贴底、落在手势条之上（`navigationBarsPadding`），左右取与底栏同一档 `screenHorizontal` 缩进。
 * 它属于**内容层**：不跟 chrome 一起显隐（chrome 藏起来看图时，它正是最该在的那一条）。
 * 底栏那条 pill 靠左、线贴底，两者在同一屏上不会叠。
 */
@Composable
internal fun GalleryAutoPlayProgressLine(
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val tokens = VeneraTokens
    // ⚠️ `tokens.shape.*` 是**圆角半径**（Dp），不是 Shape —— `clip()` 要的是 Shape，得自己包一层。
    // 它同时是 @Composable getter（绘制期读不到），所以和颜色、厚度一起在组合期取到局部再进 lambda。
    val shape = RoundedCornerShape(tokens.shape.small)
    val color = tokens.color.primary
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(tokens.spacing.autoPlayProgressThickness)
            .clip(shape)
            .drawBehind {
                val p = progress().coerceIn(0f, 1f)
                // 0 时不画：刚翻到新页那一刻是一条空线，不该先闪一个点。
                if (p <= 0f) return@drawBehind
                drawRect(color = color, size = Size(size.width * p, size.height))
            },
    )
}
