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
package io.github.thibaultbee.streampack.core.elements.sources.audiorecord

import android.Manifest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTimestamp
import android.media.audiofx.AudioEffect
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.setStopped
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordEffect.Companion.isValidUUID
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordEffect.Factory.Companion.getFactoryForEffectType
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSource.Companion.availableEffect
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSource.Companion.isEffectAvailable
import io.github.thibaultbee.streampack.core.elements.utils.extensions.type
import io.github.thibaultbee.streampack.core.elements.utils.time.TimeUtils
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.util.UUID

/**
 * The [AudioRecordSource] class is an implementation of [IAudioSourceInternal] that captures audio
 * from [AudioRecord].
 */
@OptIn(InternalStreamPackApi::class)
internal abstract class AudioRecordSource : IAudioSourceInternal, IAudioRecordSource {
    private var audioRecord: AudioRecord? = null
    private var _minBufferSize: Int? = null
    override val minBufferSize: Int
        get() = _minBufferSize ?: throw IllegalStateException("Audio source is not initialized")

    private var processor: EffectProcessor? = null
    private var pendingAudioEffects = mutableListOf<UUID>()

    private val isRunning: Boolean
        get() = audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING

    final override val stateFlow: StateFlow<SourceState>
        field = MutableStateFlow<SourceState>(SourceState.Idle)

