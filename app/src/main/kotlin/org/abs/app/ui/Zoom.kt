@file:OptIn(ExperimentalSharedTransitionApi::class)

package org.abs.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/** The layout in which a cover can grow into a page and shrink back, as on iOS. */
val LocalShared = staticCompositionLocalOf<SharedTransitionScope?> { null }
/** The page or player panel that is appearing or leaving. */
val LocalScreen = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Remembers which picture was tapped, so that the page it opens grows out of it. */
object Zoom {
    private var tapped: String? = null
    private var at = 0L
    private val opened = HashMap<String, String>()

    fun tap(token: String) { tapped = token; at = android.os.SystemClock.uptimeMillis() }

    /** Called as a page arrives. A tap that opened nothing is forgotten after a moment. */
    fun claim(entry: String): String? {
        tapped?.let { if (android.os.SystemClock.uptimeMillis() - at < 400) opened[entry] = it; tapped = null }
        return opened[entry]
    }

    fun of(entry: String): String? = opened[entry]
}

class ZoomSource(val modifier: Modifier, val tap: () -> Unit)

private val bounds = BoundsTransform { _: Rect, _: Rect -> spring(dampingRatio = 0.86f, stiffness = 320f, visibilityThreshold = Rect(1f, 1f, 1f, 1f)) }

@Composable
fun zoomSource(): ZoomSource {
    val token = rememberSaveable { java.util.UUID.randomUUID().toString() }
    return ZoomSource(Modifier.zoomBounds(token, 12, ContentScale.Crop)) { Zoom.tap(token) }
}

/** Ties together two things that share [key]; one turns into the other. */
@Composable
fun Modifier.zoomBounds(key: String?, corner: Int, scale: ContentScale = ContentScale.FillWidth): Modifier {
    val shared = LocalShared.current
    val screen = LocalScreen.current
    if (key == null || shared == null || screen == null) return this
    return with(shared) {
        this@zoomBounds.sharedBounds(
            rememberSharedContentState(key), screen,
            enter = fadeIn(Motion.quick()), exit = fadeOut(Motion.quick()),
            boundsTransform = bounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(scale, Alignment.TopCenter),
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(corner.dp)),
        )
    }
}
