package org.abs.app.ui

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.media3.cast.MediaRouteButton
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
@Composable fun CastButton() = MediaRouteButton()
