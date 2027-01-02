/*
 * Copyright (C) 2025 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.sources.bitmap

import android.graphics.Bitmap
import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.setStopped
import io.github.thibaultbee.streampack.core.elements.sources.video.AbstractPreviewableSource
import io.github.thibaultbee.streampack.core.elements.sources.video.DefaultSourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.IResizableSurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.ISourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.CoroutineScheduler
import io.github.thibaultbee.streampack.core.elements.utils.extensions.scaleDownToFill
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import androidx.core.graphics.scale

/**
 * Video source that streams a [Bitmap].
 *
 * A bitmap larger than what the outputs need is scaled down once, instead of being drawn at its full
 * size for each frame. It is never scaled up.
 *
 * @param bitmap the bitmap to stream
 * @param drawingDispatcher the dispatcher to draw on. A draw can block until a buffer is available.
 */
@OptIn(InternalStreamPackApi::class)
internal class BitmapSource(
    override val bitmap: Bitmap,
    private val drawingDispatcher: CoroutineDispatcher
) : AbstractPreviewableSource(),
    IVideoSourceInternal,
    IResizableSurfaceSourceInternal,
    IBitmapSource {
    override val timebase = Timebase.UPTIME
    override val infoProvider: ISourceInfoProvider = SourceInfoProvider()

    private var videoSourceConfig: VideoSourceConfig? = null

    /**
     * Held while a frame is drawn into the output. [resize] takes it to wait for a draw in progress.
     */
    private val outputMutex = Mutex()

    /**
     * The bitmap drawn into the output: [bitmap], or a smaller copy. It has the size of the output
     * surface.
     */
    @Volatile
    private var outputBitmap: Bitmap = bitmap

    @Volatile
    private var outputSurface: Surface? = null

    @Volatile
    private var previewSurface: Surface? = null

    private var outputScheduler: CoroutineScheduler? = null

    // 1 frame per second. We don't need more for preview.
    private val previewScheduler =
        CoroutineScheduler(1.seconds, drawingDispatcher, initialDelay = Duration.ZERO) {
            previewSurface?.draw(bitmap)
        }

    override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    override val isPreviewingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /**
     * Gets the size of the bitmap.
     */
    override fun <T> getPreviewSize(targetSize: Size, targetClass: Class<T>): Size {
        return Size(bitmap.width, bitmap.height)
    }

    override suspend fun hasPreview() = previewSurface != null

    override suspend fun setPreview(surface: Surface) {
        previewSurface = surface
    }

    override suspend fun startPreview() {
        requireNotNull(previewSurface) { "Preview surface must be set before starting preview" }

        isPreviewingFlow.emit(true)
        previewScheduler.start()
    }

    override suspend fun stopPreview() {
        try {
            previewScheduler.stopAndJoin()
        } finally {
            isPreviewingFlow.emit(false)
        }
    }

    override suspend fun resetPreviewImpl() {
        stopPreview()
        previewSurface = null
    }

    override suspend fun getOutput(): Surface? = outputSurface
    override suspend fun setOutput(surface: Surface) {
        outputSurface = surface
    }

    override suspend fun resetOutputImpl() {
        stopStream()
        outputSurface = null
    }

    override suspend fun configure(config: VideoSourceConfig) {
        require(!config.dynamicRangeProfile.isHdr) {
            "Bitmap source does not support HDR"
        }
        outputBitmap = scaleBitmap(config.resolution)
        videoSourceConfig = config
    }

    override suspend fun resize(resolution: Size, surface: Surface) {
        val config = requireNotNull(videoSourceConfig) { "Video source is not configured" }
        val resizedBitmap = scaleBitmap(resolution)

        // A draw in progress into the previous surface ends first
        outputMutex.withLock {
            outputBitmap = resizedBitmap
            outputSurface = surface
        }
        videoSourceConfig = config.copy(resolution = resolution)
    }

    private fun scaleBitmap(targetResolution: Size): Bitmap {
        val size = infoProvider.getSurfaceSize(targetResolution)
        return if ((size.width == bitmap.width) && (size.height == bitmap.height)) {
            bitmap
        } else {
            bitmap.scale(size.width, size.height)
        }
    }

    override suspend fun startStream() {
        val sourceConfig =
            requireNotNull(videoSourceConfig) { "Video source must be configured before starting stream" }
        requireNotNull(outputSurface) { "Output surface must be set before starting stream" }

        stateFlow.value = SourceState.Streaming
        outputScheduler?.stop()
        outputScheduler = CoroutineScheduler(
            1.seconds / sourceConfig.fps,
            drawingDispatcher,
            initialDelay = Duration.ZERO
        ) {
            outputMutex.withLock {
                outputSurface?.draw(outputBitmap)
            }
        }.also { it.start() }
    }

    override suspend fun stopStream() {
        try {
            outputScheduler?.stopAndJoin()
        } finally {
            stateFlow.setStopped()
        }
    }

    override suspend fun release() {
        outputScheduler?.stop()
        previewScheduler.stop()
    }

    /**
     * Draws [bitmap]. A frame that can't be drawn is skipped.
     */
    private fun Surface.draw(bitmap: Bitmap) {
        try {
            val canvas = lockCanvas(null)
            try {
                canvas.drawBitmap(bitmap, 0f, 0f, null)
            } finally {
                unlockCanvasAndPost(canvas)
            }
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't draw the bitmap: ${t.message}")
        }
    }

    private inner class SourceInfoProvider : DefaultSourceInfoProvider(rotationDegrees = 0) {
        override fun getSurfaceSize(targetResolution: Size) =
            Size(bitmap.width, bitmap.height).scaleDownToFill(targetResolution)
    }

    private companion object {
        private const val TAG = "BitmapSource"
    }
}