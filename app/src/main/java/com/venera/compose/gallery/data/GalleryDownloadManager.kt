package com.venera.compose.gallery.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.venera.compose.data.platform.android.AndroidKeyValueStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 画廊下载任务状态。
 */
enum class GalleryDownloadStatus {
    RUNNING,
    COMPLETED,
    FAILED,
}

/**
 * 画廊下载任务项。
 */
data class GalleryDownloadTask(
    val id: String,
    val post: GalleryPost,
    val title: String,
    val subtitle: String,
    val site: GallerySite,
    val thumbnailUrl: String,
    val localPath: String? = null,
    val status: GalleryDownloadStatus = GalleryDownloadStatus.RUNNING,
    val fileSize: Long = 0L,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val userId: Long? = null,
    val artistName: String? = null,
)

/**
 *
 * 统一管理来自 yande.re、Gelbooru、Konachan 与 Pixiv 的所有单图与多图原图下载任务。
 * 持久化记录到 SharedPreferences，支持重试、打开文件、删除与长按批量删除。
 */
class GalleryDownloadManager private constructor(private val context: Context) : GalleryDownloadQueue {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = AndroidKeyValueStore(context, "venera_gallery_downloads")
    private val gson = Gson()

    /** 限制同时落盘的下载任务数，避免连点多张时原图请求齐发撞上源站限流（pixiv 429） */
    private val downloadSlots = Semaphore(3)

    /**
     * 在跑（或正排着队等信号量）的任务 id → 那笔协程。
     *
     * 只有它是可取消的：`Semaphore.withPermit` 和 `GallerySaver.save` 都不持有句柄，
     * 想掐断一次已经发出去的请求，必须拿得到那个 [Job]（它的取消会一路走到 OkHttp 的
     * `Call.cancel()`，见 [VeneraNetworkClient.downloadTo]）。
     */
    private val runningJobs = ConcurrentHashMap<String, Job>()

    private val _tasks = MutableStateFlow<List<GalleryDownloadTask>>(emptyList())
    val tasks: StateFlow<List<GalleryDownloadTask>> = _tasks.asStateFlow()

    init {
        loadTasks()
    }

    private fun loadTasks() {
        val raw = prefs.getString(KEY_TASKS, null) ?: return
        try {
            val type = object : TypeToken<List<GalleryDownloadTask>>() {}.type
            val list = gson.fromJson<List<GalleryDownloadTask>>(raw, type) ?: emptyList()
            // ── 孤儿任务回收：进程刚起来时**不可能**有活着的下载协程 ──
            // RUNNING 是"有一笔协程正拿着信号量在跑"的状态，而协程活在进程里；
            // 进程被杀（切后台被回收、鸿蒙兼容层里更常见）之后，磁盘上留下的 RUNNING
            // 记录没有任何人接着跑 —— 读回来就是"6 个任务等待中"、六个圈永远转，
            // 而 UI 只给 FAILED 那条路发重试入口，用户连重来一次都点不到。
            //
            // 这条判据只在本对象第一次构造时成立（`init` 早于任何 `enqueue`），
            // 所以"读到的 RUNNING 一定是残留"这句话不会误伤正在跑的活任务。
            val recovered = list.map { task ->
                if (task.status == GalleryDownloadStatus.RUNNING) {
                    task.copy(
                        status = GalleryDownloadStatus.FAILED,
                        errorMessage = "上次没下完（应用被关掉过），点重试接着下",
                    )
                } else {
                    task
                }
            }
            _tasks.value = recovered
            if (recovered != list) saveTasks()
        } catch (_: Exception) {
            _tasks.value = emptyList()
        }
    }

    private fun saveTasks() {
        try {
            val json = gson.toJson(_tasks.value)
            prefs.put(KEY_TASKS, json)
        } catch (_: Exception) {}
    }

