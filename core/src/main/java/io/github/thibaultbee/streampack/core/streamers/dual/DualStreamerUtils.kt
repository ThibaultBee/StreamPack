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
package io.github.thibaultbee.streampack.core.streamers.dual

import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.elements.utils.extensions.isCompatibleWith
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.IConfigurableAudioEncodingPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.IConfigurableVideoEncodingPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.IEncodingPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.utils.MultiThrowable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Whether at least one of the outputs is open.
 *
 * @param scope the scope that collects the flows, cancelled when the streamer is released
 */
internal fun anyOpenFlow(
    scope: CoroutineScope,
    vararg outputs: IEncodingPipelineOutput
): StateFlow<Boolean> = combine(outputs.map { it.isOpenFlow }) { isOpens -> isOpens.any { it } }
    .stateIn(scope, SharingStarted.Eagerly, false)

/**
 * Sets the audio codec config of both outputs.
 *
 * An output whose current config is incompatible with its new one is invalidated first, so the
 * old config doesn't constrain the new one. Both outputs are configured even if one fails.
 *
 * @throws Throwable the error, or a [MultiThrowable] when both outputs fail
 */
internal suspend fun setAudioCodecConfigs(
    first: IConfigurableAudioEncodingPipelineOutput,
    second: IConfigurableAudioEncodingPipelineOutput,
    audioConfig: DualStreamerAudioConfig
) {
    first.invalidateIfIncompatible(audioConfig.firstAudioConfig)
    second.invalidateIfIncompatible(audioConfig.secondAudioConfig)
    runEach(
        { first.setAudioCodecConfig(audioConfig.firstAudioConfig) },
        { second.setAudioCodecConfig(audioConfig.secondAudioConfig) }
    )
}

/**
 * Sets the video codec config of both outputs.
 *
 * An output whose current config is incompatible with its new one is invalidated first, so the
 * old config doesn't constrain the new one. Both outputs are configured even if one fails.
 *
 * @throws Throwable the error, or a [MultiThrowable] when both outputs fail
 */
internal suspend fun setVideoCodecConfigs(
    first: IConfigurableVideoEncodingPipelineOutput,
    second: IConfigurableVideoEncodingPipelineOutput,
    videoConfig: DualStreamerVideoConfig
) {
    first.invalidateIfIncompatible(videoConfig.firstVideoConfig)
    second.invalidateIfIncompatible(videoConfig.secondVideoConfig)
    runEach(
        { first.setVideoCodecConfig(videoConfig.firstVideoConfig) },
        { second.setVideoCodecConfig(videoConfig.secondVideoConfig) }
    )
}

private suspend fun IConfigurableAudioEncodingPipelineOutput.invalidateIfIncompatible(
    newConfig: AudioCodecConfig
) {
    val currentConfig = audioCodecConfigFlow.value
    if ((currentConfig != null) && !currentConfig.isCompatibleWith(newConfig)) {
        invalidateAudioCodecConfig()
    }
}

private suspend fun IConfigurableVideoEncodingPipelineOutput.invalidateIfIncompatible(
    newConfig: VideoCodecConfig
) {
    val currentConfig = videoCodecConfigFlow.value
    if ((currentConfig != null) && !currentConfig.isCompatibleWith(newConfig)) {
        invalidateVideoCodecConfig()
    }
}

/**
 * Runs every block, even if one fails.
 *
 * @throws Throwable the error, or a [MultiThrowable] when several blocks fail
 */
private suspend fun runEach(vararg blocks: suspend () -> Unit) {
    val throwables = blocks.mapNotNull { block ->
        try {
            block()
            null
        } catch (t: Throwable) {
            t
        }
    }
    when (throwables.size) {
        0 -> Unit
        1 -> throw throwables.first()
        else -> throw MultiThrowable(throwables)
    }
}
