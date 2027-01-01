package io.github.mcello23.onda.playback

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import io.github.mcello23.onda.data.AppSettings
import io.github.mcello23.onda.data.AppSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioFxInfo(
    val supported: Boolean = false,
    val bandFrequenciesHz: List<Int> = listOf(60, 230, 910, 3600, 14000),
    val minLevelMb: Int = -1200,
    val maxLevelMb: Int = 1200,
)

object AudioFxState {
    private val _info = MutableStateFlow(AudioFxInfo())
    val info: StateFlow<AudioFxInfo> = _info.asStateFlow()

    internal fun update(info: AudioFxInfo) {
        _info.value = info
    }
}

class AudioFxManager {
    private var attachedSessionId: Int = 0
    private var playbackActive: Boolean = false
    private var queriedCapabilities: Boolean = false
    private var equalizer: Equalizer? = null
    private var loudness: LoudnessEnhancer? = null

    internal val hasActiveHardwareEffects: Boolean
        get() = equalizer != null || loudness != null

    fun attach(audioSessionId: Int) {
        if (audioSessionId == 0) return
        if (audioSessionId != attachedSessionId) {
            releaseHardwareEffects()
            attachedSessionId = audioSessionId
        }
        syncEffects(AppSettingsStore.current)
    }

    fun setPlaybackActive(active: Boolean) {
        if (playbackActive == active) return
        playbackActive = active
        syncEffects(AppSettingsStore.current)
    }

    fun applySettings(settings: AppSettings) {
        syncEffects(settings)
    }

    private fun syncEffects(settings: AppSettings) {
        if (!playbackActive || attachedSessionId == 0) {
            releaseHardwareEffects()
            return
        }

        // Only hold LoudnessEnhancer in audioserver when volume normalization is actually enabled
        if (settings.normalizeVolume) {
            if (loudness == null) {
                runCatching { loudness = LoudnessEnhancer(attachedSessionId) }
            }
            runCatching {
                loudness?.setTargetGain(450)
                loudness?.enabled = true
            }
        } else {
            runCatching { loudness?.release() }
            loudness = null
        }

        // Query EQ band metadata once lazily, and only keep Equalizer alive when EQ is enabled
        if (settings.eqEnabled || !queriedCapabilities) {
            if (equalizer == null) {
                runCatching {
                    equalizer = Equalizer(0, attachedSessionId).also { eq ->
                        val count = eq.numberOfBands.toInt().coerceAtLeast(1)
                        val freqs = (0 until count).map { (eq.getCenterFreq(it.toShort()) / 1000) }
                        val range = eq.bandLevelRange
                        queriedCapabilities = true
                        AudioFxState.update(
                            AudioFxInfo(
                                supported = true,
                                bandFrequenciesHz = freqs,
                                minLevelMb = range.getOrNull(0)?.toInt() ?: -1200,
                                maxLevelMb = range.getOrNull(1)?.toInt() ?: 1200,
                            )
                        )
                    }
                }
            }
        }

        if (settings.eqEnabled) {
            runCatching {
                equalizer?.let { eq ->
                    eq.enabled = true
                    val range = eq.bandLevelRange
                    val minLv = range.getOrNull(0)?.toInt() ?: -1200
                    val maxLv = range.getOrNull(1)?.toInt() ?: 1200
                    val bands = eq.numberOfBands.toInt()
                    val levels = settings.eqBandLevels
                    for (i in 0 until bands) {
                        val srcIdx = if (levels.isEmpty()) 0 else (i * levels.size / bands).coerceIn(0, levels.lastIndex)
                        val target = levels.getOrElse(srcIdx) { 0 }.coerceIn(minLv, maxLv)
                        eq.setBandLevel(i.toShort(), target.toShort())
                    }
                }
            }
        } else {
            runCatching { equalizer?.release() }
            equalizer = null
        }
    }

    private fun releaseHardwareEffects() {
        runCatching { equalizer?.release() }
        runCatching { loudness?.release() }
        equalizer = null
        loudness = null
    }

    fun release() {
        releaseHardwareEffects()
        playbackActive = false
        attachedSessionId = 0
    }
}
