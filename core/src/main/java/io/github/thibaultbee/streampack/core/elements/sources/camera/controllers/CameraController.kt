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
package io.github.thibaultbee.streampack.core.elements.sources.camera.controllers

import android.Manifest
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.camera.sessioncompat.CameraCaptureSessionCompatBuilder
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CameraDispatcherProvider
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CameraSessionCallback
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CameraSurface
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CameraUtils
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CaptureRequestWithTargetsBuilder
import io.github.thibaultbee.streampack.core.elements.sources.camera.utils.CaptureResultListener
import io.github.thibaultbee.streampack.core.elements.utils.av.video.DynamicRangeProfile
import io.github.thibaultbee.streampack.core.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Encapsulates device controller and session controller.
 */
internal class CameraController(
    private val manager: CameraManager,
    private val characteristics: CameraCharacteristics,
    dispatcherProvider: CameraDispatcherProvider,
    val cameraId: String,
    val onCaptureRequestBuilder: CaptureRequestWithTargetsBuilder.() -> Unit = {}
) {
    private val sessionCompat = CameraCaptureSessionCompatBuilder.build(dispatcherProvider)

    private val defaultDispatcher = dispatcherProvider.default
    private val coroutineScope = CoroutineScope(defaultDispatcher)
    private var isActiveJob: Job? = null

    private var deviceController: CameraDeviceController? = null
    private var sessionController: CameraSessionController? = null

    private var isReleased = false

    private var captureRequestBuilder: CaptureRequestWithTargetsBuilder? = null
    private val sessionCallback = CameraSessionCallback(coroutineScope)

    private val controllerMutex = Mutex()

    private val outputs = mutableMapOf<String, CameraSurface>()

    val isActiveFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /**
     * Why the camera device closed on its own (disconnected or in error), or null.
     *
     * Set before the capture session closes, so it can be read when [isActiveFlow] turns false.
     * Reset when a new camera device is opened.
     */
    val throwable: Throwable?
        get() = deviceController?.throwableFlow?.value

    private val fpsRange: Range<Int>
        get() = CameraUtils.getClosestFpsRange(characteristics, fps)
    private var fps: Int = 30
    private var dynamicRangeProfile: DynamicRangeProfile = DynamicRangeProfile.sdr

    /**
     * Whether the current capture session has the given output.
     */
    suspend fun hasOutput(output: CameraSurface) = withContext(defaultDispatcher) {
        controllerMutex.withLock { outputs.values.contains(output) }
    }

    /**
     * Whether the current capture session has the given output.
     *
     * @param name The name of the output to check
     */
    suspend fun hasOutput(name: String) = withContext(defaultDispatcher) {
        controllerMutex.withLock { outputs.keys.contains(name) }
    }

    /**
     * Gets an output from the current capture session.
     *
     * @param name The name of the output to get
     */
    suspend fun getOutput(name: String) = withContext(defaultDispatcher) {
        controllerMutex.withLock { outputs[name] }
    }

    /**
     * Adds an output to the current capture session, or replaces the one with the same name. If the
     * replaced one is a target, the new one becomes the target.
     *
     * If the capture session is running, it is recreated with the new output. If it fails, the
     * capture session goes back to the previous outputs. If this fails too, it is closed and
     * [isActiveFlow] turns false.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun addOutput(output: CameraSurface) {
        require(output.surface.isValid) { "Output is invalid: $output" }
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                if (outputs.values.contains(output)) {
                    Logger.w(TAG, "Output is already added: $output")
                    return@withContext
                }
                val previousOutput = outputs.put(output.name, output)
                if (!isActiveFlow.value) {
                    return@withContext
                }
                try {
                    restartSessionUnsafe()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Failed to add output, restoring: ${t.message}")
                    if (previousOutput != null) {
                        outputs[output.name] = previousOutput
                    } else {
                        outputs.remove(output.name)
                    }
                    try {
                        restartSessionUnsafe()
                    } catch (restoreError: Throwable) {
                        t.addSuppressed(restoreError)
                        // Nothing runs anymore: the next start adds its target again
                        captureRequestBuilder?.clearTargets()
                        sessionController?.close()
                        isActiveFlow.emit(false)
                    }
                    throw t
                }
            }
        }
    }

    /**
     * Removes an output from the current capture session.
     *
     * If the output is in the current capture session, the capture session is recreated without.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun removeOutput(name: String) {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                val needRestart = outputs.remove(name) != null && isActiveFlow.value
                if (outputs.isEmpty()) {
                    sessionController?.close()
                } else if (needRestart) {
                    restartSessionUnsafe()
                }
            }
        }
    }

    /**
     * To be used under [controllerMutex]
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun getDeviceController(): CameraDeviceController {
        if (isReleased) {
            throw IllegalStateException("CameraController is already released")
        }
        return if (deviceController != null && !deviceController!!.isClosed) {
            deviceController!!
        } else {
            CameraDeviceController.create(manager, sessionCompat, cameraId).apply {
                deviceController = this
                Logger.d(TAG, "Device controller created")
            }
        }
    }

    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun getCaptureRequestBuilder(): CaptureRequestWithTargetsBuilder {
        return if (captureRequestBuilder != null) {
            captureRequestBuilder!!
        } else {
            getDeviceController().createCaptureRequestBuilder().apply {
                captureRequestBuilder = this

                val minFrameDuration = 1_000_000_000 / fpsRange.upper.toLong()
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                set(CaptureRequest.SENSOR_FRAME_DURATION, minFrameDuration)
                onCaptureRequestBuilder()
            }
        }
    }

    /**
     * To be used under [controllerMutex]
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun getSessionController(): CameraSessionController {
        return if (sessionController == null) {
            CameraSessionController.create(
                getDeviceController(),
                sessionCallback,
                sessionCompat,
                outputs.values.toList(),
                dynamicRange = dynamicRangeProfile.dynamicRange,
                defaultDispatcher
            ).apply {
                applySessionController(this)
                Logger.d(TAG, "Session controller created")
            }
        } else {
            if (!sessionController!!.isClosed) {
                sessionController!!
            } else {
                try {
                    sessionController!!.recreate(
                        getDeviceController(),
                        outputs.values.toList(),
                        dynamicRange = dynamicRangeProfile.dynamicRange
                    ).apply {
                        applySessionController(this)
                        Logger.d(TAG, "Session controller recreated")
                    }
                } catch (t: Throwable) {
                    isActiveFlow.tryEmit(false)
                    throw t
                }
            }
        }
    }

    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun applySessionController(
        sessionController: CameraSessionController
    ) {
        this.sessionController = sessionController

        isActiveJob = coroutineScope.launch {
            sessionController.isClosedFlow.collect {
                isActiveFlow.emit(!it)
            }
        }

        // Re-add targets that are in the new outputs (identified by their name)
        captureRequestBuilder?.let {
            val targets = outputs.values.filter { output ->
                it.hasTarget(output.name)
            }
            it.clearTargets()
            if (targets.isNotEmpty()) {
                it.addTargets(targets)
            }
        }

        applyRepeatingSessionUnsafe()
    }

    /**
     * Restarts the current capture session.
     *
     * The current capture session is closed and a new one is created with the same outputs.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun restartSessionUnsafe() {
        val sessionController = sessionController
        if (sessionController == null) {
            Logger.i(TAG, "SessionController is null, nothing to restart")
            return
        }

        isActiveJob?.cancel()
        isActiveJob = null

        sessionController.recreate(
            getDeviceController(),
            outputs.values.toList(),
            dynamicRange = dynamicRangeProfile.dynamicRange
        ).apply {
            applySessionController(this)
            Logger.d(TAG, "Session controller restarted")
        }
    }

    /**
     * Adds a target to the current capture session.
     *
     * @param name The name of target to add
     * @return true if the target has been added, false otherwise
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun addTarget(name: String) = withContext(defaultDispatcher) {
        controllerMutex.withLock {
            val target = outputs[name] ?: throw IllegalArgumentException(
                "Output $name not found in outputs ${outputs.keys.joinToString(", ")}"
            )

            val wasAdded = getCaptureRequestBuilder().addTarget(target)
            if (wasAdded) {
                try {
                    applyRepeatingSessionUnsafe()
                } catch (t: Throwable) {
                    Logger.e(TAG, "Error to add target $name", t)
                }
                Logger.d(TAG, "Target $name added")
            }
        }
    }

    /**
     * Removes a target from the current capture session.
     *
     * @param name The name of target to remove
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun removeTarget(name: String) {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                if (isReleased) {
                    return@withContext
                }
                val target = outputs[name] ?: return@withContext

                val wasRemoved = getCaptureRequestBuilder().removeTarget(target)
                if (!wasRemoved) {
                    return@withLock
                }
                try {
                    applyRepeatingSessionUnsafe()
                } catch (t: Throwable) {
                    Logger.e(TAG, "Error to remove target $name", t)
                }
                Logger.d(TAG, "Target $name removed")
            }
        }
    }

    /**
     * Gets a setting from the current capture request.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    fun <T> getSetting(key: CaptureRequest.Key<T?>): T? {
        val captureRequestBuilder =
            requireNotNull(captureRequestBuilder) { "CaptureRequestBuilder is null" }
        return captureRequestBuilder.get(key)
    }

    /**
     * Resets the current capture request to its default settings.
     *
     * Don't forget to call [applyRepeatingSession] to apply the setting.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun resetSettings() {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                captureRequestBuilder ?: return@withLock
                val currentCaptureRequestBuilder = getCaptureRequestBuilder()
                // Get targets of previous builder
                val targets = currentCaptureRequestBuilder.getTargets()
                captureRequestBuilder = null
                getCaptureRequestBuilder().addTargets(targets)
            }
        }
    }

    /**
     * Sets a setting to the current capture request.
     *
     * Don't forget to call [applyRepeatingSession] to apply the setting.
     *
     * @param key The setting key
     * @param value The setting value
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun <T> setSetting(key: CaptureRequest.Key<T>, value: T) {
        val captureRequestBuilder = getCaptureRequestBuilder()
        captureRequestBuilder.set(key, value)
    }

    /**
     * Sets the fps to the current capture request.
     *
     * @param fpsRange The fps range
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun setFps(fps: Int) {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                if (this@CameraController.fps == fps) {
                    return@withContext
                }

                this@CameraController.fps = fps

                val captureRequestBuilder = getCaptureRequestBuilder()

                val range = fpsRange
                val minFrameDuration = 1_000_000_000 / range.upper.toLong()
                captureRequestBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                captureRequestBuilder.set(CaptureRequest.SENSOR_FRAME_DURATION, minFrameDuration)

                if (isActiveFlow.value) {
                    applyRepeatingSessionUnsafe()
                }
            }
        }
    }

    /**
     * Sets the dynamic range profile to the current capture request.
     *
     * @param dynamicRangeProfile The dynamic range profile
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun setDynamicRangeProfile(dynamicRangeProfile: DynamicRangeProfile) {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                if (this@CameraController.dynamicRangeProfile == dynamicRangeProfile) {
                    return@withContext
                }
                Logger.d(TAG, "Setting dynamic range profile to $dynamicRangeProfile")

                this@CameraController.dynamicRangeProfile = dynamicRangeProfile

                if (isActiveFlow.value) {
                    restartSessionUnsafe()
                }
            }
        }
    }

    /**
     * Adds a capture callback listener to the current capture session.
     *
     * The listener is removed when it returns true or [removeCaptureCallbackListener] is called.
     */
    suspend fun addCaptureCallbackListener(listener: CaptureResultListener) {
        sessionCallback.addListener(listener)
    }

    /**
     * Removes a capture callback listener from the current capture session.
     *
     * @param listener The listener to remove
     */
    suspend fun removeCaptureCallbackListener(listener: CaptureResultListener) {
        sessionCallback.removeListener(listener)
    }

    /**
     * Sets a repeating session with the current capture request.
     *
     * @param tag A tag to associate with the session.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    private suspend fun applyRepeatingSessionUnsafe(tag: Any? = null) {
        val sessionController = getSessionController()
        val captureRequestBuilder = getCaptureRequestBuilder()
        tag?.let {
            captureRequestBuilder.setTag(it)
        }
        sessionController.applyRepeatingSession(captureRequestBuilder)
    }


    /**
     * Sets a repeating session with the current capture request.
     *
     * @param tag A tag to associate with the session.
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    suspend fun applyRepeatingSession(tag: Any? = null) {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                applyRepeatingSessionUnsafe(tag)
            }
        }
    }

    private suspend fun closeControllers() {
        sessionController?.close()
        sessionController = null
        deviceController?.close()
        deviceController = null
        captureRequestBuilder = null
    }

    suspend fun release() {
        withContext(defaultDispatcher) {
            controllerMutex.withLock {
                isReleased = true
                closeControllers()
                outputs.clear()
            }
        }
        sessionCompat.release()
        coroutineScope.cancel()
    }

    fun muteVibrationAndSound() {
        deviceController?.muteVibrationAndSound()
    }

    fun unmuteVibrationAndSound() {
        deviceController?.unmuteVibrationAndSound()
    }

    companion object {
        private const val TAG = "CameraController"
    }
}