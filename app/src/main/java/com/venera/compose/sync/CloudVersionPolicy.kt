package com.venera.compose.sync

/** 上传前「云端最新一份 vs 本地当前状态」的关系。 */
enum class CloudVersionRelation {
    /** 云端还没有可比较的备份（或那份归档读不出同步项）。 */
    NO_CLOUD,

    /** 云端最新一份与本地同步项内容完全相同。 */
    SAME,

    /** 云端比本地新：先恢复云端最新一份（合并语义），再上传。 */
    CLOUD_NEWER,

    /** 本地比云端新（或本地指纹算不出来）：直接上传。 */
    LOCAL_NEWER,
}

/**
 * 每次上传前的版本比较口径。
 *
 * 三方比较：本地指纹 / 云端最新归档的指纹 / 上次同步后记下的基线指纹。
 * - 云端与本地相同 ⇒ [CloudVersionRelation.SAME]，直接上传（按用户口径"否则直接上传"）。
 * - 云端仍是基线那一版（而本地变了）⇒ 只有本机在动 ⇒ [CloudVersionRelation.LOCAL_NEWER]，直接上传。
 * - 其余不同 ⇒ [CloudVersionRelation.CLOUD_NEWER]，先恢复再上传：
 *   - 本地没动、云端变了：明确的另一台设备更新；
 *   - 两边都变了 / 还没有基线（首次同步、重装后）：先恢复走合并语义只增不删，
 *     再上传合并结果，不会把另一台设备刚传上去的改动盖掉。
 *
 * 云端归档的指纹必须与本地指纹同口径（见 [SyncChangeDetector.fingerprintOfArchive]）。
 */
object CloudVersionPolicy {

    fun relate(
        localFingerprint: String?,
        cloudFingerprint: String?,
        baselineFingerprint: String?,
        baselineScopeMatches: Boolean,
    ): CloudVersionRelation {
        if (cloudFingerprint.isNullOrBlank()) return CloudVersionRelation.NO_CLOUD
        // 本地指纹算不出来：不拿"算不出"当成"云端更新"，照常直接上传。
        if (localFingerprint.isNullOrBlank()) return CloudVersionRelation.LOCAL_NEWER
        if (cloudFingerprint == localFingerprint) return CloudVersionRelation.SAME

        val baseline = baselineFingerprint?.takeIf { it.isNotBlank() }
        // 配置口径都变了（换服务器/目录/账号档/整机三栏开关），旧基线不再可比。
        if (baselineScopeMatches && baseline != null && cloudFingerprint == baseline) {
            return CloudVersionRelation.LOCAL_NEWER
        }
        return CloudVersionRelation.CLOUD_NEWER
    }
}
