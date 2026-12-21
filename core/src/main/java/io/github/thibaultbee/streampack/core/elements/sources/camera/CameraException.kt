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
package io.github.thibaultbee.streampack.core.elements.sources.camera

import android.hardware.camera2.CameraDevice
import io.github.thibaultbee.streampack.core.elements.sources.SourceState

/**
 * Class that encapsulates camera errors
 *
 * @param message the error message
 */
open class CameraException(message: String) :
    Exception(message)

/**
 * The camera device has been disconnected, usually because a higher-priority app opened it.
 *
 * @see CameraDevice.StateCallback.onDisconnected
 */
class CameraDisconnectedException(message: String) : CameraException(message)

/**
 * The camera device reported an error.
 *
 * @param error one of the `CameraDevice.StateCallback.ERROR_*` values
 * @see CameraDevice.StateCallback.onError
 */
class CameraDeviceException(message: String, val error: Int) : CameraException(message)

/**
 * Maps a camera failure to a [SourceState].
 *
 * Disconnection and camera in use map to [SourceState.Interrupted], disabled camera to
 * [SourceState.Reason.DISABLED_BY_POLICY], other errors (device or service crash) to
 * [SourceState.Error].
 */
internal fun Throwable.toSourceState(): SourceState = when (this) {
    is CameraDisconnectedException -> SourceState.Interrupted(SourceState.Reason.IN_USE_BY_ANOTHER_APP)
    is CameraDeviceException -> when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> SourceState.Interrupted(SourceState.Reason.IN_USE_BY_ANOTHER_APP)

        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> SourceState.Interrupted(SourceState.Reason.DISABLED_BY_POLICY)
        else -> SourceState.Error(this)
    }

    else -> SourceState.Error(this)
}
