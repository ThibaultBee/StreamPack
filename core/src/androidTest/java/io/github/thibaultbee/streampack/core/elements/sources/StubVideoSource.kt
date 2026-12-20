package io.github.thibaultbee.streampack.core.elements.sources

import android.content.Context
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.sources.video.DefaultSourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.ISourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.ISurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoFrameSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

@OptIn(InternalStreamPackApi::class)
class StubVideoSurfaceSource(override val timebase: Timebase = Timebase.REALTIME) :
    StubVideoSource(),
    ISurfaceSourceInternal {
    private var outputSurface: Surface? = null
    override suspend fun getOutput() = outputSurface

    override suspend fun setOutput(surface: Surface) {
        outputSurface = surface
    }

    override suspend fun resetOutput() {
        outputSurface = null
    }

    class Factory(val timebase: Timebase = Timebase.REALTIME) : IVideoSource.Factory {
        override suspend fun create(
            context: Context,
            dispatcherProvider: IVideoDispatcherProvider
        ): IVideoSourceInternal {
            return StubVideoSurfaceSource(timebase)
        }

        override fun isSourceEquals(source: IVideoSourceInternal?): Boolean {
            return source is StubVideoSurfaceSource
        }
    }
}

@OptIn(InternalStreamPackApi::class)
class StubVideoFrameSource : StubVideoSource(), IVideoFrameSourceInternal {
    override fun getVideoFrame(buffer: ByteBuffer): Long {
        return 0L
    }

    class Factory : IVideoSource.Factory {
        override suspend fun create(
            context: Context,
            dispatcherProvider: IVideoDispatcherProvider
        ): IVideoSourceInternal {
            return StubVideoFrameSource()
        }

        override fun isSourceEquals(source: IVideoSourceInternal?): Boolean {
            return source is StubVideoFrameSource
        }
    }
}

@OptIn(InternalStreamPackApi::class)
abstract class StubVideoSource : IVideoSourceInternal {
    override val infoProviderFlow: StateFlow<ISourceInfoProvider> =
        MutableStateFlow(DefaultSourceInfoProvider())

    final override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    val configurationFlow: StateFlow<VideoSourceConfig?>
        field = MutableStateFlow<VideoSourceConfig?>(null)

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

    override suspend fun configure(config: VideoSourceConfig) {
        configurationFlow.value = config
    }

    override suspend fun release() = Unit
}