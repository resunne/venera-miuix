package com.venera.compose.gallery.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.venera.compose.components.venera.VeneraIconButton
import com.venera.compose.components.venera.VeneraIconButtonTouchSize
import com.venera.compose.components.venera.VeneraSlider
import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.ui.tokens.VeneraTokens
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text

/**
 * 把 HD / 下载 / 复制链接（长按 = 分享）/ 信息 全收进一个悬浮栏）。
 * 之前"pill + 右边独立 FAB"那两截的排法作废 —— 现在只有一截，图才是页面上唯一的主角。
 *
 * **摆出来的每一个钮都必须有真事可做**（用户红线：零容忍假按钮）：
 * - `♥` —— **点 = 收藏并下载**（未收藏时先收藏再入下载队列；已收藏时只取消收藏、不下载），
 *   **长按 = 只切换收藏**（不下载）。收藏读写 [com.venera.compose.gallery.data.GalleryFavoritesStore]，
 *   实心 + [VeneraTokens] 的 `actionFavorite` 色 = 已收藏。**不是**"点了弹个提示"：
 *   它与「收藏 → 图片收藏 → 画廊收藏」那一档读的是同一份存档，当场就能对上。
 *   因为要吃长按，这里和「复制链接」「连播」一样用 Box + combinedClickable
 *   （`VeneraIconButton` 不吃 `onLongClick`），触控尺寸仍是 `VeneraIconButtonTouchSize`。
 * - `HD` —— 在 large 档与 `file_url` 原图档之间换档（逐张记忆，见调用点）。
 *   **视频条目不摆这一钮**：实测站方对视频没有更小的转码档，
 *   `large_file_url` 就是原片，"切高清"对它是假开关。
 * - `下载` —— 原样存下来（[com.venera.compose.gallery.data.GallerySaver]），
 *   进行中把图标换成波浪环并吃掉点击，避免出现"点了没反应"的那一下。
 * - `信息` —— 拉起 [GalleryInfoSheet]（顶栏没了，"在站点打开"也搬进那里）。
 *   撤整格 = 右边那几枚各往左挪半枚（≈25dp），这正是批 F 第 8 条当年"视频不摆 HD 但要留空位"
 *   要防的事。这里仍然撤整格而不是留空位：那条判据的前提是**同一屏会在两种形状之间翻**
 *   （图片 ↔ 视频，手按记忆伸出去落进空档），而页轴那一屏翻的是同一作的几页，全是图、
 *   形状恒定，没有"翻一页就少一枚"的那一下。
 *   360dp 上量过的算术：可用内宽 = 360 − 2×`screenHorizontal`(12) − 2×`space2`(4) = **328dp**，
 *   加回水彩那时有 **7** 个 48dp 槽（♥/HD/下载/笔刷/信息/分享/连播）+ 6 条 `space1`(2) 间距
 *   = **348dp ⇒ 超出 20dp**，不是"挤"而是排不下、最后一枚被圆角裁掉；撤掉一格后
 *   6×48 + 5×2 = **298dp，余 30dp**。判据与理由见 `gallery/domain/GalleryWatercolorEntry.kt`。
 * - `分享` —— 系统分享面板，交出去的是**原档字节**（图或视频，与「下载」同档），
 *   外加一条单页地址。原档要先落一次盘，所以它与「下载」同一形态：
 *   进行中把图标换成波浪环并吃掉点击 —— 视频 16~26 MB 那几秒里，
 *   一个没有任何反馈的钮就是"点了没反应"。
 *   **它现在长按在同一格里**（下面那颗「复制链接」的长按）：这一格是"把这张图交出去"，
 *   点 = 复制本站地址（用户要的高频那一下），长按 = 拉起系统分享面板。
 *   为什么不是两格：360dp 上这条 dock 量过只有 6 个 48dp 槽的余量（算术见上），
 *   加第 7 格就是 348dp ⇒ 超出 20dp，最后一枚被圆角裁掉。分享与复制是同一类语义，
 *   合到一格才腾得出来；长按这一套本仓已经用过（连播那颗：点开/关、长按调速度）。
 * - `复制链接` —— 把 `post.pageUrl`（**本站帖子地址**，`site.pageUrlPrefix + id`，
 *   即 `https://yande.re/post/show/N`）原样放进剪贴板。
 *   ⚠️ **不是 `post.source`**：那是画师自己的出处（多半是 pixiv / twitter 那一条），
 *   面板「来源链接」的**第一行**摆的就是它。用户要的是"这张图在 yande.re 上的地址"，
 *   也就是那一块的**第二行**（`本站地址`）—— 两者别混（`GalleryPostParsingTest` 也钉着这条）。
 *   复制一条地址是"边看图边要走"的动作，为它开一层半模态再找那一行是三道手，所以搬到了底栏。
 *   **`pageUrl` 为空时整格不摆**：点了没东西可复制的钮就是假钮。
 *   代价写明：那种条目上**分享也跟着没有**（它俩共用这一格）。
 *   形状照抄连播那颗的 Box + combinedClickable —— `VeneraIconButton` 不吃 `onLongClick`。
 * - `▶ / ⏸` —— 自动连播的开关（**点**），与这一屏的速度（**长按**展开一条滑条）。
 *   开启时染主色（与 HD 同一约定）。这一颗改的是**本次浏览**的速度，
 *   退出大图页就回到「设置 → 画廊 → 大图页 → 自动连播间隔」那一条的默认值 ——
 *   判据在 `GalleryAutoPlay`：到底停、信息面板开着不走、放大态不走、**视频页不走**
 *   （所以停在视频上时这颗不会自己起播，这是刻意的，不是漏了）。
 *
 * 心形**排在最前**：它是这一条里唯一的"状态"钮（其余五枚都是"做一件事"），
 * 单独一格也和内容动作区分开。
 */
