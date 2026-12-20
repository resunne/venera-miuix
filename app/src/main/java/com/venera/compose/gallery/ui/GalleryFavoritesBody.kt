package com.venera.compose.gallery.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.venera.compose.components.venera.VeneraDialog
import com.venera.compose.components.VeneraEmptyView
import com.venera.compose.components.rememberImageWallColumnCount
import com.venera.compose.components.selection.MultiSelectBarAction
import com.venera.compose.components.selection.VeneraMultiSelectBar
import com.venera.compose.components.selection.rememberMultiSelectState
import com.venera.compose.gallery.data.GalleryImageLoader
import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.gallery.data.toPost
import com.venera.compose.gallery.data.GalleryPorts
import com.venera.compose.sync.BackupTransfers
import com.venera.compose.ui.tokens.VeneraTokens
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import com.venera.compose.ui.tokens.LocalBottomBarClearance
import java.util.concurrent.atomic.AtomicInteger

/**
 * 画廊收藏面板 —— 「收藏 → 图片收藏 → 画廊收藏」那一档。
 *
 * ## 为什么复用日榜那面墙，而不是另写一张卡
 *
 * 卡片外观、比例夹取（0.4~2.5）、"点开时截下这一帧"的滑入垫图、来源/视频角标 ——
 * 这几条口径一旦分叉，同一张图在画廊和收藏里会长得不一样，或在收藏里点开时
 * 进场没有垫图（黑一下）。所以这里直接用 [GalleryCardsGrid] + [buildGalleryWall]：
 * **连"哪张要打码、哪张按屏蔽规则收起"也是同一把判据**（见 [buildGalleryWall] 的注释），
 * 否则会出现"墙上被挡、收藏里全裸"这条最不该有的分叉。
 *
 * ## 与本地漫画那面墙的区别（不是遗漏）
 *
 * - **不做多选搬运**：本地漫画那边有收藏夹、有移动/复制/导出，画廊这批是单层平铺；
 *   多选条上只摆这个面板自己有的真动作 —— 下载、复制链接与移除。
 * - **不做比例回填**：两站的 JSON 直接带中间档宽高，摆放前就知道高度（见卡片注释）。
 * - **没有加载态**：收藏档是本地文件，[GalleryFavoritesStore] 在构造时同步读完，
 *   第一帧就有内容。摆一个转圈只会是"假装在加载"。
 *
 * ## 多选条的「下载」
 *
 * 点 = 普通下载（本机已有就直接交回旧落点，不重复下）；长按 = **重新下载**，
 * 走 `force = true` 把下载队列的 COMPLETED 复用与存图台账的命中两道闸一起让开，
 * 原图必重新取一遍。钮角上的循环箭头就是这一层手势的可见标识（符号比文字省地方，
 * 也与全应用「重新下载」用的同一枚图标）。
 * 收藏档里存的是作品级 `GalleryPost`（含原图地址），所以这一条不需要联网补详情就能入队。
 *
 * ## 移除的入口
 *
 * 长按卡片 → 确认弹层。**刻意不**在每张卡上挂一颗"取消收藏"的心：这一屏里每一张都已经
 * 是收藏，那个心不是开关而是删除钮，摆在卡上既抢画面又容易被误触。要取消收藏还有一条
 * 更自然的路：点开这张图，在底栏那颗心上再点一下。
 *
 * ## 单独导出 / 导入
 *
 * 计数行那三枚：导入、导出、清空。导出写的是全量归档里 `gallery_favorites.json` 那一栏的
 * 原样 JSON，因此两份格式可以互通；导入**合并 + 按 uid 去重**，本机已有的连收藏时刻都不动。
 * 多页作品在收藏里是一条作品（uid 不含页位），所以不会因导入多出几张卡。
 * 这一行在空态与「全被挡下」时也保留：导入/导出不是多选态才有的动作，更不该在收藏为空时消失。
 */
