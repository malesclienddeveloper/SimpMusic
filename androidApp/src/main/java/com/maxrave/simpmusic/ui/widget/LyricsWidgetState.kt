package com.maxrave.simpmusic.ui.widget

import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData

/**
 * Everything the lyrics widget draws, reduced to plain values.
 *
 * Equal states mean an identical widget, so the stream of these is run through
 * distinctUntilChanged: the playback position ticks many times a second, but the widget is only
 * re-rendered when the sung line (or the song) actually changes.
 */
internal data class LyricsWidgetState(
    val title: String,
    val artist: String,
    val mode: Mode,
    val previous: String? = null,
    val current: String? = null,
    val next: String? = null,
) {
    enum class Mode { NO_SONG, NO_LYRICS, UNSYNCED, SYNCED }

    companion object {
        val EMPTY = LyricsWidgetState(title = "", artist = "", mode = Mode.NO_SONG)
    }
}

private const val NOTE = "♪"

// Word-by-word (RICH_SYNCED) lyrics carry a <mm:ss.xx> stamp per word; the widget only shows
// whole lines, so those stamps are replaced by a space and the whitespace collapsed.
private val RICH_SYNC_TIMESTAMP_REGEX = Regex("""<\d{2}:\d{2}\.\d{2,3}>\s*""")
private val WHITESPACE_REGEX = Regex("""\s+""")

private fun String.cleanLine(): String =
    replace(RICH_SYNC_TIMESTAMP_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

private class TimedLine(
    val startMs: Long,
    val text: String,
)

/** Index of the last line whose start is <= [nowMs]; -1 before the first line. [lines] is sorted. */
private fun List<TimedLine>.activeIndexAt(nowMs: Long): Int {
    var lo = 0
    var hi = size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].startMs <= nowMs) {
            ans = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return ans
}

/**
 * [offsetMs] is the user's lyrics timing offset and is SUBTRACTED from the position, exactly as
 * the in-app lyrics view does (Bluetooth buffering: at player position P the ear hears P - offset).
 */
internal fun buildLyricsWidgetState(
    screen: NowPlayingScreenData,
    timeline: TimeLine,
    offsetMs: Int,
): LyricsWidgetState {
    if (screen.nowPlayingTitle.isBlank()) return LyricsWidgetState.EMPTY
    val base =
        LyricsWidgetState(
            title = screen.nowPlayingTitle,
            artist = screen.artistName,
            mode = LyricsWidgetState.Mode.NO_LYRICS,
        )

    val lines = screen.lyricsData?.lyrics?.lines.orEmpty()
    if (lines.isEmpty()) return base

    val timed =
        lines.mapNotNull { line ->
            line.startTimeMs.toLongOrNull()?.let { TimedLine(it, line.words.cleanLine()) }
        }
    // An unsynced sheet still carries startTimeMs = "0" on every line; one distinct value cannot
    // order anything (same rule the in-app lyrics view uses).
    if (timed.distinctBy { it.startMs }.size <= 1) {
        return base.copy(mode = LyricsWidgetState.Mode.UNSYNCED)
    }
    val sorted = timed.sortedBy { it.startMs }

    val now = timeline.current - offsetMs
    val index = if (now <= 0L) -1 else sorted.activeIndexAt(now)

    val previous =
        if (index > 0) sorted.subList(0, index).lastOrNull { it.text.isNotEmpty() }?.text else null
    val next =
        sorted.subList(index + 1, sorted.size).firstOrNull { it.text.isNotEmpty() }?.text
    // Before the first line, or inside an instrumental gap (blank line): show a note, not nothing.
    val current =
        if (index < 0) NOTE else sorted[index].text.ifEmpty { NOTE }

    return base.copy(
        mode = LyricsWidgetState.Mode.SYNCED,
        previous = previous,
        current = current,
        next = next,
    )
}