    /**
     * Follows whether this client is silenced (another app captures the microphone, or the
     * microphone access is turned off). Android 10+.
     */
    private val recordingCallback by lazy {
        @RequiresApi(Build.VERSION_CODES.Q)
        object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                updateSilencedState()
            }
        }
    }

    private val audioTimestamp = AudioTimestamp()

    protected abstract fun buildAudioRecord(
        config: AudioSourceConfig,
        bufferSize: Int
    ): AudioRecord

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun configure(config: AudioSourceConfig) {
        /**
         * [configure] might be called multiple times.
         * If audio source is already running, we need to prevent reconfiguration.
         */
        audioRecord?.let {
            if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Audio source is already running")
            } else {
                // Only the audio record: [release] is for the whole source (and overridden).
                // The effects are moved to the new audio record below.
                releaseAudioRecord()
            }
        }

        _minBufferSize = getMinBufferSize(config)

        audioRecord = buildAudioRecord(config, _minBufferSize!!).also {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                it.registerAudioRecordingCallback(Runnable::run, recordingCallback)
            }

            val previousEffects = processor?.getAll() ?: emptyList()
            processor?.clear()

            // Add effects
            processor = EffectProcessor(it.audioSessionId).apply {
                (previousEffects + pendingAudioEffects).forEach { effectType ->
                    try {
                        add(effectType)
                    } catch (t: Throwable) {
                        Logger.e(TAG, "Failed to add effect: $effectType: ${t.message}")
                    }
                }
                pendingAudioEffects.clear()
            }

            if (it.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalArgumentException("Failed to initialized audio source with config: $config")
            }
        }
    }

    override suspend fun startStream() {
        if (isRunning) {
            Logger.d(TAG, "Already running")
            return
        }
        val audioRecord = requireNotNull(audioRecord)

        processor?.setEnabled(true)

        stateFlow.value = SourceState.Starting
        try {
            audioRecord.startRecording()
        } catch (t: Throwable) {
            stateFlow.compareAndSet(SourceState.Starting, SourceState.Idle)
            throw t
        }
        stateFlow.compareAndSet(SourceState.Starting, SourceState.Streaming)
        // The client may be silenced from the start
        updateSilencedState()
    }

    override suspend fun stopStream() {
        stop(null)
    }

    /**
     * Stops the source because it can't capture anymore (for example, the capture authorization
     * has been revoked).
     *
     * Unlike [stopStream], the state becomes [SourceState.Interrupted] with [reason].
     */
    protected fun interrupt(reason: SourceState.Reason) {
        stop(SourceState.Interrupted(reason))
    }

    /**
     * @param interruptedState the state to set, or null for a normal stop
     */
    private fun stop(interruptedState: SourceState?) {
        if (!isRunning) {
            Logger.d(TAG, "Not running")
            interruptedState?.let { stateFlow.value = it }
            return
        }

        // Stop audio record
        audioRecord?.stop()

        processor?.setEnabled(false)
        if (interruptedState != null) {
            stateFlow.value = interruptedState
        } else {
            stateFlow.setStopped()
        }
    }

    override fun release() {
        stateFlow.setStopped()
        processor?.clear()
        processor = null

        releaseAudioRecord()
    }

    private fun releaseAudioRecord() {
        audioRecord?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                it.unregisterAudioRecordingCallback(recordingCallback)
            }
            it.release()
        }
        audioRecord = null
    }

    /**
     * Switches between [SourceState.Streaming] and [SourceState.Interrupted] with
     * [SourceState.Reason.SILENCED]. The source keeps running (and delivers silence) in both.
     */
    private fun updateSilencedState() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return
        }
        val isSilenced =
            audioRecord?.activeRecordingConfiguration?.isClientSilenced ?: return
        if (isSilenced) {
            if (stateFlow.compareAndSet(SourceState.Streaming, SILENCED)) {
                Logger.i(TAG, "Audio source is silenced")
            }
        } else {
            if (stateFlow.compareAndSet(SILENCED, SourceState.Streaming)) {
                Logger.i(TAG, "Audio source is not silenced anymore")
            }
        }
    }

    private fun getTimestampInUs(audioRecord: AudioRecord): Long {
        // Get timestamp from AudioRecord
        // If we can not get timestamp through getTimestamp, we timestamp audio sample.
        var timestamp: Long = -1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (audioRecord.getTimestamp(
                    audioTimestamp,
                    AudioTimestamp.TIMEBASE_MONOTONIC
                ) == AudioRecord.SUCCESS
            ) {
                timestamp = audioTimestamp.nanoTime / 1000 // to us
            }
        }

        // Fallback
        if (timestamp < 0) {
            timestamp = TimeUtils.currentTime()
        }

        return timestamp
    }


    override fun fillAudioFrame(
        buffer: ByteBuffer
    ): Long {
        val audioRecord = requireNotNull(audioRecord) { "Audio source is not initialized" }
        if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("Audio source is not recording")
        }

        val length = audioRecord.read(buffer, buffer.remaining())
        if (length <= 0) {
            throw IllegalArgumentException(audioRecordErrorToString(length))
        }
        return getTimestampInUs(audioRecord)
    }

    /**
     * Adds and enables an effect to the audio source.
     *
     * Get supported effects with [availableEffect].
     */
    override fun addEffect(effectType: UUID): Boolean {
        require(isValidUUID(effectType)) { "Unsupported effect type: $effectType" }
        require(isEffectAvailable(effectType)) { "Effect $effectType is not available" }

        val processor = processor
        return if (processor == null) {
            pendingAudioEffects.add(effectType)
            false
        } else {
            try {
                processor.add(effectType)
            } catch (t: Throwable) {
                Logger.e(TAG, "Failed to add effect: $effectType: ${t.message}")
                false
            }
        }
    }

    /**
     * Removes an effect from the audio source.
     */
    override fun removeEffect(effectType: UUID) {
        val processor = processor
        if (processor == null) {
            pendingAudioEffects.remove(effectType)
            return
        } else {
            processor.remove(effectType)
        }
    }

    companion object {
        private const val TAG = "AudioRecordSource"

        private val SILENCED = SourceState.Interrupted(SourceState.Reason.SILENCED)

        /**
         * Gets minimum buffer size for audio capture.
         */
        private fun getMinBufferSize(config: AudioSourceConfig): Int {
            val bufferSize = AudioRecord.getMinBufferSize(
                config.sampleRate,
                config.channelConfig,
                config.byteFormat
            )
            if (bufferSize <= 0) {
                throw IllegalArgumentException(audioRecordErrorToString(bufferSize))
            }
            return bufferSize
        }

        /**
         * Converts audio record error to string.
         */
        private fun audioRecordErrorToString(audioRecordError: Int) = when (audioRecordError) {
            AudioRecord.ERROR_INVALID_OPERATION -> "AudioRecord returns an invalid operation error"
            AudioRecord.ERROR_BAD_VALUE -> "AudioRecord returns a bad value error"
            AudioRecord.ERROR_DEAD_OBJECT -> "AudioRecord returns a dead object error"
            else -> "Unknown audio record error: $audioRecordError"
        }


        /**
         * Get available effects.
         *
         * @return [List] of supported effects.
         * @see AudioEffect
         */
        val availableEffect: List<UUID>
            get() = AudioRecordEffect.availableEffects

        /**
         * Whether the effect is available.
         *
         * @param effectType Effect type
         * @return true if effect is available
         */
        fun isEffectAvailable(effectType: UUID): Boolean {
            return AudioRecordEffect.isEffectAvailable(effectType)
        }
    }


    private class EffectProcessor(private val audioSessionId: Int) {
        private val audioEffects: MutableSet<AudioEffect> = mutableSetOf()

        init {
            require(audioSessionId >= 0) { "Invalid audio session ID: $audioSessionId" }
        }

        fun getAll(): List<UUID> {
            return audioEffects.map { it.type }
        }

        fun add(effectType: UUID): Boolean {
            require(isValidUUID(effectType)) { "Unsupported effect type: $effectType" }

            val previousEffect = audioEffects.firstOrNull { it.type == effectType }
            if (previousEffect != null) {
                Logger.w(TAG, "Effect ${previousEffect.descriptor.name} already enabled")
                return false
            }

            val factory = getFactoryForEffectType(effectType)
            factory.build(audioSessionId).let {
                audioEffects.add(it)
                return true
            }
        }

        fun setEnabled(enabled: Boolean) {
            audioEffects.forEach { it.enabled = enabled }
        }

        fun remove(effectType: UUID) {
            require(isValidUUID(effectType)) { "Unknown effect type: $effectType" }

            val effect = audioEffects.firstOrNull { it.descriptor.type == effectType }
            if (effect != null) {
                effect.release()
                audioEffects.remove(effect)
            }
        }

        fun release() {
            audioEffects.forEach { it.release() }
        }

        fun clear() {
            release()
            audioEffects.clear()
        }

        companion object {
            private const val TAG = "EffectProcessor"
        }
    }
}