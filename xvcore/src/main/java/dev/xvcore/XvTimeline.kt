package dev.xvcore

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi

/** Adds a shuffle order to [timeline]; Media3's own playlist timeline has none. */
@UnstableApi
internal class XvTimeline(private val timeline: Timeline, private val order: IntArray) :
    Timeline() {
    override fun getWindowCount() = timeline.windowCount
    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long) =
        timeline.getWindow(
            windowIndex,
            window,
            defaultPositionProjectionUs,
        )

    override fun getPeriodCount() = timeline.periodCount
    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean) = timeline.getPeriod(
        periodIndex,
        period,
        setIds,
    )

    override fun getPeriodByUid(periodUid: Any, period: Period) = timeline.getPeriodByUid(
        periodUid,
        period,
    )

    override fun getIndexOfPeriod(uid: Any) = timeline.getIndexOfPeriod(uid)
    override fun getUidOfPeriod(periodIndex: Int) = timeline.getUidOfPeriod(periodIndex)

    override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
        if (shuffleModeEnabled && !isEmpty) order.first() else super.getFirstWindowIndex(false)

    override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int =
        if (shuffleModeEnabled && !isEmpty) order.last() else super.getLastWindowIndex(false)

    override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffle: Boolean): Int =
        if (shuffle) {
            step(
                windowIndex,
                repeatMode,
                1,
            )
        } else {
            super.getNextWindowIndex(
                windowIndex,
                repeatMode,
                false,
            )
        }

    override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffle: Boolean): Int =
        if (shuffle) {
            step(
                windowIndex,
                repeatMode,
                -1,
            )
        } else {
            super.getPreviousWindowIndex(
                windowIndex,
                repeatMode,
                false,
            )
        }

    private fun step(windowIndex: Int, repeatMode: Int, by: Int): Int {
        if (repeatMode == Player.REPEAT_MODE_ONE) return windowIndex
        val target = order.indexOf(windowIndex) + by
        return when {
            target in order.indices -> order[target]
            repeatMode == Player.REPEAT_MODE_ALL -> order[target.mod(order.size)]
            else -> C.INDEX_UNSET
        }
    }
}
