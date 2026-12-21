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
package io.github.thibaultbee.streampack.core.elements.sources.camera.utils

import android.Manifest
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.os.Build
import android.util.Range
import android.view.Surface
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraException
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraDeviceException
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraDisconnectedException
import io.github.thibaultbee.streampack.core.elements.sources.camera.controllers.CameraDeviceController
import io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.targetFps
import io.github.thibaultbee.streampack.core.elements.sources.camera.sessioncompat.ICameraCaptureSessionCompat
import io.github.thibaultbee.streampack.core.logger.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object CameraUtils {
    private const val TAG = "CameraUtils"

    @RequiresPermission(Manifest.permission.CAMERA)
    internal suspend fun openCamera(
        sessionCompat: ICameraCaptureSessionCompat,
        manager: CameraManager,
        cameraId: String,
        isClosedFlow: MutableStateFlow<Boolean>,
        throwableFlow: MutableStateFlow<Throwable?>
    ): CameraDevice = suspendCancellableCoroutine { continuation ->
        val callbacks = object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (continuation.isActive) {
                    continuation.resume(device)
                } else {
                    device.close()
                }
            }

            override fun onDisconnected(camera: CameraDevice) {
                val exception =
                    CameraDisconnectedException("Camera ${camera.id} has been disconnected")
                if (continuation.isActive) {
                    continuation.resumeWithException(exception)
                }
                // Before closing: observers of the close read the cause
                throwableFlow.tryEmit(exception)
                isClosedFlow.tryEmit(true)
                Logger.w(TAG, "Camera ${camera.id} has been disconnected")
                camera.close()
            }

            override fun onError(camera: CameraDevice, error: Int) {
                val message = when (error) {
                    ERROR_CAMERA_IN_USE -> "Camera already in use"
                    ERROR_MAX_CAMERAS_IN_USE -> "Max cameras in use"
                    ERROR_CAMERA_DISABLED -> "Camera has been disabled"
                    ERROR_CAMERA_DEVICE -> "Camera device has crashed"
                    ERROR_CAMERA_SERVICE -> "Camera service has crashed"
                    else -> "Unknown error"
                }
                val exception = CameraDeviceException(message, error)
                if (continuation.isActive) {
                    continuation.resumeWithException(exception)
                }
                // Before closing: observers of the close read the cause
                throwableFlow.tryEmit(exception)
                isClosedFlow.tryEmit(true)
                Logger.e(TAG, "Camera ${camera.id} is in error $error")
                camera.close()
            }

            override fun onClosed(camera: CameraDevice) {
                isClosedFlow.tryEmit(true)
                Logger.i(TAG, "Camera ${camera.id} has been closed")
            }
        }
        try {
            sessionCompat.openCamera(manager, cameraId, callbacks)
        } catch (t: Throwable) {
            if (continuation.isActive) {
                continuation.resumeWithException(CameraException("Failed to open camera $cameraId: $t"))
            }
        }
    }

    internal suspend fun createCaptureSession(
        cameraDeviceController: CameraDeviceController,
        outputs: List<Surface>,
        dynamicRange: Long,
        isClosedFlow: MutableStateFlow<Boolean>
    ): CameraCaptureSession = suspendCancellableCoroutine { continuation ->
        val cameraId = cameraDeviceController.id
        val callbacks = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                Logger.i(
                    TAG,
                    "Camera session configured for camera $cameraId and outputs $outputs"
                )
                if (continuation.isActive) {
                    continuation.resume(session)
                } else {
                    session.close()
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                isClosedFlow.tryEmit(true)
                if (continuation.isActive) {
                    continuation.resumeWithException(CameraException("Camera: failed to configure the capture session for camera $cameraId and outputs $outputs"))
                }
                Logger.e(
                    TAG,
                    "Camera session configuration failed for camera $cameraId and outputs $outputs"
                )
            }

            override fun onClosed(session: CameraCaptureSession) {
                isClosedFlow.tryEmit(true)
                Logger.e(
                    TAG,
                    "Camera capture session closed for camera $cameraId and outputs $outputs"
                )
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val outputConfigurations = outputs.map {
                    OutputConfiguration(it).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            dynamicRangeProfile = dynamicRange
                        }
                    }
                }

                cameraDeviceController.createCaptureSessionByOutputConfiguration(
                    outputConfigurations, callbacks
                )
            } else {
                cameraDeviceController.createCaptureSession(
                    outputs, callbacks
                )
            }
        } catch (t: Throwable) {
            if (continuation.isActive) {
                continuation.resumeWithException(CameraException("Failed to create capture session for camera $cameraId and outputs $outputs: $t"))
            }
        }
    }

    internal fun getClosestFpsRange(
        characteristics: CameraCharacteristics,
        fps: Int
    ): Range<Int> {
        var fpsRangeList = characteristics.targetFps
        Logger.i(TAG, "Supported FPS range list: $fpsRangeList")

        // Get range that contains FPS
        fpsRangeList =
            fpsRangeList.filter { it.contains(fps) or it.contains(fps * 1000) } // On Samsung S4 fps range is [4000-30000] instead of [4-30]
        if (fpsRangeList.isEmpty()) {
            Logger.w(
                TAG,
                "Failed to find a single FPS range that contains $fps. Trying with forced $fps."
            )
            return Range(fps, fps)
        }

        // Get smaller range
        var selectedFpsRange = fpsRangeList[0]
        fpsRangeList = fpsRangeList.drop(0)
        fpsRangeList.forEach {
            if ((it.upper - it.lower) < (selectedFpsRange.upper - selectedFpsRange.lower)) {
                selectedFpsRange = it
            }
        }

        Logger.d(TAG, "Selected Fps range $selectedFpsRange")
        return selectedFpsRange
    }
}