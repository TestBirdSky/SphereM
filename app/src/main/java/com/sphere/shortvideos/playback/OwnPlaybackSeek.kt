package com.sphere.shortvideos.playback

import android.widget.SeekBar

internal val SeekBar.isTrackingPlaybackSeek: Boolean get() = tag == true

internal fun SeekBar.bindPlaybackSeek(
    onTrackingChanged: (Boolean) -> Unit = {},
    onSeek: (Long) -> Unit,
) {
    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(seekBar: SeekBar) {
            seekBar.tag = true
            onTrackingChanged(true)
        }

        override fun onStopTrackingTouch(seekBar: SeekBar) {
            seekBar.tag = false
            onTrackingChanged(false)
        }

        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) onSeek(progress.toLong())
        }
    })
}

internal fun SeekBar.renderPlaybackSeek(position: Long, duration: Long) {
    if (isTrackingPlaybackSeek) return
    isEnabled = duration > 0
    max = duration.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    progress = position.coerceIn(0, max.toLong()).toInt()
}
