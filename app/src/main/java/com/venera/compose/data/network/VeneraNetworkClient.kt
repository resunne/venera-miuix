package com.venera.compose.data.network

import android.content.Context
import com.venera.compose.data.platform.NoInteractiveBypassTag
import com.venera.compose.data.prefs.VeneraPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Venera 核心统一网络引擎（支持运行时重建客户端以应用代理配置）。
 *
 * 对比原版 Flutter 的 intercepted_client.dart：
 * - 代理默认走 HTTP 代理（SOCKS 场景极少，未来可补）。
 * - 修改偏好后调用 rebuildClient() 使新请求（包括 Coil 图片）走新配置。
 *
 * DNS-over-HTTPS 从未接线（历史上只留过一个未使用的 import），故不引 okhttp-dnsoverhttps。
 */
class VeneraNetworkClient private constructor(private val context: Context) {

    /**
     * `PersistentCookieJar()`（prefs 全表读 + 每个 host 一次 gson 解析）要 33~42ms、
     * `buildClient()` 装配五个拦截器要 14~24ms，原先这两笔全压在 Application.onCreate
     * 的主线程上；改延迟后由壳层在 IO 线程预热，首图要用时已经备好。
     */
    val cookieJar: PersistentCookieJar by lazy {
        com.venera.compose.StartupTrace.timed("NetClient: PersistentCookieJar()") {
            PersistentCookieJar(context.applicationContext)
        }
    }
    private val prefs: VeneraPreferences by lazy {
        com.venera.compose.StartupTrace.timed("NetClient: VeneraPreferences.getInstance") {
            VeneraPreferences.getInstance(context)
        }
    }

    @Volatile
    private var _okHttpClient: OkHttpClient? = null

    val okHttpClient: OkHttpClient
        get() = _okHttpClient ?: synchronized(this) {
            _okHttpClient ?: com.venera.compose.StartupTrace.timed("NetClient: buildClient()") {
                buildClient()
            }.also { _okHttpClient = it }
        }

    init {
        // UA 策略刻意**不**跟着 client 一起延迟：CloudflareBypassManager 写 host 绑定 UA
        // 那条路不保证先碰过 OkHttpClient，而 UserAgentPolicy 没 init 时它的 prefs 是 null，
        // setCustomUserAgentForHost 就只在内存里记一笔、静默丢掉持久化（cf_clearance 配不上 UA）。
        com.venera.compose.StartupTrace.timed("NetClient: UserAgentPolicy.init") {
            UserAgentPolicy.init(context)
        }
    }

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            // 33 源并发检索场景下，超时必须收紧：过长的 connect timeout 会让
            // 不可达源拖垮整轮搜索（配合 HostCircuitBreaker 快速失败）
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            // OkHttp 默认会为连接失败做路由重试，这里关闭以免死域名被重复消耗
            .retryOnConnectionFailure(false)

        // 响应缓存层：上限走偏好（默认 100MB），改完由 rebuildClient() 生效。
        val cacheDir = java.io.File(context.cacheDir, HTTP_CACHE_DIR_NAME)
        builder.cache(okhttp3.Cache(cacheDir, prefs.httpCacheMaxMb.value * 1024L * 1024L))

        // 代理（支持 HTTP / SOCKS5，后来实装）
        val proxyType = prefs.proxyType.value
        val proxyInUse = proxyType == "HTTP" || proxyType == "SOCKS"
        if (proxyInUse) {
            val host = prefs.proxyHost.value.ifEmpty { "127.0.0.1" }
            val port = prefs.proxyPort.value
            val type = if (proxyType == "SOCKS") Proxy.Type.SOCKS else Proxy.Type.HTTP
            builder.proxy(Proxy(type, InetSocketAddress(host, port)))
        }

