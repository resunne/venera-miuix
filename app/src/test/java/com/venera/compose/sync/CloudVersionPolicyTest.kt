package com.venera.compose.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** 上传前「云端最新一份 vs 本地」的比较口径。 */
class CloudVersionPolicyTest {

    private val local = "aaaa"
    private val cloud = "bbbb"
    private val baseline = "aaaa"

    @Test
    fun `云端为空直接上传`() {
        assertEquals(
            CloudVersionRelation.NO_CLOUD,
            CloudVersionPolicy.relate(local, null, baseline, true),
        )
        assertEquals(
            CloudVersionRelation.NO_CLOUD,
            CloudVersionPolicy.relate(local, "", baseline, true),
        )
    }

    @Test
    fun `云端与本地相同则直接上传`() {
        assertEquals(
            CloudVersionRelation.SAME,
            CloudVersionPolicy.relate(local, local, baseline, true),
        )
    }

    @Test
    fun `本地未动而云端变了说明另一台设备更新`() {
        assertEquals(
            CloudVersionRelation.CLOUD_NEWER,
            CloudVersionPolicy.relate(local, cloud, baselineFingerprint = local, baselineScopeMatches = true),
        )
    }

    @Test
    fun `云端仍是基线而本地变了说明只有本机在动`() {
        assertEquals(
            CloudVersionRelation.LOCAL_NEWER,
            CloudVersionPolicy.relate(local, cloud, baselineFingerprint = cloud, baselineScopeMatches = true),
        )
    }

    @Test
    fun `两边都变了先恢复再上传`() {
        assertEquals(
            CloudVersionRelation.CLOUD_NEWER,
            CloudVersionPolicy.relate(local, cloud, baselineFingerprint = "cccc", baselineScopeMatches = true),
        )
    }

    @Test
    fun `还没基线或配置口径变了都先恢复再上传`() {
        assertEquals(
            CloudVersionRelation.CLOUD_NEWER,
            CloudVersionPolicy.relate(local, cloud, baselineFingerprint = null, baselineScopeMatches = true),
        )
        assertEquals(
            CloudVersionRelation.CLOUD_NEWER,
            CloudVersionPolicy.relate(local, cloud, baselineFingerprint = cloud, baselineScopeMatches = false),
        )
    }

    @Test
    fun `本地指纹算不出来不当作云端更新`() {
        assertEquals(
            CloudVersionRelation.LOCAL_NEWER,
            CloudVersionPolicy.relate(null, cloud, baselineFingerprint = local, baselineScopeMatches = true),
        )
    }
}
