package dev.holdmytrack.android.ui

import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.displayCutout
import androidx.core.view.WindowInsetsCompat.Type.navigationBars
import kotlin.math.max

/** What a landscape phone's navigation bar or camera cutout takes off the window's left and right. */
fun WindowInsetsCompat.sides(): Insets = sidesOf(getInsets(navigationBars()), getInsets(displayCutout()))

/** These insets with [sides] taken out, for the views inside one padded clear of them. */
fun WindowInsetsCompat.withoutSides(): WindowInsetsCompat = WindowInsetsCompat.Builder(this)
    .setInsets(navigationBars(), topAndBottom(getInsets(navigationBars())))
    .setInsets(displayCutout(), topAndBottom(getInsets(displayCutout())))
    .build()

/** The left and right a view keeps clear of: at each, the wider of the [navigation] bar and the [cutout]. */
fun sidesOf(navigation: Insets, cutout: Insets): Insets =
    Insets.of(max(navigation.left, cutout.left), 0, max(navigation.right, cutout.right), 0)

/** [insets] with no left or right. */
fun topAndBottom(insets: Insets): Insets = Insets.of(0, insets.top, 0, insets.bottom)

/** The left edge of something [width] wide centred on [center], kept within [start]..[end], or at
 *  [start] where it doesn't fit. */
fun centredWithin(center: Float, width: Float, start: Float, end: Float): Float =
    (center - width / 2).coerceIn(start, (end - width).coerceAtLeast(start))