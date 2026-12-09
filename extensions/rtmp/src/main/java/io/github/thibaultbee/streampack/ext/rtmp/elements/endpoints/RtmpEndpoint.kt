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
package io.github.thibaultbee.streampack.ext.rtmp.elements.endpoints

import android.content.Context
import io.github.komedia.komuxer.amf.AmfVersion
import io.github.komedia.komuxer.flv.tags.FLVTag
import io.github.komedia.komuxer.flv.tags.audio.AudioData
import io.github.komedia.komuxer.flv.tags.video.VideoData
import io.github.komedia.komuxer.rtmp.RtmpConnectionBuilder
import io.github.komedia.komuxer.rtmp.client.RtmpClient
import io.github.komedia.komuxer.rtmp.client.RtmpClientSettings
import io.github.komedia.komuxer.rtmp.connect
import io.github.komedia.komuxer.rtmp.messages.command.StreamPublishType
import io.github.komedia.komuxer.rtmp.util.metrics.RtmpMetrics
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.encoders.CodecConfig
import io.github.thibaultbee.streampack.core.elements.endpoints.ClosedException
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpointInternal
import io.github.thibaultbee.streampack.core.elements.endpoints.composites.CompositeEndpoint.EndpointInfo
import io.github.thibaultbee.streampack.core.elements.metrics.WithEndpointMetrics
import io.github.thibaultbee.streampack.core.elements.utils.MergedClosingChannel
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import io.github.thibaultbee.streampack.ext.flv.elements.endpoints.composites.muxer.FlvMuxerInfo
import io.github.thibaultbee.streampack.ext.flv.elements.endpoints.composites.muxer.utils.FlvTagBuilder
import io.github.thibaultbee.streampack.ext.flv.elements.endpoints.composites.muxer.utils.CloseableFlvTag
import io.github.thibaultbee.streampack.ext.rtmp.configuration.mediadescriptor.RtmpMediaDescriptor
import io.ktor.network.selector.SelectorManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.EOFException
import java.io.IOException
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * An endpoint that send frame to an RTMP server.
 */
