package com.venera.compose.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** 周期分钟数的口径：用户可填，但 WorkManager 有 15 分钟硬下限。 */
class WebDavAutoSyncSchedulerTest {

    @Test
    fun `小于下限按两分钟下发`() {
        assertEquals(2L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(0))
        assertEquals(2L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(1))
    }

    @Test
    fun `合法分钟数原样保留`() {
        assertEquals(2L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(2))
        assertEquals(15L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(15))
        assertEquals(60L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(60))
        assertEquals(1440L, WebDavAutoSyncScheduler.normalizeIntervalMinutes(1440))
    }
}
