package com.venera.compose.gallery.ui

import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.gallery.data.GallerySite

/**
 * 打开大图时"我是从哪面墙点进来的" —— 大图页据此支持**左右翻页**。
 *
 * 为什么走这种跨 Activity 的静态交接（与 [GalleryFlyIn] 同一路数）：
 * 大图页是独立 Activity（实时 blur-behind + 预测式返回，理由见 `GalleryPostActivity`），
 * 而"同墙的那几张"是内存里的一个列表 —— Intent 里塞不下（`GalleryPost` 不是 Parcelable，
 * 且搜索结果动辄几百条），平台也没有跨 Activity 传对象的通用口子。
 * 所以由**打开方**（[GalleryCardsGrid] 的点击回调）在点击那一刻写进来，大图页读一次。
 *
 * 交接**不做一次性消费**（不像 [GalleryFlyIn] 那张位图要尽早还）：这份列表在旋转、
 * 进程内重建后重新组合时还要用；留在原地比"取走即空"更稳，代价只是几十 KB 的引用。
 *
 * 只放**当前这面墙真正摆出来的那些**（`displayCards`，即已经过屏蔽 / 分级过滤之后的那批）：
 * 左右翻必须与用户刚才看到的顺序一致，把被挡掉的条目也算进来会出现"翻到一张从没见过的图"。
 */
object GalleryViewerQueue {

    private var posts: List<GalleryPost> = emptyList()

    /**
     * 当前这面墙的续页通道。与 [posts] 一样是"打开方在点击那一刻写进来"的交接件；
     * [set] 会把它清成 null —— 新开一面墙（日榜 / 收藏 / 画师页这些不续页的墙）时，
     * 绝不能让上一面瀑布流的续页把手残留下来，否则大图页翻到尾会去叫一面已经不在屏上的墙取数。
     */
    private var more: GalleryViewerLoadMore? = null

    /** 大图页最后一次停下的作品；由来源墙在 ON_RESUME 时取一次并定位。 */
    private var viewedUid: String? = null

    /**
     * 打开一面墙时调（在跳转之前）。顺序即屏上顺序。
     *
     * 顺手把 [PixivWorkWallHandoff] 那一笔清掉：它的语义是
     * **「开了一面新墙 ⇒ 上一笔相关图交棒作废」**。不清的话，「点相关图进去 → 退回 → 再从
     * 画廊墙打开同一条」会读到上一笔，横轴变成一排与眼前那面墙无关的作品。
     */
    fun set(list: List<GalleryPost>) {
        posts = list
        more = null
        viewedUid = null
        PixivWorkWallHandoff.clear()
    }

    /**
     * 给刚写进来的这面墙挂上续页通道（紧跟 [set] 调）。
     *
     * 单独一枚而不是塞进 [set] 的形参：打开方有两类 —— 可续页的瀑布流与不可续页的墙，
     * 后者只调 [set]，[set] 顺手把上一面墙的续页把手清掉，就不会出现"这面墙其实翻到底了
     * 却还在续上一面墙的页"。
     */
    fun attachLoadMore(source: GalleryViewerLoadMore?) {
        more = source
    }

    /** 大图页取这面墙的续页通道；不可续页 / 深链进来时返回 null。 */
    fun loadMoreSource(): GalleryViewerLoadMore? = more

    /** 记录大图当前作品。只记身份，不在这里操作后台那张网格。 */
    fun reportViewedUid(uid: String) {
        viewedUid = uid
    }

    /** 来源墙恢复前台时读取；读走即清，避免下次回到画廊重复跳动。 */
    fun consumeViewedUid(): String? = viewedUid.also { viewedUid = null }

    /**
     * 取"与 [site] # [postId] 同墙的那一组"，供大图页左右翻。
     *
     * 认不出这一条（深链进来、或列表是上一次打开的残留）时返回**空列表**，
     * 由大图页退回单张模式 —— 宁可不给翻页，也不能拿一组不相干的图当邻居。
     */
    fun snapshot(site: GallerySite, postId: Long): List<GalleryPost> {
        val uid = "${site.routeKey}:$postId"
        return if (posts.any { it.uid == uid }) posts else emptyList()
    }
}

/**
 * 把大图当前作品换算成瀑布流的懒列表序号。
 *
 * 首页卡片前面还有 header 与节头，不能直接把卡片下标交给 `scrollToItem`；
 * 搜索墙没有这些前导项，调用方传 0 即可。作品已不在墙上时返回 null。
 */
internal fun viewerReturnItemIndex(
    posts: List<GalleryPost>,
    viewedUid: String,
    leadingItemCount: Int,
): Int? {
    if (leadingItemCount < 0) return null
    val cardIndex = posts.indexOfFirst { it.uid == viewedUid }
    return if (cardIndex < 0) null else leadingItemCount + cardIndex
}