@OptIn(InternalStreamPackApi::class)
class RtmpEndpoint internal constructor(
    defaultDispatcher: CoroutineDispatcher, val ioDispatcher: CoroutineDispatcher
) : IEndpointInternal, WithEndpointMetrics<RtmpRawMetrics> {
    private val coroutineScope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val mutex = Mutex()

    private val metricsLock = Any()
    private var frameDropped = 0L
    private var audioFrameDropped = 0L
    private var videoFrameDropped = 0L

    private var payloadSendDroppedSize = 0L
    private var audioPayloadSendDroppedSize = 0L
    private var videoPayloadSendDroppedSize = 0L

    /**
     * One bounded input per stream: a queued tag holds an encoder output buffer, so dropping the
     * oldest tags gives buffers back to the encoder when the writer is slow. With separate inputs,
     * a burst of one stream never drops the other.
     * A dropped tag is handled like a failed write, see [onTagLost].
     */
    private val flvTagChannel = MergedClosingChannel<CloseableFlvTag>(
        AUDIO_TAG_CHANNEL_SIZE,
        VIDEO_TAG_CHANNEL_SIZE,
        BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { closeableFlvTag -> onTagLost(closeableFlvTag.tag) }
    )
    private val flvTagBuilder =
        FlvTagBuilder(flvTagChannel.firstInput, flvTagChannel.secondInput)

    private val selectorManager = SelectorManager(ioDispatcher)
    private val connectionBuilder = RtmpConnectionBuilder(selectorManager)
    private var rtmpClient: RtmpClient? = null

    /**
     * Whether the stream is published. Frames received before are dropped: they would be queued
     * while `publish` is pending and could push the sequence header out of [flvTagChannel].
     */
    private val _isStreamingFlow = MutableStateFlow(false)

    private var startUpTimestamp = INVALID_TIMESTAMP
    private val timestampMutex = Mutex()

    private val syncMetrics: RtmpMetrics
        get() {
            val metrics =
                rtmpClient?.metrics ?: return RtmpMetrics.ZERO
            return synchronized(metricsLock) {
                metrics.copy(
                    messagesSendDropped = metrics.messagesSendDropped + frameDropped,
                    audioMessagesSendDropped = metrics.audioMessagesSendDropped + audioFrameDropped,
                    videoMessagesSendDropped = metrics.videoMessagesSendDropped + videoFrameDropped,
                    payloadSendDroppedSize = metrics.payloadSendDroppedSize + payloadSendDroppedSize,
                    audioPayloadSendDroppedSize = metrics.audioPayloadSendDroppedSize + audioPayloadSendDroppedSize,
                    videoPayloadSendDroppedSize = metrics.videoPayloadSendDroppedSize + videoPayloadSendDroppedSize
                )
            }
        }

    private val rtmpRawMetrics = RtmpRawMetrics(
        clientProvider = { rtmpClient },
        metricsProvider = { syncMetrics }
    )

    override val metrics: RtmpEndpointMetrics
        get() = RtmpEndpointMetrics(rtmpRawMetrics)

    private val _isOpenFlow = MutableStateFlow(false)
    override val isOpenFlow = _isOpenFlow.asStateFlow()

    override val info: IEndpoint.IEndpointInfo = EndpointInfo(FlvMuxerInfo)

    override fun getInfo(type: MediaDescriptor.Type) = EndpointInfo(FlvMuxerInfo)

    private val _throwableFlow = MutableStateFlow<Throwable?>(null)
    override val throwableFlow: StateFlow<Throwable?> = _throwableFlow.asStateFlow()

    init {
        coroutineScope.launch {
            flvTagChannel.useConsumeEach { closeableFlvTag ->
                write(closeableFlvTag.tag)
            }
        }
    }

    private fun resetMetrics() {
        synchronized(metricsLock) {
            frameDropped = 0L
            audioFrameDropped = 0L
            videoFrameDropped = 0L

            payloadSendDroppedSize = 0L
            audioPayloadSendDroppedSize = 0L
            videoPayloadSendDroppedSize = 0L
        }
    }

    private suspend fun <T> safeClient(block: suspend (RtmpClient) -> T): T {
        val rtmpClient = requireNotNull(rtmpClient) { "Not opened" }
        require(!rtmpClient.isClosed) { "Connection closed" }
        return mutex.withLock { block(rtmpClient) }
    }

    override suspend fun open(descriptor: MediaDescriptor) =
        open(RtmpMediaDescriptor(descriptor))

    private suspend fun open(descriptor: RtmpMediaDescriptor) {
        withContext(ioDispatcher) {
            mutex.withLock {
                if (rtmpClient?.isClosed == false) {
                    Logger.w(TAG, "Already opened")
                    return@withContext
                }

                resetMetrics()
                // Don't keep the error of a previous connection
                _throwableFlow.value = null
                val client = if (descriptor.connectInfo != null) {
                    connectionBuilder.connect(
                        descriptor.uri.toString(),
                        RtmpClientSettings(connectInfo = descriptor.connectInfo)
                    )
                } else {
                    connectionBuilder.connect(descriptor.uri.toString())
                }
                rtmpClient = client.apply {
                    _isOpenFlow.emit(true)

                    socketContext.invokeOnCompletion { throwable ->
                        rtmpClient = null

                        _isStreamingFlow.value = false
                        _isOpenFlow.tryEmit(false)
                        if (throwable != null) {
                            Logger.e(TAG, "RTMP connection closed with error: $throwable")
                            if (throwable !is EOFException) {
                                _throwableFlow.tryEmit(ClosedException(throwable))
                            } else {
                                _throwableFlow.tryEmit(
                                    ClosedException(
                                        "Connection lost",
                                        IOException(throwable)
                                    )
                                )
                            }
                        } else {
                            Logger.i(TAG, "RTMP connection closed")
                        }
                    }
                }
            }
        }
    }

    private suspend fun getStartUpTimestamp(ptsInUs: Long): Long = timestampMutex.withLock {
        // FLV timestamps start at 0
        if (startUpTimestamp == INVALID_TIMESTAMP) {
            startUpTimestamp = ptsInUs
        }
        startUpTimestamp
    }

    private fun countDropped(flvTag: FLVTag) {
        synchronized(metricsLock) {
            val payloadSize = flvTag.data.getSize(AmfVersion.AMF0)
            frameDropped++
            payloadSendDroppedSize += payloadSize
            if (flvTag.data is AudioData) {
                audioFrameDropped++
                audioPayloadSendDroppedSize += payloadSize
            } else if (flvTag.data is VideoData) {
                videoFrameDropped++
                videoPayloadSendDroppedSize += payloadSize
            }
        }
    }

    /**
     * To call for a tag that was dropped from the queue or could not be written.
     * A lost sequence header is sent again.
     */
    private fun onTagLost(flvTag: FLVTag) {
        countDropped(flvTag)
        flvTagBuilder.onTagLost(flvTag.data)
    }

    private suspend fun write(flvTag: FLVTag) {
        try {
            safeClient { rtmpClient ->
                rtmpClient.write(flvTag)
            }
        } catch (_: TimeoutCancellationException) {
            Logger.w(TAG, "Frame dropped due to timeout")
            onTagLost(flvTag)
        } catch (t: Throwable) {
            Logger.w(TAG, "Error while writing FLV data: $t")
            // Socket is closed automatically on error
        }
    }

    override suspend fun write(
        frame: Frame, streamPid: Int
    ) {
        if (!_isOpenFlow.value || !_isStreamingFlow.value) {
            frame.close()
            return
        }
        val startUpTimestamp = getStartUpTimestamp(frame.ptsInUs)
        val ts = ((frame.ptsInUs - startUpTimestamp) / 1000).toInt()
        flvTagBuilder.write(frame, ts, streamPid)
    }

    override suspend fun addStreams(streamConfigs: List<CodecConfig>): Map<CodecConfig, Int> {
        require(streamConfigs.isNotEmpty()) { "At least one stream must be provided" }
        return flvTagBuilder.addStreams(streamConfigs)
    }

    override suspend fun addStream(streamConfig: CodecConfig) =
        flvTagBuilder.addStream(streamConfig)

    override suspend fun startStream() {
        safeClient { rtmpClient ->
            rtmpClient.createStream()
            rtmpClient.publish(StreamPublishType.LIVE)

            rtmpClient.writeSetDataFrame(
                flvTagBuilder.metadata
            )
        }
        _isStreamingFlow.value = true
    }

    override suspend fun stopStream() {
        _isStreamingFlow.value = false
        try {
            mutex.withLock {
                if (rtmpClient?.isClosed == false) {
                    rtmpClient?.deleteStream()
                }
            }
        } catch (t: Throwable) {
            Logger.w(TAG, "Error while stopping stream: $t")
        } finally {
            flvTagChannel.clear()
            flvTagBuilder.clearStreams()
            timestampMutex.withLock {
                startUpTimestamp = INVALID_TIMESTAMP
            }
        }
    }

    override suspend fun close() {
        _isStreamingFlow.value = false
        mutex.withLock {
            try {
                rtmpClient?.close()
            } finally {
                rtmpClient = null
            }
        }
    }

    override suspend fun release() {
        selectorManager.close()
        coroutineScope.cancel()
    }

    companion object {
        private const val TAG = "RtmpEndpoint"

        private const val INVALID_TIMESTAMP = -1L

        /**
         * Sizes of the audio and video inputs. Each stays below the number of output buffers of its
         * encoder, as queued tags hold them.
         */
        private const val AUDIO_TAG_CHANNEL_SIZE = 8
        private const val VIDEO_TAG_CHANNEL_SIZE = 4

        init {
            System.setProperty("kotlinx.io.pool.size.bytes", "4194304") // 4MB
        }
    }
}

/**
 * A factory to build a [RtmpEndpoint].
 */
@OptIn(InternalStreamPackApi::class)
class RtmpEndpointFactory : IEndpoint.Factory {
    override fun create(
        context: Context, dispatcherProvider: IDispatcherProvider
    ): IEndpointInternal = RtmpEndpoint(dispatcherProvider.default, dispatcherProvider.io)
}
