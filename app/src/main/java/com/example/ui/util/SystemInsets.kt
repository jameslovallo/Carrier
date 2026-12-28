package com.example.ui.util

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp

/**
 * Top inset clearing the status bar, display cutout, and any system caption/drag handle.
 */
@Composable
fun systemTopInset(): Dp =
    WindowInsets.systemBars.union(WindowInsets.displayCutout)
        .asPaddingValues()
        .calculateTopPadding()

/**
 * Bottom inset clearing navigation bars and the system gesture handle.
 */
@Composable
fun systemBottomInset(): Dp =
    WindowInsets.systemBars.union(WindowInsets.displayCutout)
        .asPaddingValues()
        .calculateBottomPadding()