    /**
     * 提交下载任务。
     *
     * 任务表里已有这条的 COMPLETED 记录时直接把旧结果交回 [onDone]，不发起网络请求。
     * 判据是「站 + 帖 id + 多图页序」—— 同帖第 3 页和第 5 页互不算重复。
     * 那条 COMPLETED 还必须在盘上找得到文件；文件被删就撤掉旧记录重新下，不交回打不开的路径。
     * 失败/进行中的任务不拦：失败的重下是「重新下载」，进行中再点由信号量与唯一 taskId 兜住。
     * 绕过本队列直接调 `GallerySaver.save` 的那几处（历史页批量导出）由存图件自己的台账兜住。
     *
     * [force] = true 是画廊收藏多选条「长按重新下载」走的那条路：**两道已下载判据都不看** ——
     * 这里不复用 COMPLETED，[GallerySaver.save] 那边也不查台账，原图必重新取一遍。
     * 旧的那条 COMPLETED 记录照旧撤掉（否则新落点会被旧记录挡在后面），新的落点由
     * [updateTaskResult] 与存图台账照常记下 —— 强制只影响"要不要下"，不影响"下完怎么记"。
     */
    override fun enqueue(
        post: GalleryPost,
        title: String?,
        userId: Long?,
        artistName: String?,
        force: Boolean,
        onDone: ((Result<GallerySaver.Saved>) -> Unit)?,
    ): GalleryDownloadTask {
        val duplicate = _tasks.value.firstOrNull {
            it.status == GalleryDownloadStatus.COMPLETED && dedupKeyOf(it.post) == dedupKeyOf(post)
        }
        // 队列说「下完了」不等于盘上还有那张：用户会自己删文件、换下载目录。
        // 旧路径不在了就撤掉那条陈旧记录，让它重新走 GallerySaver.save（那边的台账也会验盘），
        // 否则按钮永远命中 COMPLETED 而交回一个打不开的路径，用户连重下的入口都摸不到。
        // force 时连查盘都省了：用户要的就是"重新下一遍"，盘上有没有都与该次决定无关。
        val stillOnDisk = !force && duplicate?.localPath?.let { path ->
            runCatching { File(path).length() > 0L }.getOrDefault(false)
        } == true
        if (duplicate != null && stillOnDisk) {
            onDone?.let { callback ->
                scope.launch {
                    withContext(Dispatchers.Main) {
                        callback(Result.success(GallerySaver.Saved(duplicate.localPath.orEmpty(), duplicate.fileSize)))
                    }
                }
            }
            return duplicate
        }
        if (duplicate != null) {
            _tasks.value = _tasks.value.filterNot { it.id == duplicate.id }
            saveTasks()
        }

        val taskId = "${post.site.routeKey}-${post.id}-${System.currentTimeMillis()}"
        val effectiveTitle = title?.takeIf { it.isNotBlank() }
            ?: (if (post.site == GallerySite.PIXIV) "作品 #${post.id}" else "${post.site.displayName} #${post.id}")
        val effectiveSubtitle = when {
            !artistName.isNullOrBlank() -> "$artistName · #${post.id}"
            post.author.isNotBlank() -> "${post.author} · #${post.id}"
            else -> "#${post.id}"
        }
        val task = GalleryDownloadTask(
            id = taskId,
            post = post,
            title = effectiveTitle,
            subtitle = effectiveSubtitle,
            site = post.site,
            thumbnailUrl = post.previewUrl.ifBlank { post.largeUrl },
            status = GalleryDownloadStatus.RUNNING,
            userId = userId,
            artistName = artistName,
        )

        val updated = listOf(task) + _tasks.value
        _tasks.value = updated
        saveTasks()

        launchDownload(taskId, onDone) {
            GallerySaver.save(
                context = context,
                post = post,
                title = title,
                userId = userId,
                artistName = artistName,
                force = force,
            )
        }

        return task
    }

