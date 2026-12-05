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
package io.github.thibaultbee.streampack.core.elements.endpoints

import android.content.Context
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.createDefaultTsServiceInfo
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.encoders.CodecConfig
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.CompositeEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.muxers.ts.TsMuxer
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.muxers.ts.data.TSServiceInfo
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.sinks.ContentSink
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.sinks.FileSink
import io.github.thibaultbee.streampack.core.elements.metrics.EmptyEndpointMetrics
import io.github.thibaultbee.streampack.core.elements.metrics.EndpointMetrics
import io.github.thibaultbee.streampack.core.elements.metrics.WithEndpointMetrics
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An implementation of [IEndpointInternal] where the endpoint is created based on the [MediaDescriptor].
 *
 * @param context The application context
 */
@OptIn(InternalStreamPackApi::class, ExperimentalCoroutinesApi::class)
open class DynamicEndpoint(
    private val context: Context,
    private val defaultDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher
) : IEndpointInternal, WithEndpointMetrics<Any> {
    private val coroutineScope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val mutex = Mutex()

    // Current endpoint
    private val endpointFlow = MutableStateFlow<IEndpointInternal?>(null)
    private val endpoint: IEndpointInternal?
        get() = endpointFlow.value

    // Endpoints
    private var mediaMuxerEndpoint: IEndpointInternal? = null
    private var flvFileEndpoint: IEndpointInternal? = null
    private var flvContentEndpoint: IEndpointInternal? = null
    private var tsFileEndpoint: IEndpointInternal? = null
    private var tsContentEndpoint: IEndpointInternal? = null
    private var srtEndpoint: IEndpointInternal? = null
    private var rtmpEndpoint: IEndpointInternal? = null

    /**
     * Mirrors the [isOpenFlow] of the current endpoint, so that a connection lost by the endpoint
     * is reported. [open] and [close] also set it directly so that it is up to date as soon as
     * they return.
     */
    private val _isOpenFlow = MutableStateFlow(false)
    override val isOpenFlow: StateFlow<Boolean> = _isOpenFlow.asStateFlow()

    private val _throwableFlow = MutableStateFlow<Throwable?>(null)
    override val throwableFlow: StateFlow<Throwable?> = _throwableFlow.asStateFlow()

    /**
     * Only available when the endpoint is opened.
     */
    override val info: IEndpoint.IEndpointInfo
        get() = endpoint?.info ?: throw IllegalStateException("Endpoint is not opened")

    override fun getInfo(type: MediaDescriptor.Type) = getEndpoint(type).getInfo(type)

    override val metrics: EndpointMetrics<Any>
        get() = (endpoint as? WithEndpointMetrics<Any>)?.metrics ?: EmptyEndpointMetrics

    init {
        // flatMapLatest stops mirroring the previous endpoint when the current one changes or is
        // cleared by close. Without endpoint, it is not opened.
        endpointFlow
            .flatMapLatest { endpoint -> endpoint?.isOpenFlow ?: emptyFlow() }
            .onEach { syncIsOpen() }
            .launchIn(coroutineScope)
        endpointFlow
            .flatMapLatest { endpoint -> endpoint?.throwableFlow ?: emptyFlow() }
            .onEach { throwable -> _throwableFlow.value = throwable }
            .launchIn(coroutineScope)
    }

    /**
     * Sets [isOpenFlow] from the current endpoint. Under [mutex] so that it does not interleave
     * with [open] and [close], which set it directly.
     */
    private suspend fun syncIsOpen() = mutex.withLock {
        _isOpenFlow.value = endpoint?.isOpenFlow?.value ?: false
    }

    private suspend fun safeEndpoint(block: suspend (IEndpointInternal) -> Unit) {
        val endpoint = requireNotNull(endpoint) { "Not opened" }
        block(endpoint)
    }

    override suspend fun open(descriptor: MediaDescriptor) {
        mutex.withLock {
            if (isOpenFlow.value) {
                Logger.w(TAG, "DynamicEndpoint is already opened")
                return
            }
            // Don't keep the error of a previous endpoint or connection
            _throwableFlow.value = null

            val endpoint = prepareEndpoint(descriptor)
            endpoint.open(descriptor)
            _isOpenFlow.emit(true)
            endpointFlow.emit(endpoint)
        }
    }

    override suspend fun addStreams(streamConfigs: List<CodecConfig>): Map<CodecConfig, Int> {
        require(streamConfigs.isNotEmpty()) { "At least one stream config must be provided" }
        return mutex.withLock {
            val endpoint = endpoint ?: throw IllegalStateException("Endpoint is not opened")
            endpoint.addStreams(streamConfigs)
        }
    }

    override suspend fun addStream(streamConfig: CodecConfig) = mutex.withLock {
        val endpoint = endpoint ?: throw IllegalStateException("Endpoint is not opened")
        endpoint.addStream(streamConfig)
    }

    override suspend fun write(frame: Frame, streamPid: Int) =
        safeEndpoint { endpoint -> endpoint.write(frame, streamPid) }

    override suspend fun startStream() = safeEndpoint { endpoint -> endpoint.startStream() }

    override suspend fun stopStream() {
        mutex.withLock {
            endpoint?.stopStream()
        }
    }

    override suspend fun close() {
        mutex.withLock {
            try {
                endpoint?.close()
            } finally {
                _isOpenFlow.emit(false)
                endpointFlow.emit(null)
            }
        }
    }

    override suspend fun release() {
        close()
        coroutineScope.coroutineContext.cancelChildren()
    }

    private fun prepareEndpoint(mediaDescriptor: MediaDescriptor): IEndpointInternal {
        val endpoint = getEndpoint(mediaDescriptor.type)

        if (endpoint is io.github.thibaultbee.streampack.core.elements.endpoints.composites.ICompositeEndpoint) {
            val muxer = endpoint.muxer
            if (muxer is TsMuxer) {
                // Clean up services
                muxer.removeServices()
                val serviceInfo = mediaDescriptor.getCustomData(TSServiceInfo::class.java)
                    ?: createDefaultTsServiceInfo()
                muxer.addService(serviceInfo)
            }
        }

        return endpoint
    }

    private fun getEndpoint(type: MediaDescriptor.Type): IEndpointInternal {
        return when (type.sinkType) {
            MediaSinkType.FILE -> when (type.containerType) {
                MediaContainerType.MP4, MediaContainerType.WEBM, MediaContainerType.OGG, MediaContainerType.THREEGP -> getMediaMuxerEndpoint()
                MediaContainerType.TS -> getTsFileEndpoint()
                MediaContainerType.FLV -> getFlvFileEndpoint()
            }

            MediaSinkType.CONTENT -> when (type.containerType) {
                MediaContainerType.MP4, MediaContainerType.WEBM, MediaContainerType.OGG, MediaContainerType.THREEGP -> getMediaMuxerEndpoint()
                MediaContainerType.TS -> getTsContentEndpoint()
                MediaContainerType.FLV -> getFlvContentEndpoint()
            }

            MediaSinkType.SRT -> getSrtEndpoint()

            MediaSinkType.RTMP -> getRtmpEndpoint()
        }
    }

    private fun getMediaMuxerEndpoint(): IEndpointInternal {
        if (mediaMuxerEndpoint == null) {
            mediaMuxerEndpoint = MediaMuxerEndpoint(context, ioDispatcher)
        }
        return mediaMuxerEndpoint!!
    }

    private fun getFlvFileEndpoint(): IEndpointInternal {
        if (flvFileEndpoint == null) {
            flvFileEndpoint = Endpoints.createFlvFileEndpoint(defaultDispatcher, ioDispatcher)
        }
        return flvFileEndpoint!!
    }

    private fun getFlvContentEndpoint(): IEndpointInternal {
        if (flvContentEndpoint == null) {
            flvContentEndpoint =
                Endpoints.createFlvContentEndpoint(context, defaultDispatcher, ioDispatcher)
        }
        return flvContentEndpoint!!
    }

    private fun getTsFileEndpoint(): IEndpointInternal {
        if (tsFileEndpoint == null) {
            tsFileEndpoint = CompositeEndpoint(
                TsMuxer(),
                FileSink(ioDispatcher)
            )
        }
        return tsFileEndpoint!!
    }

    private fun getTsContentEndpoint(): IEndpointInternal {
        if (tsContentEndpoint == null) {
            tsContentEndpoint = CompositeEndpoint(
                TsMuxer(), ContentSink(context, ioDispatcher)
            )
        }
        return tsContentEndpoint!!
    }

    private fun getSrtEndpoint(): IEndpointInternal {
        if (srtEndpoint == null) {
            srtEndpoint = Endpoints.createSrtEndpoint(null, ioDispatcher)
        }
        return srtEndpoint!!
    }

    private fun getRtmpEndpoint(): IEndpointInternal {
        if (rtmpEndpoint == null) {
            rtmpEndpoint = Endpoints.createRtmpEndpoint(defaultDispatcher, ioDispatcher)
        }
        return rtmpEndpoint!!
    }

    companion object {
        private const val TAG = "DynamicEndpoint"
    }
}

/**
 * A factory to build a [DynamicEndpoint].
 */
@OptIn(InternalStreamPackApi::class)
class DynamicEndpointFactory : IEndpoint.Factory {
    override fun create(
        context: Context,
        dispatcherProvider: IDispatcherProvider
    ): IEndpointInternal = DynamicEndpoint(
        context,
        dispatcherProvider.default,
        dispatcherProvider.io
    )
}