        // Cloudflare 优选 IP。**默认关闭**：关闭或域名不在适用表里时，判据一律交回 Dns.SYSTEM，
        // 所以没配过的用户走的代码路径与这层不存在时一致（验收第 2 条）。
        // 挂代理时 proxyInUse 会写进配置，探活那一侧整轮不跑 —— 代理在的话目标域名由代理解析，
        // 这一层根本不参与，量出来的延迟也不是用户这台机器的（理由见 PreferredIpProbe 文件头）。
        PreferredIpRuntime.configure(
            enabled = prefs.cfPreferredIpEnabled.value,
            ipsRaw = prefs.cfPreferredIps.value,
            hostsRaw = prefs.cfPreferredHosts.value,
            proxyInUse = proxyInUse,
        )
        builder.dns(PreferredIpDns())

        // 1. UA 策略与 Accept-Language 拦截器（尊重既有 UA，优先使用 host 绑定的过盾 UA）
        builder.addInterceptor { chain ->
            val original = chain.request()
            val requestBuilder = original.newBuilder()
            if (original.header("User-Agent") == null) {
                requestBuilder.header("User-Agent", userAgentFor(original.url))
            }
            if (original.header("Accept-Language") == null) {
                requestBuilder.header("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
            }
            chain.proceed(requestBuilder.build())
        }

        // 2. 域名熔断（必须最先判定，让不可达源毫秒级失败）
        builder.addInterceptor(HostCircuitBreakerInterceptor())

        // 2.5 优选 IP 的回退。**必须挂在熔断内侧**：共享客户端今天是 retryOnConnectionFailure(false)，
        // 同一笔里 OkHttp 不会自己换下一个候选地址，所以"连不上就退回正常解析"这件事得有人显式做第二次。
        // 挂在这一处，两次尝试只有最终那一次结果进熔断 —— 否则优选 IP 试一次、系统解析再试一次，
        // 一个正常源会被计成两笔失败，60 秒拉黑就是这么来的。
        builder.addInterceptor(PreferredIpFallbackInterceptor())

        // 3. 限速、429 指数退避与同 URL 并发去重
        builder.addInterceptor(RateLimitingInterceptor())

        // 4. Cloudflare 挑战拦截与透明过盾
        builder.addInterceptor(CloudflareBypassInterceptor(context))

        // 5. 图片防盗链 Header 注入
        builder.addInterceptor(ImageHeaderInterceptor())

        return builder.build()
    }

    /** 在网络偏好变更后调用，使后续请求走新客户端 */
    fun rebuildClient() {
        _okHttpClient = buildClient()
        // 下载那只派生自共享客户端，重建后必须一起失效，否则改了代理/UA，大文件仍走旧配置。
        _downloadClient = null
    }

    /**
     * 下载专用客户端：与共享客户端**同一套** Cookie / 拦截器 / 代理 / DNS / 优选 IP，
     * 只把「整笔时限」放开。
     *
     * 共享那只是为「33 源并发检索」调的：`callTimeout(45s)` 是**整笔**（含读完正文）的硬顶。
     * 拿它下原片是另一回事 —— 26 MB 视频在 5 Mbps 上就要 40 秒以上，慢网必然撞线，
     * 报出来只是一句 `InterruptedIOException`，看起来像"站方不给"。
     * 读超时仍收紧（60s）：真卡住要能被发现，不能无限等。
     *
     * `newBuilder()` 共享连接池、调度器与拦截器链，所以这里不会多开一份 CookieJar，
     * 也不会绕开限速/过盾那几层。
     */
    private fun downloadClient(): OkHttpClient {
        _downloadClient?.let { return it }
        return synchronized(this) {
            _downloadClient ?: okHttpClient.newBuilder()
                // 整笔上限放到 10 分钟，不是"不设"：26 MB 原片在 0.5 Mbps 上要 7 分钟，
                // 留一倍余量够用；而**不设**就等于没有任何东西能打断一次卡死的读 ——
                // 信号量名额被永久占住，后面排队的任务全部变成永远转圈。
                // 共享那只的 45 秒对检索合适，对下载太短，两者各取各的。
                .callTimeout(10, TimeUnit.MINUTES)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
                .also { _downloadClient = it }
        }
    }

    @Volatile
    private var _downloadClient: OkHttpClient? = null

