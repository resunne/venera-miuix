package com.venera.compose.gallery

import com.venera.compose.gallery.data.GallerySaveTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「这个落点要不要『所有文件访问』」的判据锁。
 *
 * 起因：`GallerySaver.saveToFile` 从前**无条件**拿 `Environment.isExternalStorageManager()`
 * 卡着，而默认落点是应用私有的 `files/downloads/图库` —— 那个目录本来就不需要任何存储权限。
 * 结果是「什么都没改」的用户一张都存不下来，报错还指向一个跟它无关的开关；
 * 在拿不到这个权限的容器里（鸿蒙的安卓兼容层），画廊下载直接全灭。
 *
 * 判据刻意做成纯函数（只吃路径列表），所以能脱离 Android 单跑。
 */
class GallerySaveTargetAccessTest {

    private val appPrivate = listOf(
        "/data/user/0/com.venera.compose/files",
        "/data/user/0/com.venera.compose/cache",
        "/storage/emulated/0/Android/data/com.venera.compose/files",
    )
    private val shared = listOf("/storage/emulated/0", "/storage/1234-ABCD")

    @Test
    fun `默认私有目录不需要所有文件访问`() {
        assertFalse(
            "默认落点是应用私有目录，不该被那道权限闸挡住",
            GallerySaveTarget.needsAllFilesAccessFor(
                target = listOf("/data/user/0/com.venera.compose/files/downloads/图库"),
                appPrivateRoots = appPrivate,
                sharedRoots = shared,
            ),
        )
    }

    @Test
    fun `主存储公共目录要所有文件访问`() {
        assertTrue(
            "Download/漫画/图库 是共享存储上的普通目录，要权限",
            GallerySaveTarget.needsAllFilesAccessFor(
                target = listOf("/storage/emulated/0/Download/漫画/图库"),
                appPrivateRoots = appPrivate,
                sharedRoots = shared,
            ),
        )
    }

    /**
     * 顺序判据：应用的外部私有目录本身就在共享存储根之下，**先判私有**才不会把它当成
     * "别人的地方"——反过来判就是给自家目录白要一次权限。
     */
    @Test
    fun `应用外部私有目录在共享根之下也不需要`() {
        assertFalse(
            "Android/data/<pkg>/… 是自己家，不需要权限",
            GallerySaveTarget.needsAllFilesAccessFor(
                target = listOf("/storage/emulated/0/Android/data/com.venera.compose/files/gallery"),
                appPrivateRoots = appPrivate,
                sharedRoots = shared,
            ),
        )
    }

    @Test
    fun `外置卡公共目录要所有文件访问`() {
        assertTrue(
            "外置卷上的普通目录同样要权限",
            GallerySaveTarget.needsAllFilesAccessFor(
                target = listOf("/storage/1234-ABCD/图库"),
                appPrivateRoots = appPrivate,
                sharedRoots = shared,
            ),
        )
    }

    /** 前缀不能当成"在根之下"：`/storage/emulated/0-backup` 与 `/storage/emulated/0` 是两处。 */
    @Test
    fun `同前缀的另一个目录不算在根之下`() {
        assertFalse(
            "0-backup 不是 0 的子目录",
            GallerySaveTarget.needsAllFilesAccessFor(
                target = listOf("/storage/emulated/0-backup/图库"),
                appPrivateRoots = appPrivate,
                sharedRoots = shared,
            ),
        )
    }
}
