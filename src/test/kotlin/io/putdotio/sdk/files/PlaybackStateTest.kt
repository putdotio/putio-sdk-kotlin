package io.putdotio.sdk.files

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackStateTest {
    private data class Row(
        val startFrom: Double?,
        val threshold: Int?,
        val expected: PlaybackState,
    )

    @Test
    fun `playbackState follows the derivation table`() {
        val rows =
            listOf(
                Row(null, 90, PlaybackState.Unplayed),
                Row(0.0, 90, PlaybackState.Unplayed),
                Row(-5.0, 90, PlaybackState.Unplayed),
                Row(0.5, 90, PlaybackState.Unplayed),
                Row(Double.NaN, 90, PlaybackState.Unplayed),
                Row(Double.POSITIVE_INFINITY, 90, PlaybackState.Unplayed),
                Row(1.0, 90, PlaybackState.Played),
                Row(1.0, 0, PlaybackState.Played),
                Row(1.5, 90, PlaybackState.Started(1)),
                Row(2.0, 90, PlaybackState.Started(2)),
                Row(93.5, 90, PlaybackState.Started(93)),
                Row(600.0, 100, PlaybackState.Started(600)),
                Row(600.0, 0, PlaybackState.Played),
                Row(0.0, 0, PlaybackState.Unplayed),
                Row(null, 0, PlaybackState.Unplayed),
            )
        rows.forEach { row ->
            assertEquals(row.expected, playbackState(row.startFrom, row.threshold), row.toString())
        }
    }

    @Test
    fun `playbackState treats a missing or out-of-range threshold as 90`() {
        listOf(null, -1, 101, Int.MIN_VALUE, Int.MAX_VALUE).forEach { threshold ->
            assertEquals(PlaybackState.Started(600), playbackState(600.0, threshold), "threshold=$threshold")
            assertEquals(PlaybackState.Played, playbackState(1.0, threshold), "threshold=$threshold")
        }
    }
}