    /**
     * 起一笔下载并把它的 [Job] 记进 [runningJobs]。
     *
     * 登记是**取消**的前提：信号量只负责排队，手里没有任何可取消的句柄；
     * 没有这张表，[cancel] 就只剩"把记录删掉"，而 socket 还在读到 10 分钟超时才松手。
     *
     * `CoroutineStart.LAZY` 不是风格问题：先把 job 放进表、再 `start()`。
     * 反过来（先 launch 再登记）短任务可能在赋值之前就跑完、在 finally 里摘过一次，
     * 我们又把它塞回去 —— 表里于是留下一条永远清不掉的"在跑"。
     */
    private fun launchDownload(
        taskId: String,
        onDone: ((Result<GallerySaver.Saved>) -> Unit)? = null,
        block: suspend () -> Result<GallerySaver.Saved>,
    ) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                downloadSlots.withPermit {
                    val result = block()
                    updateTaskResult(taskId, result)
                    if (onDone != null) {
                        withContext(Dispatchers.Main) { onDone(result) }
                    }
                }
            } finally {
                runningJobs.remove(taskId)
            }
        }
        runningJobs[taskId] = job
        job.start()
    }

    /**
     * 取消这一笔。
     *
     * 与 [delete] 是**同一组动作**（掐连接 + 撤记录），分成两个名字是因为界面上是两句话：
     * 「这一笔不要了」与「把记录清掉」。实现不留第二份，否则迟早只改一处。
     */
    fun cancel(taskId: String) = delete(taskId)

    /**
     * 重试下载失败的任务。
     */
    fun retry(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val updated = _tasks.value.map {
            if (it.id == taskId) it.copy(status = GalleryDownloadStatus.RUNNING, errorMessage = null) else it
        }
        _tasks.value = updated
        saveTasks()

        launchDownload(taskId) {
            GallerySaver.save(
                context = context,
                post = task.post,
                title = task.title,
                userId = task.userId,
                artistName = task.artistName,
            )
        }
    }

    private fun updateTaskResult(taskId: String, result: Result<GallerySaver.Saved>) {
        val updated = _tasks.value.map { t ->
            if (t.id == taskId) {
                result.fold(
                    onSuccess = { saved ->
                        t.copy(
                            status = GalleryDownloadStatus.COMPLETED,
                            localPath = saved.path,
                            fileSize = saved.bytesSaved,
                            errorMessage = null,
                        )
                    },
                    onFailure = { err ->
                        t.copy(
                            status = GalleryDownloadStatus.FAILED,
                            errorMessage = err.message ?: "下载失败",
                        )
                    },
                )
            } else {
                t
            }
        }
        _tasks.value = updated
        saveTasks()
    }

    /**
     * 撤掉一条记录。
     *
     * **必须先掐连接**：从前这里只删记录，在途那一笔会继续把 26 MB 读完、还占着一个下载名额，
     * 而界面上已经找不到它了 —— "删了但还在下"是最难跟用户解释的一种状态。
     * 掐连接靠的是 [runningJobs] 里那个 Job：取消它 → `downloadTo` 的
     * `invokeOnCancellation` → OkHttp 的 `Call.cancel()` → 阻塞中的 read 立刻抛。
     */
    fun delete(taskId: String) {
        runningJobs.remove(taskId)?.cancel()
        _tasks.value = _tasks.value.filterNot { it.id == taskId }
        saveTasks()
    }

    fun deleteBatch(taskIds: Set<String>) {
        // 批量删同理：勾选里混着在途的任务时，删掉记录不等于停下载。
        taskIds.forEach { runningJobs.remove(it)?.cancel() }
        _tasks.value = _tasks.value.filterNot { it.id in taskIds }
        saveTasks()
    }

    fun clearFinished() {
        _tasks.value = _tasks.value.filter { it.status == GalleryDownloadStatus.RUNNING }
        saveTasks()
    }

    /** 下载去重键：站 + 帖 id + 多图页序（无页序的多图站归到同一格）。 */
    private fun dedupKeyOf(post: GalleryPost): String =
        "${post.site.routeKey}-${post.id}-${post.pageOrdinal ?: -1}"

    companion object {
        private const val KEY_TASKS = "gallery_download_tasks"

        @Volatile
        private var INSTANCE: GalleryDownloadManager? = null

        fun getInstance(context: Context): GalleryDownloadManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: GalleryDownloadManager(context.applicationContext).also { INSTANCE = it }
            }
    }
}