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
import io.github.thibaultbee.streampack.core.elements.utils.extensions.scaleDownToFill
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Video source that streams a [Bitmap].
 *
 * A bitmap larger than what the outputs need is scaled down once, instead of being drawn at its full
 * size for each frame. It is never scaled up.
 */
// TODO: move to coroutines instead of ExecutorService
@OptIn(InternalStreamPackApi::class)
internal class BitmapSource(override val bitmap: Bitmap) : AbstractPreviewableSource(),
    IVideoSourceInternal,
    IResizableSurfaceSourceInternal,
    IBitmapSource {
    override val timebase = Timebase.UPTIME
    override val infoProvider: ISourceInfoProvider = SourceInfoProvider()

    private var videoSourceConfig: VideoSourceConfig? = null

    /**
     * The bitmap drawn into the output: [bitmap], or a smaller copy. It has the size of the output
     * surface.
     */
    @Volatile
    private var outputBitmap: Bitmap = bitmap

    @Volatile
    private var outputSurface: Surface? = null
    private var previewSurface: Surface? = null

    private val outputExecutor = Executors.newSingleThreadScheduledExecutor()
    private var outputScheduler: Future<*>? = null

    private val previewExecutor = Executors.newSingleThreadScheduledExecutor()
    private var previewScheduler: Future<*>? = null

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
        previewScheduler = previewExecutor.scheduleWithFixedDelay(
            ::drawPreview,
            0,
            1000, // 1 frame per second. We don't need more for preview.
            TimeUnit.MILLISECONDS
        )
    }

    override suspend fun stopPreview() {
        previewScheduler?.cancel(true)
        isPreviewingFlow.emit(false)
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

        // On the drawing thread: a drawing in progress into the previous surface ends first
        withContext(Dispatchers.IO) {
            outputExecutor.submit {
                outputBitmap = resizedBitmap
                outputSurface = surface
            }.get()
        }
        videoSourceConfig = config.copy(resolution = resolution)
    }

    private fun scaleBitmap(targetResolution: Size): Bitmap {
        val size = infoProvider.getSurfaceSize(targetResolution)
        return if ((size.width == bitmap.width) && (size.height == bitmap.height)) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, size.width, size.height, true)
        }
    }

    override suspend fun startStream() {
        val sourceConfig =
            requireNotNull(videoSourceConfig) { "Video source must be configured before starting stream" }
        requireNotNull(outputSurface) { "Output surface must be set before starting stream" }

        stateFlow.value = SourceState.Streaming
        outputScheduler = outputExecutor.scheduleWithFixedDelay(
            ::drawOutput,
            0,
            1000 / sourceConfig.fps.toLong(),
            TimeUnit.MILLISECONDS
        )
    }

    override suspend fun stopStream() {
        outputScheduler?.cancel(true)
        stateFlow.setStopped()
    }

    override suspend fun release() {
        outputExecutor.shutdown()
        previewExecutor.shutdown()
    }

    private fun drawOutput() {
        outputSurface?.let {
            val canvas = it.lockCanvas(null)
            canvas.drawBitmap(outputBitmap, 0f, 0f, null)
            it.unlockCanvasAndPost(canvas)
        }
    }

    private fun drawPreview() {
        previewSurface?.let {
            val canvas = it.lockCanvas(null)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            it.unlockCanvasAndPost(canvas)
        }
    }

    private inner class SourceInfoProvider : DefaultSourceInfoProvider(rotationDegrees = 0) {
        override fun getSurfaceSize(targetResolution: Size) =
            Size(bitmap.width, bitmap.height).scaleDownToFill(targetResolution)
    }
}