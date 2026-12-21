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
package io.github.thibaultbee.streampack.core.streamers.utils

import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraSource
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput
import io.github.thibaultbee.streampack.core.streamers.infos.CameraStreamerConfigurationInfo
import io.github.thibaultbee.streampack.core.streamers.infos.IConfigurationInfo
import io.github.thibaultbee.streampack.core.streamers.infos.StreamerConfigurationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn

/**
 * Merges the errors of a pipeline and of its outputs into one flow.
 *
 * @param scope the scope that collects the flows, cancelled when the streamer is released
 */
internal fun mergeThrowableFlows(
    scope: CoroutineScope,
    vararg throwableFlows: StateFlow<Throwable?>
): StateFlow<Throwable?> = merge(*throwableFlows).stateIn(scope, SharingStarted.Eagerly, null)

/**
 * Gets the configuration information of an endpoint.
 *
 * @param endpointInfo the endpoint information
 * @param videoInput the video input, or null without video: when its source is a camera, the
 * information includes the camera capabilities
 */
internal fun configurationInfo(
    endpointInfo: IEndpoint.IEndpointInfo,
    videoInput: IVideoInput? = null
): IConfigurationInfo = if (videoInput?.sourceFlow?.value is CameraSource) {
    CameraStreamerConfigurationInfo(endpointInfo)
} else {
    StreamerConfigurationInfo(endpointInfo)
}

/**
 * Gets the endpoint information, inferred from [descriptor] when the endpoint can't tell yet
 * (for example, a [DynamicEndpoint] before it is opened).
 *
 * @param descriptor the media descriptor
 */
internal fun IEndpoint.infoOrFrom(descriptor: MediaDescriptor): IEndpoint.IEndpointInfo = try {
    info
} catch (_: Throwable) {
    getInfo(descriptor)
}
