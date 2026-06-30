package com.kai.esphome.ui

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Fullscreen video overlay — shows whatever [player] is rendering (a camera
 * stream pushed via media_player.play_media). Mirrors the visualizer/slideshow
 * overlay pattern: full-screen black background, tap anywhere to dismiss.
 *
 * The player itself is owned by [com.kai.esphome.feature.media.MediaPlayerEntity];
 * this view only binds a [PlayerView] surface to it. We deliberately don't
 * release the player here — the entity manages its lifecycle.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoScreen(
    player: ExoPlayer,
    onDismiss: () -> Unit,
) {
    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onDismiss() })
            },
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setKeepContentOnPlayerReset(true)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                this.player = player
            }
        },
        update = { view -> view.player = player },
        onReset = { view -> view.player = null },
    )
}
