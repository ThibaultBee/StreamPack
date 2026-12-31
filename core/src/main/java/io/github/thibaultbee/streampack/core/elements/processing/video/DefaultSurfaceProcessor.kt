/*
 * Copyright 2022 The Android Open Source Project
 * Copyright 2024 Thibault B.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.thibaultbee.streampack.core.elements.processing.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface
import androidx.annotation.IntRange
import io.github.thibaultbee.streampack.core.elements.interfaces.ISnapshotable
import io.github.thibaultbee.streampack.core.elements.processing.video.outputs.ISurfaceOutput
import io.github.thibaultbee.streampack.core.elements.processing.video.outputs.SurfaceOutput
import io.github.thibaultbee.streampack.core.elements.processing.video.utils.GLUtils
import io.github.thibaultbee.streampack.core.elements.processing.video.utils.extensions.preRotate
import io.github.thibaultbee.streampack.core.elements.processing.video.utils.extensions.preVerticalFlip
import io.github.thibaultbee.streampack.core.elements.utils.av.video.DynamicRangeProfile
import io.github.thibaultbee.streampack.core.elements.utils.extensions.rotate
import io.github.thibaultbee.streampack.core.elements.utils.time.TimeUtils
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.elements.utils.time.VideoTimebaseConverter
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_GL
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.utils.HandlerThreadExecutor
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Default [ISurfaceProcessorInternal] implementation.
 *
 * Every state (renderer, inputs, outputs, pending snapshots) is only accessed from the GL thread.
 * Public functions switch to the GL thread with [withContext] and return once the operation has
 * been applied.
 */