@Composable
fun GalleryFavoritesBody(
    modifier: Modifier = Modifier,
    /** 顶栏让位。宿主把它交给上面那行二级分段器，所以内容这一层默认 0 —— 两处都给就空一大截。 */
    topPadding: Dp = 0.dp,
    scrollConnection: NestedScrollConnection? = null,
    backdrop: LayerBackdrop? = null,
    onOpenPost: (GalleryPost) -> Unit,
    onScrollStateChange: (canScrollUp: Boolean, hasScrolled: Boolean, scrollToTop: () -> Unit) -> Unit =
        { _, _, _ -> },
) {
    val tokens = VeneraTokens
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { GalleryPorts.of(context).favorites }
    val favorites by store.favorites.collectAsState()
    val guard = remember { GalleryPorts.of(context).contentGuard }
    val maskMode by guard.nsfwMaskMode.collectAsState()
    // 收藏那一面墙也走**同一把** AI 屏蔽判据（批次 C2）：不同墙各判一次，
    // 就会出"日榜上被 AI 挡掉的那张，在收藏里全裸"这种最难解释的分叉。
    val blockAi by GalleryPorts.of(context).prefs.galleryBlockAi.collectAsState()
    val imageLoader = remember { GalleryImageLoader.get(context) }
    val gridState = rememberLazyStaggeredGridState()
    // 与画廊墙同一把自适应列数（每列预算 200dp、手机档恒 2 列），理由见 GalleryScreen 那一处。
    // 这里原来是 `if (wide) 3 else 2` 写死两档 —— 侧栏落地后宽窗仍只排 3 列，一格近 480dp。
    val columnCount = rememberImageWallColumnCount()

    /**
     * 多选状态机：与本地收藏、图片收藏、网络收藏**同一份**（见 `components/selection/`）。
     * 键取 `uid`（带站键）—— 两站的 id 各自编号，同 id 是两张不同的图，只用 id 会串。
     */
    val multi = rememberMultiSelectState<String>()
    /** 待确认的批量移除；false = 弹层未开。 */
    var removeConfirm by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf(false) }

    // 单类别导出/导入。走系统文件选择器，不碰存储权限；两条链都收口在 BackupTransfers，
    // 这里只负责把结果说成人话。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            BackupTransfers.exportGalleryFavoritesTo(context, uri)
                .onSuccess { count ->
                    Toast.makeText(context, "已导出 $count 条画廊收藏", Toast.LENGTH_SHORT).show()
                }
                .onFailure { e ->
                    android.util.Log.w("VeneraDebug", "gallery favorites export failed", e)
                    Toast.makeText(
                        context,
                        "导出没成功 🥲 ${e.message ?: "换个位置再试一次"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            BackupTransfers.importGalleryFavoritesFrom(context, uri)
                .onSuccess { result ->
                    val message = when {
                        result.added == 0 && result.skipped == 0 -> "这个文件里没有可导入的画廊收藏"
                        result.added == 0 -> "没有新收藏，${result.skipped} 条重复或无效已跳过"
                        result.skipped > 0 -> "已合并 ${result.added} 条，跳过 ${result.skipped} 条（重复或无效）"
                        else -> "已合并 ${result.added} 条画廊收藏"
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
                .onFailure { e ->
                    android.util.Log.w("VeneraDebug", "gallery favorites import failed", e)
                    Toast.makeText(context, "导入没成功 🥲 确认选的是导出的收藏文件", Toast.LENGTH_LONG).show()
                }
        }
    }

    // 系统返回先退多选，不要把整个收藏 tab 弹掉。
    BackHandler(enabled = multi.active) { multi.exit() }

    // 档坏了之类的说明只说一次（读走即清）。
    LaunchedEffect(Unit) {
        store.consumeNotice()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    // 存档 → 卡片墙。三个输入都进 key：收藏变了要重排，用户在设置里改了「成人内容处理」或
    // 画廊那把 AI 屏蔽开关，回到这一屏都必须立刻跟着变（键里少一个就是"改了要重进才生效"的假开关）。
    val wall = remember(favorites, maskMode, blockAi) {
        val posts = favorites.mapNotNull { fav -> fav.site?.let { fav.toPost(it) } }
        buildGalleryWall(posts, maskMode, blockAi = blockAi) { post ->
            guard.blockedGalleryRule(author = post.author, tags = post.tagList)?.pattern
        }
    }
    // 墙上这一批的 uid 顺序，区间选要用它。
    val wallUids = remember(wall) { wall.cards.map { it.post.uid } }

    /**
     * 多选条「下载」那一枚的执行体；[force] = true 即长按的「重新下载」。
     *
     * 选中项按墙上的顺序入队，uid 天然唯一，不需要再去重。
     * 收藏档里的 `GalleryPost` 带着原图地址（`toPost` 逐字段还原），所以这一条不必联网补详情。
     *
     * 一批的成败汇成一条吐司：逐张弹会把屏上糊一层相同的字；只弹"已提交"又不说哪张失败。
     * 计数都在主线程上改，用 [AtomicInteger] 只为防住某个端口实现同步回调时提前弹最后那条。
     */
    fun downloadSelected(force: Boolean) {
        val targets = wall.cards
            .asSequence()
            .map { it.post }
            .filter { multi.contains(it.uid) }
            .toList()
        if (targets.isEmpty()) return
        val queue = GalleryPorts.of(context).downloads
        if (queue == null) {
            Toast.makeText(context, "这个构建没有下载通道", Toast.LENGTH_SHORT).show()
            return
        }

        var succeeded = 0
        var failed = 0
        var firstError: String? = null
        val pending = AtomicInteger(targets.size)
        fun settle() {
            if (pending.decrementAndGet() != 0) return
            val reason = firstError ?: "未知原因"
            val message = when {
                failed == 0 -> if (force) "已重新下载 $succeeded 张" else "已下载 $succeeded 张"
                succeeded == 0 -> "下载没成功：$reason"
                else -> "下载完成 $succeeded 张，$failed 张没成功：$reason"
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }

        targets.forEach { post ->
            val submitted = runCatching {
                queue.enqueue(post = post, force = force) { outcome ->
                    outcome.fold(
                        onSuccess = { succeeded++ },
                        onFailure = { e ->
                            failed++
                            if (firstError == null) {
                                firstError = e.message?.take(120)?.takeIf { it.isNotBlank() } ?: "未知原因"
                            }
                        },
                    )
                    settle()
                }
            }
            if (submitted.isFailure) {
                failed++
                if (firstError == null) {
                    firstError = submitted.exceptionOrNull()?.message?.take(120)?.takeIf { it.isNotBlank() }
                        ?: "未知原因"
                }
                settle()
            }
        }
    }

    LaunchedEffect(gridState) {
        snapshotFlow {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0
        }.collect { hasScrolled ->
            onScrollStateChange(gridState.canScrollBackward, hasScrolled) {
                scope.launch { gridState.animateScrollToItem(0) }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when {
            // 空态与「全被挡下」也保留计数行：导入/导出不能只在墙上有卡时才出现。
            // 新机、清空之后正是最需要「导入」的时候，把入口跟着空态一起藏掉等于没有恢复的路。
            favorites.isEmpty() || wall.cards.isEmpty() -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = tokens.spacing.screenHorizontal,
                        end = tokens.spacing.screenHorizontal,
                        top = topPadding,
                    ),
            ) {
                FavoritesCountRow(
                    count = favorites.size,
                    hiddenCount = wall.hiddenByRating + wall.blockedCount,
                    onClear = { clearConfirm = true },
                    onExport = {
                        exportLauncher.launch(BackupTransfers.suggestedGalleryFavoritesFileName())
                    },
                    onImport = {
                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    if (favorites.isEmpty()) {
                        VeneraEmptyView(
                            title = "还没有收藏的画廊图片",
                            message = "在画廊里点开一张图，底栏那颗心点一下就会收到这里；已有导出的收藏文件也可以从上面导入",
                            icon = Icons.Outlined.FavoriteBorder,
                        )
                    } else {
                        // 有收藏、却一张都摆不出来 = 全被「彻底隐藏」或用户规则收起了。
                        // 这里必须**如实说成因**，不能退回上面那个"还没有收藏"的空态 —— 用户明明攒了东西。
                        VeneraEmptyView(
                            title = "收藏里的图都被挡下了",
                            message = buildString {
                                if (wall.hiddenByRating > 0) append(ratingHiddenFragment(wall.hiddenByRating))
                                if (wall.blockedCount > 0) {
                                    if (length > 0) append("，")
                                    append("${wall.blockedCount} 张命中你的屏蔽规则")
                                }
                            },
                            icon = Icons.Outlined.FavoriteBorder,
                        )
                    }
                }
            }

            else -> GalleryCardsGrid(
                cards = wall.cards,
                imageLoader = imageLoader,
                columnCount = columnCount,
                state = gridState,
                contentPadding = PaddingValues(
                    start = tokens.spacing.screenHorizontal,
                    end = tokens.spacing.screenHorizontal,
                    top = topPadding,
                    bottom = LocalBottomBarClearance.current,
                ),
                onOpen = { post ->
                    /*
                     *
                     * 少了它的后果不是"少个功能"，而是一次**静默的降级**：
                     * 大图页按 uid 去认领"与这一条同墙的那批"，认不出就退回单张模式 ——
                     * 而单张模式下 `pages` 要等自己发一笔 `tags=id:N` 才落地，于是
                     * ① 左右翻页没了；② 去程那个落点（画面框的矩形）在预算内等不到 →
                     * 一律退回"整页抬上来" —— 用户看到的就是"收藏页点图没有飞入"。
                     * 返回程不受影响（它查的是**当前这张**的 uid，与墙无关），
                     * 所以症状恰好是"去程没有、返回有"这个最难解释的样子。
                     *
                     * 交的是 `wall.cards`（已过屏蔽/分级判据的那批）而不是 `favorites`：
                     * 左右翻必须与用户刚才看到的顺序一致，把被挡掉的算进去会出现"翻到一张从没见过的图"。
                     */
                    GalleryViewerQueue.set(wall.cards.map { it.post })
                    onOpenPost(post)
                },
                onLongPress = { post ->
                    // 长按：不在多选态 = 进入多选并选中这一张；已在多选态 = 区间反选。
                    // 区间用的是 **wall.cards**（已过屏蔽/分级判据的那批）的 uid 顺序 ——
                    // 拿 favorites 的顺序会出现"长按一下，选中了一堆屏上根本没有的图"。
                    if (multi.active) multi.toggleRange(post.uid, wallUids) else multi.enter(post.uid)
                },
                selection = if (multi.active) {
                    { post: GalleryPost -> multi.contains(post.uid) }
                } else {
                    null
                },
                onToggleSelect = { post -> multi.toggle(post.uid) },
                modifier = Modifier
                    .then(if (scrollConnection != null) Modifier.nestedScroll(scrollConnection) else Modifier)
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
                header = {
                    FavoritesCountRow(
                        count = favorites.size,
                        hiddenCount = wall.hiddenByRating + wall.blockedCount,
                        onClear = { clearConfirm = true },
                        onExport = {
                            exportLauncher.launch(BackupTransfers.suggestedGalleryFavoritesFileName())
                        },
                        onImport = {
                            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                    )
                },
            )
        }
        if (multi.active) {
            // 浮层工具条，与「图片收藏 → 漫藏插图」那条同款同位置（同一个 Box 的底边）。
            VeneraMultiSelectBar(
                selectedCount = multi.count,
                allSelected = wallUids.isNotEmpty() && multi.count == wallUids.size,
                onExit = { multi.exit() },
                onSelectAll = { multi.selectAll(wallUids) },
                onInvert = { multi.invert(wallUids) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = tokens.spacing.screenHorizontal,
                        end = tokens.spacing.screenHorizontal,
                        bottom = tokens.spacing.space8 + LocalBottomBarClearance.current,
                    ),
            ) {
                MultiSelectBarAction(
                    icon = Icons.Outlined.Download,
                    label = "下载",
                    // 角上的循环箭头由 MultiSelectBarAction 画：有第二层手势就必须看得见。
                    // 点 = 普通下载（已有就跳过）；长按 = force，连下两道"已下过"的判据都不看。
                    onClick = { downloadSelected(force = false) },
                    onLongClick = { downloadSelected(force = true) },
                    longPressIcon = Icons.Outlined.Refresh,
                    longPressIconDescription = "长按重新下载",
                )
                MultiSelectBarAction(
                    icon = Icons.Outlined.Link,
                    label = "复制链接",
                    onClick = {
                        // 按墙上的顺序逐行交出去；取的是 pageUrl（本站单页地址），
                        // 不是 source（画师出处）—— 与大图页那颗「复制链接」同一口径。
                        val links = wall.cards
                            .asSequence()
                            .map { it.post }
                            .filter { multi.contains(it.uid) }
                            .map { it.pageUrl }
                            .joinToString("\n")
                        // 复制不是破坏性动作：退出多选留给用户自己的关闭钮，
                        // 这样复制完还能接着改选、移除。
                        if (links.isNotEmpty()) copyToClipboard(context, "链接", links)
                    },
                )
                MultiSelectBarAction(
                    icon = Icons.Outlined.Delete,
                    label = "移除",
                    destructive = true,
                    onClick = { removeConfirm = true },
                )
            }
        }
    }

    if (removeConfirm) {
        val doomed = multi.selected.toList()
        VeneraDialog(
            show = true,
            onDismissRequest = { removeConfirm = false },
            title = "从画廊收藏移除？",
            content = {
                Text(
                    "${doomed.size} 张会从收藏里移除，图片本身不受影响。",
                    fontSize = tokens.type.body,
                )
            },
            confirmText = "移除",
            confirmDestructive = true,
            onConfirm = {
                removeConfirm = false
                multi.exit()
                // 不弹"已移除"提示：卡片当场从墙上消失，本身就是最清楚的反馈。
                scope.launch { store.removeAll(doomed) }
            },
            dismissText = "取消",
            onDismiss = { removeConfirm = false },
        )
    }

    if (clearConfirm) {
        VeneraDialog(
            show = true,
            onDismissRequest = { clearConfirm = false },
            title = "清空画廊收藏？",
            content = {
                Text(
                    "${favorites.size} 张会从收藏里全部移除，图片本身不受影响。",
                    fontSize = tokens.type.body,
                )
            },
            confirmText = "清空",
            confirmDestructive = true,
            onConfirm = {
                clearConfirm = false
                scope.launch { store.clear() }
            },
            dismissText = "取消",
            onDismiss = { clearConfirm = false },
        )
    }
}

/**
 * 列表头顶那一行：**共有多少张**（以及被挡下多少）+ 导入 / 导出 / 清空。
 *
 * 报出"被挡下多少"不是装饰：收藏是用户自己攒的东西，回来一看少了十几张却没有任何说明，
 * 只会让人以为收藏丢了。数字来自 [buildGalleryWall] 的两个成因统计。
 *
 * 这一行**不是多选态专属**：非多选时也在（有墙时作为网格首项、空态/全被挡下时挂在空态上方）。
 * 没有收藏时导出/清空置灰，导入保持可用 —— 空收藏正是最需要导入的时候。
 *
 * 三枚按钮都做成同一种小胶囊：导入/导出是普通动作走主色，清空沿用原来的中性色 ——
 * 它仍旧是这里唯一的破坏性动作。
 */
@Composable
private fun FavoritesCountRow(
    count: Int,
    hiddenCount: Int,
    onClear: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    val tokens = VeneraTokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = tokens.spacing.space3, bottom = tokens.spacing.space5),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (hiddenCount > 0) "共 $count 张 · 已挡下 $hiddenCount 张" else "共 $count 张",
            fontSize = tokens.type.caption,
            color = tokens.color.textSecondary,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(modifier = Modifier.width(tokens.spacing.space2))
        Row(horizontalArrangement = Arrangement.spacedBy(tokens.spacing.space2)) {
            CountRowAction(label = "导入", destructive = false, onClick = onImport)
            // 没有收藏时导出/清空没有意义：留着按钮但置灰，不藏起来 ——
            // 三枚按钮的位置恒定，用户不用在两个状态之间重新找。
            CountRowAction(
                label = "导出",
                destructive = false,
                enabled = count > 0,
                onClick = onExport,
            )
            CountRowAction(
                label = "清空",
                destructive = true,
                enabled = count > 0,
                onClick = onClear,
            )
        }
    }
}

/** 计数行上的一枚小胶囊。清空用中性色，与 full backup 里那颗破坏性动作的口径一致。 */
@Composable
private fun CountRowAction(
    label: String,
    destructive: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val tokens = VeneraTokens
    Surface(
        shape = RoundedCornerShape(tokens.shape.large),
        color = tokens.color.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.5f),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = tokens.type.caption,
            color = when {
                !enabled -> tokens.color.textDisabled
                destructive -> tokens.color.textSecondary
                else -> tokens.color.primary
            },
            modifier = Modifier.padding(
                horizontal = tokens.spacing.chipHorizontalPadding,
                vertical = tokens.spacing.chipVerticalPadding,
            ),
        )
    }
}