    /**
     * HTTP 响应缓存当前占用字节数。
     *
     * 只统计网络响应缓存，不含 Coil 图片磁盘缓存与下载目录 —— 设置页的文案必须
     * 说清这一点，否则"缓存"会被用户理解成应用占用的全部空间。
     */
    fun httpCacheSizeBytes(): Long = okHttpClient.cache?.let { c ->
        runCatching { c.size() }.getOrDefault(0L)
    } ?: 0L

    /** 清空 HTTP 响应缓存，返回清理前的字节数（用于提示文案）。 */
    fun clearHttpCache(): Long {
        // 走 okHttpClient 取值器而不是 _okHttpClient：客户端还没建时读 null 会报 0 字节，
        // 而磁盘上可能留着上一轮的缓存 —— 那是个假读数。
        val c = okHttpClient.cache ?: return 0L
        val before = runCatching { c.size() }.getOrDefault(0L)
        runCatching { c.evictAll() }
        return before
    }

    /**
     * 三条路统一成一句话：**非 2xx 一律抛，不把正文交回上游**（判据在 [HttpBodyVerdict]，
     * 可脱离 gradle 单跑）。以前这三处都是「拿正文，拿不到给空值」了事 —— 403 的挑战页、
     * 500 的错误页因此被当成正文喂给了上游解析器：漫画源那边表现为「无结果」或一句 gson 错，
     * 真相是那个源被封了；画廊另存那边更坏，一段 HTML 以"非空正文"通过 `bytes.isEmpty()`
     * 那道关，落盘成一个叫 `.jpg` 的网页，而提示说的是「已保存」。
     *
     * `use` 不是装饰：不走消费正文那条分支时也得把响应关掉，否则连接漏了。
     * 2xx 而没有正文时仍交回空值 —— `GallerySaver` 那头本来就把 0 字节判成失败。
     */
    suspend fun get(url: String, headers: Map<String, String>? = null): String = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder().url(url)
        headers?.forEach { (k, v) -> reqBuilder.header(k, v) }
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            HttpBodyVerdict.body(response.code, "GET", url) { response.body?.string() ?: "" }
        }
    }

    suspend fun post(url: String, jsonBody: String, headers: Map<String, String>? = null): String = withContext(Dispatchers.IO) {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val reqBody = jsonBody.toRequestBody(mediaType)
        val reqBuilder = Request.Builder().url(url).post(reqBody)
        headers?.forEach { (k, v) -> reqBuilder.header(k, v) }
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            HttpBodyVerdict.body(response.code, "POST", url) { response.body?.string() ?: "" }
        }
    }

    /**
     * 把整份正文攒成 `ByteArray`。
     *
     * **只适合小正文**（几十 KB 的 JSON / 接口回包）。原图/原片请走 [downloadTo]：
     * 这条路上 26 MB 的视频会同时占住 OkHttp 的缓冲和交回来的数组。
     */
    suspend fun downloadBytes(url: String, referer: String? = null): ByteArray = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder().url(url)
        if (referer != null) {
            reqBuilder.header("Referer", referer)
        }
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            HttpBodyVerdict.body(response.code, "GET", url) { response.body?.bytes() ?: ByteArray(0) }
        }
    }

    /**
     * **流式**下载：把响应体直接写进 [out]，全程只在内存里过一个 64KB 缓冲区。
     *
     * 与 [downloadBytes] 的分工：那个把整份攒成 `ByteArray` 交回来，适合几十 KB 的 JSON / 小图；
     * 原片是 16~26 MB 的量级，攒两份（OkHttp 的缓冲 + 交回去的数组）在低端机上就是一次 OOM。
     *
     * 口径与其余几条路一致：非 2xx 一律抛（[HttpBodyVerdict] —— 403 的挑战页不许当正文落盘）；
     * `use` 关响应。0 字节**不在这里**判死，交回写入字节数由调用方按自己的档位判
     * （画廊那边把 0 字节当失败）。
     *
     * [onProgress] 每读完一块回调一次；`total` 取 `Content-Length`，站方没给时是 -1。
     * 它跑在 IO 线程上，回调里别做重活（画廊那边只往一个 StateFlow 写数值）。
     */
    suspend fun downloadTo(
        url: String,
        out: OutputStream,
        referer: String? = null,
        onProgress: ((received: Long, total: Long) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder().url(url)
        if (referer != null) {
            reqBuilder.header("Referer", referer)
        }
        val call = downloadClient().newCall(
            reqBuilder
                // 下载**不弹过盾窗口**（与日榜、画师页同一条判据）：它是后台动作，
                // 没有"用户正盯着一个 WebView 等它过盾"的场景。挂在那里等交互的结果是
                // `runBlocking { bypass().await() }` 无限期占住一条 IO 线程 + 一个下载名额，
                // 名额用光之后整队就再也不动了（表现正是"一直等待"）。
                // 撞盾就如实 403 失败，重试由上层按 4xx 直接放弃，不陪着挂。
                .tag(NoInteractiveBypassTag::class.java, NoInteractiveBypassTag())
                .build()
        )
        call.awaitResponse().use { response ->
            HttpBodyVerdict.body(response.code, "GET", url) {
                val body = response.body ?: throw IOException("站方没给正文")
                val total = body.contentLength()
                var received = 0L
                body.byteStream().use { input ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buffer, 0, read)
                        received += read
                        onProgress?.invoke(received, total)
                    }
                }
                out.flush()
                received
            }
        }
    }

    /**
     * 等响应，并让**协程取消**真的掐得断这次调用。
     *
     * `execute()` 是阻塞的：协程被取消它根本不知道，线程照样把 body 读到超时为止 ——
     * 表现就是「点了取消，圈还在转，后面排队的也不动」（下载名额还挂在它手上）。
     * `enqueue` + [suspendCancellableCoroutine] 把这两件事接起来：
     * 取消 → `invokeOnCancellation` → `Call.cancel()` → socket 关掉 → 阻塞的 read 立刻抛。
     *
     * 已经取消却还是回了响应时把 body 关掉：那是要还回连接池的，不能就这么扔着。
     */
    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isCancelled) response.close() else cont.resume(response)
            }
        })
    }

    companion object {
        /** 流式下载的搬运块大小。64KB：再大对吞吐没意义，再小会把这颗循环变成热点。 */
        private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024

        /** HTTP 响应缓存的目录名（`cacheDir` 下）。分桶统计读同一颗名，不留第二串字面量。 */
        const val HTTP_CACHE_DIR_NAME = "venera_http_cache"

        @Volatile
        private var INSTANCE: VeneraNetworkClient? = null

        fun getInstance(context: Context): VeneraNetworkClient {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VeneraNetworkClient(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}

/**
 * 一次请求该用哪一串 UA。三层，从强到弱：
 *
 * 1. **该 host 过盾时绑定的真实 UA**（[UserAgentPolicy]）—— 它必须与 CookieJar 里的
 *    `cf_clearance` 严格配对，换掉就等于把刚过完的盾当场作废；
 * 2. **[ImageHeaderPolicy] 给该 host 钉的 UA**（`donmai.us` 那一串 `Venera/1.0 (Android)`）。
 *    外层，先把全局 Chrome 串填上，里层「只补请求里还没有的头」再看到 UA 已存在就跳过 ——
 *    于是「浏览器串打某些图站的 CDN 回 403 + `cf-mitigated: challenge`、非浏览器串回 200」
 *    这条实测结论一行都没落地，**反而正是下载必然撞盾的成因**：下载走的是裸
 *    `Request.Builder()`（不带 UA），拿到的就是那串必然 403 的 Chrome UA。
 * 3. 全局默认（移动端 Chrome 串）。
 *
 * `internal` 而不是 private：探活那一侧（[PreferredIpProbe]）必须发**与真实业务请求同一串 UA** 的请求，
 * 否则量到的"这台节点通不通"不等于用户实际会遇到的结果 —— 同一份判据留两份迟早会漂。
 */
internal fun userAgentFor(url: okhttp3.HttpUrl): String {
    val bound = UserAgentPolicy.getUserAgentForHost(url.host)
    if (bound != UserAgentPolicy.DEFAULT_USER_AGENT) return bound
    return ImageHeaderPolicy.headersFor(url.toString())["User-Agent"] ?: bound
}