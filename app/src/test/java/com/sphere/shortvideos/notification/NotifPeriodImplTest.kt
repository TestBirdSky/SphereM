package com.sphere.shortvideos.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class NotifPeriodImplTest {
    private val savedTimes = mutableMapOf<String, Long>()
    private var now = localTime(12)
    private var deviceInteractive = true

    private fun createLimiter() = NotifPeriodImpl(
        readLastShown = { savedTimes[it] ?: 0L },
        writeLastShown = { key, time -> savedTimes[key] = time },
        currentTimeMillis = { now },
        isDeviceInteractive = { deviceInteractive },
    )

    @Test
    fun firstNotificationIsAllowedForEveryScene() {
        val limiter = createLimiter()
        listOf(
            NotificationHelper.NOTI_ID_TIMER,
            NotificationHelper.NOTI_ID_TIMER2,
            NotificationHelper.NOTI_ID_TIMER3,
            NotificationHelper.NOTI_ID_BACK,
            NotificationHelper.NOTI_ID_UNLOCK,
            NotificationHelper.NOTI_ID_UNLOCK2,
            NotificationHelper.NOTI_ID_MEDIA,
            NotificationHelper.NOTI_ID_FIXED,
        ).forEach { assertTrue(limiter.isShowNotif(it, true)) }
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
    }

    @Test
    fun lastShownTimeSurvivesRecreatingLimiterAndReadDoesNotExtendInterval() {
        createLimiter().showEvent(NotificationHelper.NOTI_ID_BACK)
        now += 5 * MINUTE
        assertFalse(createLimiter().isShowNotif(NotificationHelper.NOTI_ID_BACK, true))
        now += MINUTE
        assertTrue(createLimiter().isShowNotif(NotificationHelper.NOTI_ID_BACK, true))
    }

    @Test
    fun everySceneUsesItsOwnIntervalAndAllowsExactBoundary() {
        val scenes = listOf(
            NotificationHelper.NOTI_ID_TIMER to 23 * MINUTE,
            NotificationHelper.NOTI_ID_TIMER2 to 59 * MINUTE,
            NotificationHelper.NOTI_ID_TIMER3 to 79 * MINUTE,
            NotificationHelper.NOTI_ID_BACK to 6 * MINUTE,
            NotificationHelper.NOTI_ID_UNLOCK to 10 * MINUTE,
            NotificationHelper.NOTI_ID_UNLOCK2 to 30 * MINUTE,
            NotificationHelper.NOTI_ID_MEDIA to 6 * MINUTE,
            NotificationHelper.NOTI_ID_FIXED to 30_000L,
        )
        for ((id, interval) in scenes) {
            val limiter = createLimiter()
            limiter.showEvent(id)
            assertFalse(limiter.isShowNotif(id, true))
            now += interval - 1L
            assertFalse(limiter.isShowNotif(id, true))
            now += 1L
            assertTrue(limiter.isShowNotif(id, true))
        }
    }

    @Test
    fun unlockScreenOnAndTimerHaveIndependentHistory() {
        val limiter = createLimiter()
        limiter.showEvent(NotificationHelper.NOTI_ID_UNLOCK)
        limiter.showEvent(NotificationHelper.NOTI_ID_TIMER2)
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_UNLOCK, true))
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER2, true))
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_UNLOCK2, true))
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER3, true))
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_BACK, true))
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, true))
    }

    @Test
    fun mediaIntervalReevaluatesPermissionWithoutResettingHistory() {
        val limiter = createLimiter()
        limiter.showEvent(NotificationHelper.NOTI_ID_MEDIA)
        now += MINUTE - 1L
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
        now += 1L
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, true))
        now += 5 * MINUTE
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, true))
    }

    @Test
    fun successfulMediaPostRestartsItsInterval() {
        val limiter = createLimiter()
        limiter.showEvent(NotificationHelper.NOTI_ID_MEDIA)
        now += MINUTE
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
        limiter.showEvent(NotificationHelper.NOTI_ID_MEDIA)
        assertFalse(createLimiter().isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
        now += MINUTE
        assertTrue(createLimiter().isShowNotif(NotificationHelper.NOTI_ID_MEDIA, false))
    }

    @Test
    fun fcmDoesNotInheritLocalSceneIntervals() {
        val limiter = createLimiter()
        limiter.showEvent(NotificationHelper.NOTI_ID_FCM_DATA)
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_FCM_DATA, true))
    }

    @Test
    fun nightHoursBlockEverySceneRegardlessOfPermission() {
        val scenes = listOf(
            NotificationHelper.NOTI_ID_TIMER,
            NotificationHelper.NOTI_ID_TIMER2,
            NotificationHelper.NOTI_ID_TIMER3,
            NotificationHelper.NOTI_ID_BACK,
            NotificationHelper.NOTI_ID_UNLOCK,
            NotificationHelper.NOTI_ID_UNLOCK2,
            NotificationHelper.NOTI_ID_MEDIA,
            NotificationHelper.NOTI_ID_FIXED,
            NotificationHelper.NOTI_ID_FCM_DATA,
        )
        val limiter = createLimiter()
        listOf(localTime(23), localTime(0), localTime(5, 59, 59)).forEach { time ->
            now = time
            scenes.forEach { id ->
                assertFalse(limiter.isShowNotif(id, true))
                assertFalse(limiter.isShowNotif(id, false))
            }
        }
    }

    @Test
    fun quietHoursStartAtElevenAndEndAtSix() {
        val limiter = createLimiter()
        now = localTime(22, 59, 59)
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        now = localTime(23)
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        now = localTime(5, 59, 59)
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        now = localTime(6)
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
    }

    @Test
    fun nightCheckDoesNotResetHistoryAndIntervalsStillApplyAfterSix() {
        val limiter = createLimiter()
        now = localTime(5, 50)
        limiter.showEvent(NotificationHelper.NOTI_ID_TIMER)
        val historyBeforeCheck = savedTimes.toMap()
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        now = localTime(6)
        assertFalse(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        now = localTime(6, 13)
        assertTrue(limiter.isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
        assertEquals(historyBeforeCheck, savedTimes)
    }

    @Test
    fun daytimeStillRequiresAnInteractiveDevice() {
        deviceInteractive = false
        assertFalse(createLimiter().isShowNotif(NotificationHelper.NOTI_ID_TIMER, true))
    }

    private fun localTime(hour: Int, minute: Int = 0, second: Int = 0): Long =
        Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.NOVEMBER, 3, hour, minute, second)
        }.timeInMillis

    private companion object {
        const val MINUTE = 60_000L
    }
}
