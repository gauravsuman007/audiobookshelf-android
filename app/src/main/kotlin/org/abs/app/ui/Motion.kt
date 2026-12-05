package org.abs.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween

/** One set of timings, so everything moves alike. */
object Motion {
    const val PAGE = 350
    const val SHEET = 380
    const val QUICK = 220

    /** Quick to start and long to settle, like a system page push. */
    val easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
    fun <T> page() = tween<T>(PAGE, easing = easing)
    fun <T> sheet() = tween<T>(SHEET, easing = easing)
    fun <T> quick() = tween<T>(QUICK, easing = easing)
}

private typealias Scope<T> = AnimatedContentTransitionScope<T>

/** The new page covers the old one from the trailing edge; the old one drifts a third of the way. */
fun <T> Scope<T>.pushEnter(): EnterTransition = slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, Motion.page())
fun <T> Scope<T>.pushExit(): ExitTransition = slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Start, Motion.page()) { it * 3 / 10 }
fun <T> Scope<T>.popEnter(): EnterTransition = slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.End, Motion.page()) { it * 3 / 10 }
fun <T> Scope<T>.popExit(): ExitTransition = slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, Motion.page())