@Composable
fun GalleryViewerToolbar(
    post: GalleryPost,
    preferHd: Boolean,
    isFavorite: Boolean,
    saving: Boolean,
    sharing: Boolean,
    autoPlaySec: Int,
    onToggleAutoPlay: () -> Unit,
    onAutoPlaySecChange: (Int) -> Unit,
    /** 点「♥」：未收藏时收藏并下载；已收藏时取消收藏（不下载）。 */
    onFavoriteAndDownload: () -> Unit,
    /** 长按「♥」：只切换收藏，不下载。 */
    onFavoriteOnly: () -> Unit,
    onToggleHd: () -> Unit,
    onDownload: () -> Unit,
    /** 摆不摆「信息」那一枚。**必填**而不是默认 true：调用点要说清这一屏的信息有没有第二条路（见文件头注）。 */
    showInfo: Boolean,
    onInfo: () -> Unit,
    /** 摆不摆「复制链接」那一枚。**必填**：`pageUrl` 为空时它必须整格不摆（见文件头注）。 */
    showCopyLink: Boolean,
    /** 点「复制链接」：把 `post.pageUrl`（本站帖子地址）原样放进剪贴板（toast 与剪贴板归调用点）。 */
    onCopyLink: () -> Unit,
    /** 长按「复制链接」：系统分享面板（原档 + 单页地址）。 */
    onShare: () -> Unit,
) {
    val tokens = VeneraTokens
    // 速度面板的开关只属于这条 dock：它不跨页、不进存档，关掉面板不影响连播本身。
    var speedOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .navigationBarsPadding()
            .padding(
                start = tokens.spacing.screenHorizontal,
                end = tokens.spacing.screenHorizontal,
                bottom = tokens.spacing.space5,
            ),
        horizontalAlignment = Alignment.Start,
    ) {
        // ── 长按播放钮展开的那一条：只在需要时占位，平时这条 dock 还是原来那一截 ──
        AnimatedVisibility(
            visible = speedOpen,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .padding(bottom = tokens.spacing.space2)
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
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(tokens.shape.extraLarge))
                .background(tokens.color.surface)
                .padding(horizontal = tokens.spacing.space2, vertical = tokens.spacing.badgeVerticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.space1),
        ) {
            // ── ♥：点 = 收藏并下载，长按 = 只切换收藏 ──
            // 这颗原本是 `VeneraIconButton`；要吃长按就换成同尺寸的 Box + combinedClickable，
            // 与「复制链接」「连播」同一形状（`VeneraIconButton` 不吃 `onLongClick`）。
            Box(
                modifier = Modifier
                    .size(VeneraIconButtonTouchSize)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onFavoriteAndDownload,
                        onLongClick = onFavoriteOnly,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = if (isFavorite) "取消收藏" else "收藏并下载这张图（长按仅收藏）",
                    // 与 HD 钮同一条口径：图标本身没有开关形态，不染色就分不清现在是开还是关。
                    // 未收藏时走 textPrimary（与其余五枚一致），不摆一个灰掉的"禁用"外观 ——
                    // 它是可点的，灰掉会读成"这里现在不能点"。
                    tint = if (isFavorite) tokens.color.actionFavorite else tokens.color.textPrimary,
                )
            }
            if (!post.isVideo) {
                VeneraIconButton(onClick = onToggleHd) {
                    Icon(
                        imageVector = Icons.Outlined.HighQuality,
                        contentDescription = if (preferHd) "切回清晰档" else "看原图档",
                        // 用主色当"已开启"的唯一信号：图标本身没有开关形态，
                        // 不染色就分不清这钮现在是开还是关（那就是个假开关）。
                        tint = if (preferHd) tokens.color.primary else tokens.color.textPrimary,
                    )
                }
            }
            VeneraIconButton(onClick = onDownload, enabled = !saving) {
                if (saving) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularWavyProgressIndicator(
                            modifier = Modifier.size(tokens.spacing.loaderInline),
                            color = tokens.color.primary,
                            trackColor = tokens.color.surfaceVariant,
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = "原样存进相册",
                        tint = tokens.color.textPrimary,
                    )
                }
            }
            if (showInfo) {
                VeneraIconButton(onClick = onInfo) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = "关于这张图",
                        tint = tokens.color.textPrimary,
                    )
                }
            }
            // ── 复制链接：点 = 复制 `post.pageUrl`（本站帖子地址），长按 = 系统分享 ──
            // 这一格原本是「分享」独占的一枚；两件事同属"把这张图交出去"，合到一格槽数才仍是 6
            // （第 7 格在 360dp 上会溢出，算术见文件头注）。形状照抄下面连播那颗 ——
            // `VeneraIconButton` 不吃 `onLongClick`，同尺寸的 Box + combinedClickable 是仓里已有的做法。
            if (showCopyLink) {
                Box(
                    modifier = Modifier
                        .size(VeneraIconButtonTouchSize)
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
                        )
                    }
                }
            }
            // ── 自动连播：点 = 开/关，长按 = 展开上面那条速度 ──
            // 这颗不用 IconButton：那个不吃 onLongClick。同尺寸的 Box + combinedClickable
            // 是仓库里已有的做法（`components/ComicTileLayout.kt:66` 那颗长按钮同一形）。
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onToggleAutoPlay,
                        onLongClick = { speedOpen = !speedOpen },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (autoPlaySec > 0) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (autoPlaySec > 0) "停止连播（长按可调速度）" else "开始连播（长按可调速度）",
                    // 与 HD 那颗同一条约定：图标自己没有开关形态，不染色就读不出现在是开还是关。
                    tint = if (autoPlaySec > 0) tokens.color.primary else tokens.color.textPrimary,
                )
            }
        }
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
 * 底栏那颗 pill 靠左、线贴底，两者在同一屏上不会叠。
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