@OptIn(InternalStreamPackApi::class)
private class DefaultSurfaceProcessor(
    private val dynamicRangeProfile: DynamicRangeProfile,
    private val glThread: HandlerThreadExecutor,
) : ISurfaceProcessorInternal, SurfaceTexture.OnFrameAvailableListener, ISnapshotable {
    @Volatile
    override var isMuted: Boolean = false

    private val renderer = OpenGlRenderer()

    private val glHandler = glThread.handler
    private val glDispatcher = glHandler.asCoroutineDispatcher()

    /**
     * Scope for work owned by the processor on the GL thread. Cancelled when the GL thread quits.
     *
     * [SupervisorJob]: a failing child (e.g. [rendererInit]) must not cancel the scope.
     */
    private val glScope = CoroutineScope(SupervisorJob() + glDispatcher)

    /**
     * Set by the first [release] call. New work is refused from then on, except
     * [removeInputSurface], which is needed to quit the GL thread (see [isTerminated]).
     */
    private val isReleaseRequested = AtomicBoolean(false)

    /**
     * Set when the GL thread has been quit. No block can be dispatched to the GL thread after that.
     */
    private val isTerminated = AtomicBoolean(false)

    private val textureMatrix = FloatArray(16)
    private val surfaceOutputMatrix = FloatArray(16)

    private val surfaceOutputs: MutableList<ISurfaceOutput> = mutableListOf()
    private val surfaceInputs: MutableList<SurfaceInput> = mutableListOf()

    private val pendingSnapshots = mutableListOf<PendingSnapshot>()

    /**
     * Renderer initialization, started on the GL thread at construction so the caller is not
     * blocked.
     *
     * Every suspend function awaits it: an initialization failure is rethrown to the caller.
     * The GL thread executes blocks in order, so it has always completed before any later block
     * (including [onFrameAvailable]) runs on the GL thread.
     */
    private val rendererInit: Deferred<Unit> = glScope.async {
        Logger.d(TAG, "Setting dynamic range profile to $dynamicRangeProfile")
        try {
            renderer.init(dynamicRangeProfile)
        } catch (t: Throwable) {
            Logger.e(TAG, "Error while initializing renderer", t)
            throw t
        }
    }

    /**
     * Whether the renderer has been successfully initialized.
     * A failed [Deferred] is reported as cancelled.
     */
    private val isRendererInitialized: Boolean
        get() = rendererInit.isCompleted && !rendererInit.isCancelled

    /**
     * Runs [block] on the GL thread and returns its result.
     *
     * Throws if the processor is released or if the renderer failed to initialize.
     */
    private suspend fun <T> runOnGl(block: () -> T): T {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("SurfaceProcessor is released")
        }
        // Rethrows the renderer initialization error, if any.
        rendererInit.await()
        return withContext(glDispatcher) {
            // Release may have been requested while this block was waiting for the GL thread.
            if (isReleaseRequested.get()) {
                throw IllegalStateException("SurfaceProcessor is released")
            }
            block()
        }
    }

    /**
     * Same as [runOnGl] but only logs a warning if the processor is released.
     *
     * Used for cleanup operations that are harmless to skip.
     */
    private suspend fun runOnGlIfNotReleased(block: () -> Unit) {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "SurfaceProcessor is released")
            return
        }
        withContext(glDispatcher) {
            // Release may have been requested while this block was waiting for the GL thread.
            if (isReleaseRequested.get()) {
                Logger.w(TAG, "SurfaceProcessor is released")
                return@withContext
            }
            block()
        }
    }

    override suspend fun createInputSurface(
        inputInfo: SurfaceInputInfo,
        timebase: Timebase
    ): Surface {
        return runOnGl {
            val surfaceSize = inputInfo.surfaceSize
            val surfaceTexture = SurfaceTexture(renderer.textureName)
            surfaceTexture.setDefaultBufferSize(surfaceSize.width, surfaceSize.height)
            surfaceTexture.setOnFrameAvailableListener(this, glHandler)
            if (dynamicRangeProfile.isHdr) {
                renderer.setInputFormat(GLUtils.InputFormat.YUV)
            }

            val surfaceInput = SurfaceInput(
                Surface(surfaceTexture),
                surfaceTexture,
                inputInfo,
                VideoTimebaseConverter(timebase, TimeUtils.systemTimeProvider)
            )
            surfaceInputs.add(surfaceInput)
            surfaceInput.surface
        }
    }

    override suspend fun removeInputSurface(surface: Surface) {
        /**
         * Input surfaces can still be removed after [release] has been requested: the GL thread is
         * only quit once all input surfaces are removed.
         */
        if (isTerminated.get()) {
            Logger.w(TAG, "SurfaceProcessor is released")
            return
        }
        withContext(glDispatcher) {
            if (isTerminated.get()) {
                Logger.w(TAG, "SurfaceProcessor is released")
                return@withContext
            }
            val surfaceInput = surfaceInputs.find { it.surface == surface }
            if (surfaceInput != null) {
                val surfaceTexture = surfaceInput.surfaceTexture
                surfaceTexture.setOnFrameAvailableListener(null, glHandler)
                surfaceTexture.release()
                surface.release()

                surfaceInputs.remove(surfaceInput)

                checkReadyToRelease()
            } else {
                Logger.w(TAG, "Surface not found")
            }
        }
    }

    override suspend fun setTimebase(surface: Surface, timebase: Timebase) {
        runOnGlIfNotReleased {
            val surfaceInput = surfaceInputs.find { it.surface == surface }
            if (surfaceInput != null) {
                surfaceInput.timeConverter =
                    VideoTimebaseConverter(timebase, TimeUtils.systemTimeProvider)
            } else {
                Logger.w(TAG, "Surface not found")
            }
        }
    }

    override suspend fun addOutputSurface(surfaceOutput: ISurfaceOutput) {
        runOnGl {
            if (!surfaceOutputs.map { it.targetSurface }.contains(surfaceOutput.targetSurface)) {
                renderer.registerOutputSurface(surfaceOutput.targetSurface)
                surfaceOutputs.add(surfaceOutput)
            } else {
                Logger.w(TAG, "Surface already added")
            }
        }
    }

    private fun removeOutputSurfaceInternal(surfaceOutput: ISurfaceOutput) {
        if (surfaceOutputs.contains(surfaceOutput)) {
            renderer.unregisterOutputSurface(surfaceOutput.targetSurface)
            surfaceOutputs.remove(surfaceOutput)
        } else {
            Logger.w(TAG, "Surface not found")
        }
    }

    override suspend fun removeOutputSurface(surfaceOutput: ISurfaceOutput) {
        runOnGlIfNotReleased {
            removeOutputSurfaceInternal(surfaceOutput)
        }
    }

    override suspend fun removeOutputSurface(surface: Surface) {
        runOnGlIfNotReleased {
            val surfaceOutput =
                surfaceOutputs.firstOrNull { it.targetSurface == surface }
            if (surfaceOutput != null) {
                removeOutputSurfaceInternal(surfaceOutput)
            } else {
                Logger.w(TAG, "Surface not found")
            }
        }
    }

    private fun removeAllOutputSurfacesInternal() {
        surfaceOutputs.forEach { surfaceOutput ->
            renderer.unregisterOutputSurface(surfaceOutput.targetSurface)
        }
        surfaceOutputs.clear()
    }

    override suspend fun setOutputSurfaceEnabled(surface: Surface, isEnabled: Boolean) {
        runOnGlIfNotReleased {
            val surfaceOutput = surfaceOutputs.filterIsInstance<SurfaceOutput>()
                .firstOrNull { it.targetSurface == surface }
            if (surfaceOutput != null) {
                surfaceOutput.isEnabled = isEnabled
            } else {
                Logger.w(TAG, "Surface not found")
            }
        }
    }

    override suspend fun removeAllOutputSurfaces() {
        runOnGlIfNotReleased {
            removeAllOutputSurfacesInternal()
        }
    }

    /**
     * Releases the processor.
     *
     * Frames stop being rendered once this returns. The GL thread itself is quit once every input
     * surface has been removed with [removeInputSurface].
     */
    override suspend fun release() {
        if (isReleaseRequested.getAndSet(true)) {
            return
        }
        if (isTerminated.get()) {
            return
        }
        try {
            // Release must complete even if the caller is cancelled.
            withContext(NonCancellable + glDispatcher) {
                if (isTerminated.get()) {
                    return@withContext
                }
                failAllPendingSnapshots(IllegalStateException("SurfaceProcessor is released"))

                checkReadyToRelease()
            }
        } catch (_: CancellationException) {
            /**
             * A concurrent [removeInputSurface] removed the last input surface and quit the GL
             * thread before this block was dispatched: everything has already been released.
             */
            Logger.d(TAG, "SurfaceProcessor GL thread already quit")
        }
    }

    // Executed on GL thread
    private fun checkReadyToRelease() {
        if (isReleaseRequested.get() && surfaceInputs.isEmpty() && !isTerminated.get()) {
            // Once release is called, we can stop sending frame to output surfaces.
            removeAllOutputSurfacesInternal()
            failAllPendingSnapshots(IllegalStateException("SurfaceProcessor is released"))

            if (isRendererInitialized) {
                renderer.release()
            }
            isTerminated.set(true)
            glScope.cancel()
            glThread.quit()
        }
    }

    /**
     * Takes a snapshot of the current video frame.
     *
     * The snapshot is returned as a [Bitmap].
     *
     * @param rotationDegrees The rotation to apply to the snapshot, in degrees. 0 means no rotation.
     * @return The snapshot as a [Bitmap].
     */
    override suspend fun takeSnapshot(
        @IntRange(from = 0, to = 359) rotationDegrees: Int
    ): Bitmap {
        if (isMuted) {
            throw IllegalStateException("Snapshot is not available when video is muted")
        }
        val deferred = CompletableDeferred<Bitmap>()
        runOnGl {
            pendingSnapshots.add(PendingSnapshot(rotationDegrees, deferred))
        }
        // Completed on the next frame, or failed on release.
        return deferred.await()
    }

    // Executed on GL thread
    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (isReleaseRequested.get() || !isRendererInitialized) {
            return
        }
        // The input, and so the source, that produced this frame
        val surfaceInput =
            surfaceInputs.firstOrNull { it.surfaceTexture === surfaceTexture } ?: return

        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(textureMatrix)
        val timestampNs = surfaceInput.timeConverter.convertToUptimeNs(surfaceTexture.timestamp)

        // Called for each frame: avoid allocations
        for (surfaceOutput in surfaceOutputs) {
            if ((surfaceOutput !is SurfaceOutput) || !surfaceOutput.isEnabled) {
                continue
            }
            try {
                surfaceOutput.updateTransformMatrix(surfaceOutputMatrix, textureMatrix, surfaceInput.inputInfo)
                renderer.render(
                    timestampNs,
                    surfaceOutputMatrix,
                    surfaceOutput.targetSurface,
                    isMuted
                )
            } catch (t: Throwable) {
                Logger.e(TAG, "Error while rendering frame", t)
            }
        }

        // Surface, size and transform matrix for JPEG Surface if exists
        if (pendingSnapshots.isNotEmpty()) {
            try {
                val bitmapSurface =
                    surfaceOutputs.maxByOrNull { it.targetResolution.width * it.targetResolution.height }
                        ?: throw IllegalStateException(
                            "No output surface available for snapshot"
                        )

                // The snapshot has the size of this output: it needs its transform too
                bitmapSurface.updateTransformMatrix(
                    surfaceOutputMatrix,
                    textureMatrix,
                    surfaceInput.inputInfo
                )

                // Execute all pending snapshots.
                takeSnapshot(bitmapSurface.targetResolution, surfaceOutputMatrix.clone())
            } catch (e: RuntimeException) {
                // Propagates error back to the app if failed to take snapshot.
                failAllPendingSnapshots(e)
            }
        }
    }

    /**
     * Takes a snapshot of the current frame and draws it to given JPEG surface.
     *
     * @param snapshotSize The size of the snapshot.
     * @param snapshotTransform The GL transform matrix to apply to the snapshot.
     */
    private fun takeSnapshot(snapshotSize: Size, snapshotTransform: FloatArray) {
        if (pendingSnapshots.isEmpty()) {
            // No pending snapshot requests, do nothing.
            return
        }

        // Write to Bitmap, once for each snapshot request.
        try {
            for ((rotationDegrees, deferred) in pendingSnapshots) {
                try {
                    // Take a snapshot of the current frame.
                    val bitmap =
                        getBitmap(snapshotSize, snapshotTransform, rotationDegrees)

                    // Complete the snapshot request.
                    deferred.complete(bitmap)
                } catch (t: Throwable) {
                    // Propagate error back to the app if failed to take snapshot.
                    deferred.completeExceptionally(t)
                }
            }
        } finally {
            pendingSnapshots.clear()
        }
    }

    // Executed on GL thread
    private fun failAllPendingSnapshots(throwable: Throwable) {
        for ((_, deferred) in pendingSnapshots) {
            deferred.completeExceptionally(throwable)
        }
        pendingSnapshots.clear()
    }

    private fun getBitmap(
        size: Size,
        textureTransform: FloatArray,
        rotationDegrees: Int
    ): Bitmap {
        val snapshotTransform = textureTransform.clone()

        // Rotate the output if requested.
        snapshotTransform.preRotate(rotationDegrees.toFloat(), 0.5f, 0.5f)

        // Flip the snapshot. This is for reverting the GL transform added in SurfaceOutputImpl.
        snapshotTransform.preVerticalFlip(0.5f)

        // Update the size based on the rotation degrees.
        val rotatedSize = size.rotate(rotationDegrees)

        // Take a snapshot Bitmap and compress it to JPEG.
        return renderer.snapshot(rotatedSize, snapshotTransform)
    }

    companion object {
        private const val TAG = "SurfaceProcessor"
    }

    /**
     * @param inputInfo the info of the source that draws into [surface]
     * @param timeConverter converts the timestamps of the source. Only accessed from the GL thread.
     */
    private class SurfaceInput(
        val surface: Surface,
        val surfaceTexture: SurfaceTexture,
        val inputInfo: SurfaceInputInfo,
        var timeConverter: VideoTimebaseConverter
    )

    private data class PendingSnapshot(
        @IntRange(from = 0, to = 359)
        val rotationDegrees: Int,
        val deferred: CompletableDeferred<Bitmap>
    )
}

@OptIn(InternalStreamPackApi::class)
class DefaultSurfaceProcessorFactory :
    ISurfaceProcessor.Factory {
    override fun create(
        context: Context,
        dynamicRangeProfile: DynamicRangeProfile,
        dispatcherProvider: IVideoDispatcherProvider
    ): ISurfaceProcessorInternal {
        return DefaultSurfaceProcessor(
            dynamicRangeProfile,
            dispatcherProvider.createVideoHandlerExecutor(THREAD_NAME_GL)
        )
    }
}