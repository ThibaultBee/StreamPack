/*
 * Copyright (C) 2026 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.util.Size
import io.github.thibaultbee.streampack.core.elements.sources.video.DefaultSourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.isRotationPortrait
import io.github.thibaultbee.streampack.core.elements.utils.extensions.landscapize
import io.github.thibaultbee.streampack.core.elements.utils.extensions.portraitize
import io.github.thibaultbee.streampack.core.elements.utils.extensions.scaleDownToFill
import io.github.thibaultbee.streampack.core.elements.utils.extensions.screenRect
import io.github.thibaultbee.streampack.core.elements.utils.extensions.size
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Follows the size of the content that a media projection captures.
 *
 * It follows the screen until the system gives the size of the captured content with
 * [onCapturedContentResize] (Android 14+, once the capture has started).
 *
 * @param context The context
 * @param overrideRotation The rotation to force, or null to follow the device
 */
internal class ScreenInfoMonitor(
    private val context: Context,
    @RotationValue private val overrideRotation: Int?
) {
    /**
     * The size of the captured content: the screen or a single app. Null until the system gives it.
     */
    @Volatile
    private var capturedContentSize: Size? = null

    /**
     * The latest screen info.
     */
    val infoFlow: StateFlow<ScreenInfoProvider>
        field = MutableStateFlow(readInfo())

    private val configurationCallback = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            updateInfo()
        }

        @Suppress("DEPRECATION")
        override fun onLowMemory() = Unit
    }

    init {
        context.registerComponentCallbacks(configurationCallback)
    }

    /**
     * To call when the system gives the size of the captured content. From then on, the screen size
     * is ignored: a single app can be smaller than the screen.
     */
    fun onCapturedContentResize(size: Size) {
        capturedContentSize = size
        updateInfo()
    }

    /**
     * Stops following the screen.
     */
    fun release() {
        context.unregisterComponentCallbacks(configurationCallback)
    }

    private fun updateInfo() {
        // The info is read again if another thread updates it meanwhile
        infoFlow.update { readInfo() }
    }

    private fun readInfo(): ScreenInfoProvider {
        val contentSize = capturedContentSize ?: context.screenRect.size
        return ScreenInfoProvider(
            when {
                overrideRotation == null -> contentSize
                context.isRotationPortrait(overrideRotation) -> contentSize.portraitize
                else -> contentSize.landscapize
            }
        )
    }
}

/**
 * The info of a captured screen. It never changes: a new size is a new info.
 */
internal data class ScreenInfoProvider(val screenSize: Size) : DefaultSourceInfoProvider() {
    override fun getSurfaceSize(targetResolution: Size) =
        screenSize.scaleDownToFill(targetResolution)
}
