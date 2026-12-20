package io.github.thibaultbee.streampack.core.elements.sources

import android.content.Context
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.pipelines.IAudioDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

@OptIn(InternalStreamPackApi::class)
class StubAudioSource : IAudioSourceInternal {
    override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    val configurationFlow: StateFlow<AudioSourceConfig?>
        field = MutableStateFlow<AudioSourceConfig?>(null)

    override val minBufferSize = 0
    override fun fillAudioFrame(buffer: ByteBuffer): Long {
        return 0L
    }

    override suspend fun startStream() {
        stateFlow.value = SourceState.Streaming
    }

    override suspend fun stopStream() {
        stateFlow.setStopped()
    }

    /**
     * Simulates an interruption (another app took the device…).
     */
    fun interrupt(reason: SourceState.Reason) {
        stateFlow.value = SourceState.Interrupted(reason)
    }

    override suspend fun configure(config: AudioSourceConfig) {
        configurationFlow.value = config
    }


    override fun release() {

    }

    class Factory : IAudioSource.Factory {
        override suspend fun create(
            context: Context,
            dispatcherProvider: IAudioDispatcherProvider
        ): IAudioSourceInternal {
            return StubAudioSource()
        }

        override fun isSourceEquals(source: IAudioSourceInternal?): Boolean {
            return source is StubAudioSource
        }
    }
}