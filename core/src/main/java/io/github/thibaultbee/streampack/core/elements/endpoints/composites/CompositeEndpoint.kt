/*
 * Copyright (C) 2024 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.endpoints.composites

import android.content.Context
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.encoders.CodecConfig
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpointInternal
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.data.Packet
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.muxers.IMuxer
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.muxers.IMuxerInternal
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.sinks.ISinkInternal
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.sinks.ISinkWithMetricsInternal
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.sinks.SinkConfiguration
import io.github.thibaultbee.streampack.core.elements.metrics.WithEndpointMetrics
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An [IEndpointInternal] implementation that combines a [IMuxerInternal] and a [ISinkInternal].
 */
@OptIn(InternalStreamPackApi::class)
open class CompositeEndpoint(
    override val muxer: IMuxerInternal,
    override val sink: ISinkInternal
) : ICompositeEndpointInternal {
    /**
     * The video and audio configurations.
     * It is used to configure the sink.
     */
    private val mutex = Mutex()

    /**
     * Whether the stream is started. Frames received before are dropped: the stream must start
     * with what [startStream] writes.
     */
    private val _isStreamingFlow = MutableStateFlow(false)

    override val info by lazy { EndpointInfo(muxer.info) }
    override fun getInfo(type: MediaDescriptor.Type) = info

    init {
        muxer.listener = object :
            IMuxerInternal.IMuxerListener {
            override fun onOutputFrame(packet: Packet) {
                // TODO: remove runBlocking
                runBlocking {
                    sink.write(packet)
                }
            }
        }
    }

    override val isOpenFlow: StateFlow<Boolean>
        get() = sink.isOpenFlow

    override val throwableFlow: StateFlow<Throwable?> = MutableStateFlow(null).asStateFlow()

    override suspend fun open(descriptor: MediaDescriptor) {
        sink.open(descriptor)
    }

    override suspend fun close() {
        _isStreamingFlow.value = false
        sink.close()
    }

    override suspend fun write(
        frame: Frame,
        streamPid: Int
    ) {
        if (!_isStreamingFlow.value) {
            frame.close()
            return
        }
        muxer.write(frame, streamPid)
    }

    override suspend fun addStreams(streamConfigs: List<CodecConfig>): Map<CodecConfig, Int> {
        return mutex.withLock {
            muxer.addStreams(streamConfigs)
        }
    }

    override suspend fun addStream(streamConfig: CodecConfig): Int {
        return mutex.withLock {
            muxer.addStream(streamConfig)
        }
    }

    override suspend fun startStream() = mutex.withLock {
        sink.configure(SinkConfiguration(muxer.streamConfigs))
        sink.startStream()
        muxer.startStream()
        _isStreamingFlow.value = true
    }

    /**
     * Stops the stream and releases the sink.
     *
     * It also clears registered streams and resets the bitrate.
     */
    override suspend fun stopStream() = mutex.withLock {
        _isStreamingFlow.value = false
        muxer.stopStream()
        sink.stopStream()
    }

    class EndpointInfo(
        val muxerInfo: IMuxer.IMuxerInfo
    ) : IEndpoint.IEndpointInfo {
        override val audio by lazy {
            object : IEndpoint.IEndpointInfo.IAudioEndpointInfo {
                override val supportedEncoders by lazy { muxerInfo.audio.supportedEncoders }
                override val supportedSampleRates by lazy { muxerInfo.audio.supportedSampleRates }
                override val supportedByteFormats by lazy { muxerInfo.audio.supportedByteFormats }
            }
        }

        override val video by lazy {
            object : IEndpoint.IEndpointInfo.IVideoEndpointInfo {
                override val supportedEncoders by lazy { muxerInfo.video.supportedEncoders }
            }
        }
    }
}

/**
 * An [IEndpointInternal] implementation of [CompositeEndpoint] with [WithEndpointMetrics].
 */
@OptIn(InternalStreamPackApi::class)
class CompositeEndpointWithMetrics<T : Any>(
    muxer: IMuxerInternal,
    sink: ISinkWithMetricsInternal<T>
) : CompositeEndpoint(muxer, sink), WithEndpointMetrics<T> by sink

/**
 * A factory to build a [CompositeEndpoint].
 */
@OptIn(InternalStreamPackApi::class)
class CompositeEndpointFactory(
    val muxer: IMuxerInternal,
    val sink: ISinkInternal
) : IEndpoint.Factory {
    override fun create(
        context: Context,
        dispatcherProvider: IDispatcherProvider
    ): IEndpointInternal {
        return CompositeEndpoint(muxer, sink)
    }
}

/**
 * A factory to build a [CompositeEndpointWithMetrics].
 */
@OptIn(InternalStreamPackApi::class)
class CompositeEndpointWithMetricsFactory<T : Any>(
    val muxer: IMuxerInternal,
    val sink: ISinkWithMetricsInternal<T>
) : IEndpoint.Factory {
    override fun create(
        context: Context,
        dispatcherProvider: IDispatcherProvider
    ): IEndpointInternal {
        return CompositeEndpointWithMetrics(muxer, sink)
    }
}
