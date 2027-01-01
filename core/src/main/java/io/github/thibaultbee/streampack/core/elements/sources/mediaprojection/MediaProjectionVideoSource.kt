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
import io.github.thibaultbee.streampack.core.elements.sources.video.IReplaceableSurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.IResizableSurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.ISurfaceOutputReplacer
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.densityDpi
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.utils.HandlerThreadExecutor
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
    @RotationValue overrideRotation: Int? = null,
) : IVideoSourceInternal, IReplaceableSurfaceSourceInternal, IResizableSurfaceSourceInternal,
    IMediaProjectionSource {
    override val timebase = Timebase.UPTIME

    /**
     * Gives the latest screen info. [infoProvider] follows it, once the output is replaced.
     */
    private val screenInfoMonitor = ScreenInfoMonitor(context, overrideRotation)

    /**
     * The screen info the output surface has been created for. It only changes without an output, or
     * together with the output.
     */
    @Volatile
    override var infoProvider: ScreenInfoProvider = screenInfoMonitor.infoFlow.value
        private set

    override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    /**
     * The last configured resolution. The screen is scaled down to what it needs.
     */
    private var targetResolution: Size? = null

    private var outputSurface: Surface? = null

    /**
     * The size of [outputSurface]. The virtual display always has the same size.
     */
    private var outputSize: Size? = null

    @Volatile
    override var outputReplacer: ISurfaceOutputReplacer? = null

    private val coroutineScope =
        CoroutineScope(handlerThreadExecutor.handler.asCoroutineDispatcher())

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

            stop()
        }
    }

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            Logger.i(TAG, "Media projection stopped")

            // The projection can't be restarted: a new authorization is needed
            stop(SourceState.Interrupted(SourceState.Reason.REVOKED))
        }

        // Only called on Android 14+
        override fun onCapturedContentResize(width: Int, height: Int) {
            super.onCapturedContentResize(width, height)
            Logger.i(TAG, "Captured content resized to ${width}x$height")

            // The virtual display is not resized here: it must change together with its surface
            screenInfoMonitor.onCapturedContentResize(Size(width, height))
        }
    }

    init {
        // Registered for the source lifetime: a revocation while idle is reported too.
        // Since Android 14, it must be registered before creating the virtual display.
        mediaProjection.registerCallback(mediaProjectionCallback, handlerThreadExecutor.handler)

        // Followed for the source lifetime: the screen can rotate before the stream starts.
        coroutineScope.launch {
            screenInfoMonitor.infoFlow.collect { screenInfo ->
                try {
                    followScreen(screenInfo)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Logger.e(
                        TAG,
                        "Failed to follow the screen size for ${screenInfo.screenSize}",
                        t
                    )
                }
            }
        }
    }

    /**
     * Moves the virtual display to a new output surface if the screen has changed.
     */
    private suspend fun followScreen(screenInfo: ScreenInfoProvider) {
        if (screenInfo == infoProvider) {
            return
        }
        outputReplacer?.replaceOutput(screenInfo) { newSurface, newSize ->
            Logger.i(TAG, "Screen size changed to ${screenInfo.screenSize}")
            switchOutput(newSurface, newSize)
            infoProvider = screenInfo
        }
    }

    /**
     * Moves the virtual display to another surface. It is not created again: since Android 14, it
     * can only be created once.
     *
     * If it fails, the virtual display goes back to the previous surface.
     */
    private fun switchOutput(newSurface: Surface, newSize: Size) =
        synchronized(virtualDisplayLock) {
            try {
                virtualDisplay?.moveTo(newSurface, newSize)
            } catch (t: Throwable) {
                try {
                    outputSize?.let { virtualDisplay?.moveTo(outputSurface, it) }
                } catch (restoreError: Throwable) {
                    t.addSuppressed(restoreError)
                    stop()
                }
                throw t
            }
            outputSurface = newSurface
            outputSize = newSize
        }

    private fun VirtualDisplay.moveTo(newSurface: Surface?, newSize: Size) {
        // Detached while it is resized: no frame of the new size in the previous surface
        surface = null
        resize(newSize.width, newSize.height, context.densityDpi)
        surface = newSurface
    }

    override suspend fun getOutput() = outputSurface

    override suspend fun setOutput(surface: Surface) {
        outputSurface = surface
        outputSize = surfaceSize()
    }

    /**
     * The size of an output surface created for the last configuration.
     */
    private fun surfaceSize() =
        targetResolution?.let { infoProvider.getSurfaceSize(it) } ?: infoProvider.screenSize

    override suspend fun resize(resolution: Size, surface: Surface) {
        switchOutput(surface, infoProvider.getSurfaceSize(resolution))
        targetResolution = resolution
    }

    override suspend fun resetOutput() {
        stopStream()
        outputSurface = null
    }

    override suspend fun configure(config: VideoSourceConfig) {
        // Without an output, followScreen can't update the info: take the latest one for the output
        // about to be created. With an output, the info only changes together with it.
        if (outputSurface == null) {
            infoProvider = screenInfoMonitor.infoFlow.value
        }
        targetResolution = config.resolution
    }

    override suspend fun startStream() {
        stateFlow.value = SourceState.Starting
        try {
            createVirtualDisplay()
        } catch (t: Throwable) {
            stateFlow.compareAndSet(SourceState.Starting, SourceState.Idle)
            throw t
        }
        stateFlow.compareAndSet(SourceState.Starting, SourceState.Streaming)
    }

    private fun createVirtualDisplay() {
        val size = outputSize ?: surfaceSize()

        synchronized(virtualDisplayLock) {
            virtualDisplay = mediaProjection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                size.width,
                size.height,
                context.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                outputSurface,
                virtualDisplayCallback,
                handlerThreadExecutor.handler
            )
        }
    }

    override suspend fun stopStream() {
        stop()
    }

    /**
     * @param interruptedState the state to set, or null for a normal stop
     */
    private fun stop(interruptedState: SourceState? = null) {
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
        coroutineScope.cancel()
        screenInfoMonitor.release()
        stop()
        try {
            mediaProjection.unregisterCallback(mediaProjectionCallback)
        } catch (t: Throwable) {
            Logger.w(TAG, "Failed to unregister media projection callback: $t")
        }
        handlerThreadExecutor.quit()
    }

    companion object {
        private const val TAG = "MediaProjectionVideo"

        private const val VIRTUAL_DISPLAY_NAME = "StreamPackScreenSource"

        private val PAUSED = SourceState.Interrupted(SourceState.Reason.PAUSED)
    }
}
