package io.putdotio.sdk.files

/** A file's played state, derived by [playbackState]. Renderers switch on it instead of reading `start_from`. */
public sealed interface PlaybackState {
    public data object Unplayed : PlaybackState

    /** Playback stopped at [position] whole seconds. */
    public data class Started(
        public val position: Long,
    ) : PlaybackState

    public data object Played : PlaybackState
}

private val PLAYED_MARKER: Double = "1.0".toDouble()

private const val DEFAULT_PLAYED_THRESHOLD_PERCENT: Int = 90

/**
 * Derives a file's [PlaybackState] from its [PutioFile.startFrom] and the account's
 * `played_threshold_percent`. Needs no client and does no I/O.
 *
 * [startFrom] missing, non-finite, or below 1: [PlaybackState.Unplayed]. Exactly 1:
 * [PlaybackState.Played]. Above 1: [PlaybackState.Started] at its whole seconds, or
 * [PlaybackState.Played] when the threshold is 0. A missing threshold, or one outside 0..100,
 * counts as the account default of 90.
 */
public fun playbackState(
    startFrom: Double?,
    playedThresholdPercent: Int?,
): PlaybackState {
    if (startFrom == null || !startFrom.isFinite() || startFrom < 1.0) return PlaybackState.Unplayed
    val threshold = playedThresholdPercent?.takeIf { it in 0..100 } ?: DEFAULT_PLAYED_THRESHOLD_PERCENT
    return when {
        startFrom == PLAYED_MARKER -> PlaybackState.Played
        threshold == 0 -> PlaybackState.Played
        else -> PlaybackState.Started(startFrom.toLong())
    }
}
