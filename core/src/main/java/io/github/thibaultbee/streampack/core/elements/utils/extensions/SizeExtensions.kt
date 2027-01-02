/*
 * Copyright (C) 2023 Thibault B.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.thibaultbee.streampack.core.elements.utils.extensions

import android.content.Context
import android.util.Size
import androidx.annotation.IntRange
import io.github.thibaultbee.streampack.core.elements.processing.video.utils.extensions.is90or270
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Gets the size in landscape orientation: the largest dimension as width and the smallest as height.
 *
 * @return the size in landscape orientation.
 */
val Size.landscapize: Size
    get() = Size(max(width, height), min(width, height))

/**
 * Gets the size in portrait orientation: the smallest dimension as width and the largest as height.
 *
 * @return the size in portrait orientation.
 */
val Size.portraitize: Size
    get() = Size(min(width, height), max(width, height))

/**
 * Whether the size is in portrait orientation.
 */
val Size.isPortrait: Boolean
    get() = width < height

/**
 * Whether the size is in landscape orientation.
 */
val Size.isLandscape: Boolean
    get() = !isPortrait

/**
 * The number of pixels: width x height.
 */
internal val Size.numOfPixels: Long
    get() = width.toLong() * height

/**
 * Scales the size down to what is needed to fill [resolution], in landscape and in portrait, without
 * scaling the content up. The ratio is kept and the size is never scaled up.
 *
 * @param resolution the resolution to fill
 * @return the scaled down size, or this size if it is not larger than needed
 */
internal fun Size.scaleDownToFill(resolution: Size): Size {
    val targetSide = max(resolution.width, resolution.height)
    val smallestSide = min(width, height)
    return if (targetSide >= smallestSide) {
        this
    } else {
        Size(
            (width.toLong() * targetSide / smallestSide).toInt(),
            (height.toLong() * targetSide / smallestSide).toInt()
        )
    }
}

/**
 * Reverses width and height for a [Size].
 *
 * @param size the size to reverse
 * @return reversed size
 */
val Size.reverse: Size
    get() = Size(height, width)

/**
 * Rotates a [Size] according to the rotation degrees.
 *
 * @param rotationDegrees the rotation degrees
 * @return rotated size
 * @throws IllegalArgumentException if the rotation degrees is not a multiple of 90
 */
fun Size.rotate(@IntRange(from = 0, to = 359) rotationDegrees: Int): Size {
    require(rotationDegrees.is90Multiple) { "Invalid rotation degrees: $rotationDegrees" }
    return if (rotationDegrees.within360.is90or270) reverse else this
}

/**
 * Rotates a [Size] according to device natural orientation.
 */
fun Size.rotateFromNaturalOrientation(
    context: Context,
    @IntRange(from = 0, to = 359) rotationDegrees: Int
): Size {
    return if (context.isRotationDegreesPortrait(rotationDegrees)) {
        portraitize
    } else {
        landscapize
    }
}

/**
 * Find the closest size to the given size in a list of sizes.
 */
fun List<Size>.closestTo(size: Size): Size =
    this.minBy { abs((it.width * it.height) - (size.width * size.height)) }