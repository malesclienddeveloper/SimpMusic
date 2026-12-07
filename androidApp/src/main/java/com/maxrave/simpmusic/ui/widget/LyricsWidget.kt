package com.maxrave.simpmusic.ui.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.maxrave.common.Config
import com.maxrave.simpmusic.MainActivity
import com.maxrave.simpmusic.R
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named

/**
 * Home screen widget that shows the lyric line being sung, with the line before and after it.
 *
 * It re-renders only when the sung line changes (see [LyricsWidgetState]), never per playback
 * tick, which is what keeps a live widget affordable. Tapping it opens the app.
 */
class LyricsWidget :
    GlanceAppWidget(),
    KoinComponent {
    // Exact: the layout adapts to the granted size (one line when short, three when tall).
    override val sizeMode: SizeMode = SizeMode.Exact

    private val sharedViewModel by inject<SharedViewModel>()
    private val serviceScope by inject<CoroutineScope>(named(Config.SERVICE_SCOPE))

    private fun stateFlow(): Flow<LyricsWidgetState> =
        combine(
            sharedViewModel.nowPlayingScreenData,
            sharedViewModel.timeline,
            sharedViewModel.getLyricsOffsetMs(),
        ) { screen, timeline, offsetMs ->
            buildLyricsWidgetState(screen, timeline, offsetMs)
        }.distinctUntilChanged()

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        ensureWatcher(context)

        provideContent {
            GlanceTheme {
                val state by remember { stateFlow() }.collectAsState(initial = LyricsWidgetState.EMPTY)
                Content(context, state)
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Content(
        context: Context,
        state: LyricsWidgetState,
    ) {
        val compact = LocalSize.current.height < 100.dp
        val white = ColorProvider(Color.White)
        val dim = ColorProvider(Color.White.copy(alpha = 0.45f))
        val soft = ColorProvider(Color.White.copy(alpha = 0.65f))

        Column(
            modifier =
                GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(Color(0xFF121212)))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .clickable(actionStartActivity<MainActivity>(), rippleOverride = R.drawable.no_ripple),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.Start,
        ) {
            when (state.mode) {
                LyricsWidgetState.Mode.NO_SONG ->
                    Message(context.getString(R.string.widget_lyrics_no_song), soft)
                LyricsWidgetState.Mode.NO_LYRICS ->
                    Message(context.getString(R.string.widget_lyrics_none), soft, state)
                LyricsWidgetState.Mode.UNSYNCED ->
                    Message(context.getString(R.string.widget_lyrics_unsynced), soft, state)
                LyricsWidgetState.Mode.SYNCED -> {
                    if (!compact) {
                        Text(
                            text = listOf(state.title, state.artist).filter { it.isNotBlank() }.joinToString(" · "),
                            style = TextStyle(color = dim, fontSize = 11.sp),
                            maxLines = 1,
                            modifier = GlanceModifier.fillMaxWidth(),
                        )
                        Spacer(GlanceModifier.height(6.dp))
                        state.previous?.let {
                            Text(
                                text = it,
                                style = TextStyle(color = dim, fontSize = 13.sp, textAlign = TextAlign.Start),
                                maxLines = 1,
                                modifier = GlanceModifier.fillMaxWidth(),
                            )
                            Spacer(GlanceModifier.height(4.dp))
                        }
                    }
                    Text(
                        text = state.current.orEmpty(),
                        style =
                            TextStyle(
                                color = white,
                                fontSize = if (compact) 16.sp else 19.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Start,
                            ),
                        maxLines = if (compact) 2 else 3,
                        modifier = GlanceModifier.fillMaxWidth(),
                    )
                    if (!compact) {
                        state.next?.let {
                            Spacer(GlanceModifier.height(4.dp))
                            Text(
                                text = it,
                                style = TextStyle(color = soft, fontSize = 13.sp, textAlign = TextAlign.Start),
                                maxLines = 1,
                                modifier = GlanceModifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Message(
        text: String,
        color: ColorProvider,
        state: LyricsWidgetState? = null,
    ) {
        state?.takeIf { it.title.isNotBlank() }?.let {
            Text(
                text = it.title,
                style = TextStyle(color = ColorProvider(Color.White), fontSize = 15.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
                modifier = GlanceModifier.fillMaxWidth(),
            )
            Spacer(GlanceModifier.height(4.dp))
        }
        Text(
            text = text,
            style = TextStyle(color = color, fontSize = 13.sp),
            maxLines = 2,
            modifier = GlanceModifier.fillMaxWidth(),
        )
    }

    /**
     * One collector for the whole process (not one per provideGlance call): it pushes a new
     * render to every placed widget each time the state changes, and stops itself once the last
     * widget is removed. A later provideGlance (widget added again) restarts it.
     */
    private fun ensureWatcher(context: Context) {
        synchronized(LOCK) {
            if (watcher?.isActive == true) return
            watcher =
                serviceScope.launch {
                    stateFlow().collect {
                        val ids = GlanceAppWidgetManager(context).getGlanceIds(LyricsWidget::class.java)
                        if (ids.isEmpty()) {
                            synchronized(LOCK) { watcher = null }
                            throw kotlinx.coroutines.CancellationException("No lyrics widgets left")
                        }
                        ids.forEach { update(context, it) }
                    }
                }
        }
    }

    private companion object {
        val LOCK = Any()

        @Volatile
        var watcher: Job? = null
    }
}
