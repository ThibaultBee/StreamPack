/*
 * Copyright (C) 2021 Thibault B.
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

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.setStopped
import io.github.thibaultbee.streampack.core.elements.sources.video.DefaultSourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.ISourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.ISurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.densityDpi
import io.github.thibaultbee.streampack.core.elements.utils.extensions.isRotationPortrait
import io.github.thibaultbee.streampack.core.elements.utils.extensions.landscapize
import io.github.thibaultbee.streampack.core.elements.utils.extensions.portraitize
import io.github.thibaultbee.streampack.core.elements.utils.extensions.screenRect
import io.github.thibaultbee.streampack.core.elements.utils.extensions.size
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.utils.HandlerThreadExecutor
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The [MediaProjectionVideoSource] class is an implementation of [IVideoSourceInternal] that
 * captures the screen.
 *
 * @param mediaProjection The media projection
 * @param handlerThreadExecutor The thread for the virtual display and media projection callbacks
 * @param overrideRotation The rotation to force, or null to follow the device
 */
@OptIn(InternalStreamPackApi::class)
internal class MediaProjectionVideoSource(
    private val context: Context,
    override val mediaProjection: MediaProjection,
    private val handlerThreadExecutor: HandlerThreadExecutor,
    @RotationValue private val overrideRotation: Int? = null,
) : IVideoSourceInternal, ISurfaceSourceInternal, IMediaProjectionSource {
    override val timebase = Timebase.UPTIME
    override val infoProviderFlow =
        MutableStateFlow(
            FullScreenInfoProvider(
                context,
                overrideRotation
            ) as ISourceInfoProvider
        ).asStateFlow()

    override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    private var outputSurface: Surface? = null

    private val virtualDisplayLock = Any()
    private var virtualDisplay: VirtualDisplay? = null

    private val virtualDisplayCallback = object : VirtualDisplay.Callback() {
        override fun onPaused() {
            super.onPaused()
            Logger.i(TAG, "Virtual display paused")
            stateFlow.compareAndSet(SourceState.Streaming, PAUSED)
        }

        override fun onResumed() {
            super.onResumed()
            Logger.i(TAG, "Virtual display resumed")
            stateFlow.compareAndSet(PAUSED, SourceState.Streaming)
        }

        override fun onStopped() {
            super.onStopped()
            Logger.i(TAG, "Virtual display stopped")

            stop(null)
        }
    }

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            Logger.i(TAG, "Media projection stopped")

            // The projection can't be restarted: a new authorization is needed
            stop(SourceState.Interrupted(SourceState.Reason.REVOKED))
        }
    }

    init {
        // Registered for the source lifetime: a revocation while idle is reported too.
        // Since Android 14, it must be registered before creating the virtual display.
        mediaProjection.registerCallback(mediaProjectionCallback, handlerThreadExecutor.handler)
    }

    override suspend fun getOutput() = outputSurface
    override suspend fun setOutput(surface: Surface) {
        outputSurface = surface
    }

    override suspend fun resetOutput() {
        stopStream()
        outputSurface = null
    }

    override suspend fun configure(config: VideoSourceConfig) = Unit

    override suspend fun startStream() {
        stateFlow.value = SourceState.Starting
        try {
            startStreamImpl()
        } catch (t: Throwable) {
            stateFlow.compareAndSet(SourceState.Starting, SourceState.Idle)
            throw t
        }
        stateFlow.compareAndSet(SourceState.Starting, SourceState.Streaming)
    }

    private fun startStreamImpl() {
        val screenSize = getMediaProjectionSurfaceSize()

        synchronized(virtualDisplayLock) {
            virtualDisplay = mediaProjection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                screenSize.width,
                screenSize.height,
                context.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                outputSurface,
                virtualDisplayCallback,
                handlerThreadExecutor.handler
            )
        }
    }

    override suspend fun stopStream() {
        stop(null)
    }

    /**
     * @param interruptedState the state to set, or null for a normal stop
     */
    private fun stop(interruptedState: SourceState?) {
        synchronized(virtualDisplayLock) {
            virtualDisplay?.release()
            virtualDisplay = null
        }

        if (interruptedState != null) {
            stateFlow.value = interruptedState
        } else {
            stateFlow.setStopped()
        }
    }

    override suspend fun release() {
        stop(null)
        try {
            mediaProjection.unregisterCallback(mediaProjectionCallback)
        } catch (t: Throwable) {
            Logger.w(TAG, "Failed to unregister media projection callback: $t")
        }
        handlerThreadExecutor.quit()
    }

    private fun getMediaProjectionSurfaceSize(): Size {
        val screenSize = context.screenRect.size
        return if (overrideRotation != null) {
            if (context.isRotationPortrait(overrideRotation)) {
                screenSize.portraitize
            } else {
                screenSize.landscapize
            }
        } else {
            screenSize
        }
    }

    private inner class FullScreenInfoProvider(
        private val context: Context,
        @RotationValue private val overrideRotation: Int? = null,
    ) :
        DefaultSourceInfoProvider() {
        override fun getSurfaceSize(targetResolution: Size): Size {
            return getMediaProjectionSurfaceSize()
        }
    }

    companion object {
        private const val TAG = "MediaProjectionVideo"

        private const val VIRTUAL_DISPLAY_NAME = "StreamPackScreenSource"

        private val PAUSED = SourceState.Interrupted(SourceState.Reason.PAUSED)
    }
}
