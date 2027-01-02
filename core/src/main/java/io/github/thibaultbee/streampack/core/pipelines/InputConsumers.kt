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
package io.github.thibaultbee.streampack.core.pipelines

import io.github.thibaultbee.streampack.core.logger.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The consumers of one input, and the source configuration each of them needs.
 *
 * - The first consumer to start starts the input; the last one to stop stops it.
 * - The input configuration is the merge of the consumers' configurations. Whether it can change
 * while the input streams depends on the input: see [Input.setSourceConfig].
 *
 * A consumer is what an output uses to consume this input. Its state only changes under [mutex], one per input, so
 * the audio and video inputs never wait for each other.
 *
 * @param input what this class needs from the input
 * @param dispatcher the dispatcher the input is called on
 * @param onInputRunningChanged called with `true` once a consumer has started the input, and with
 * `false` once the last consumer has stopped it
 */
internal class InputConsumers<C : Any>(
    private val input: Input<C>,
    private val dispatcher: CoroutineDispatcher,
    private val onInputRunningChanged: (isRunning: Boolean) -> Unit
) {
    private val mutex = Mutex()

    /**
     * The consumers that can start, until they are unregistered (their connection is closed).
     * Guarded by itself.
     */
    private val registered: MutableSet<Any> = HashSet()

    // Only accessed with [mutex]
    private val configs: MutableMap<Any, C> = HashMap()
    private val started: MutableSet<Any> = HashSet()

    /**
     * @param checkCanRegister throws if [consumer] can't consume this input next to the given
     * registered consumers
     */
    fun register(consumer: Any, checkCanRegister: (registered: Set<Any>) -> Unit = {}) =
        synchronized(registered) {
            checkCanRegister(registered)
            registered += consumer
        }

    /**
     * Throws if [consumer] is unregistered: its connection is closed.
     */
    fun checkIsRegistered(consumer: Any) =
        check(synchronized(registered) { consumer in registered }) { "Connection is closed" }

    /**
     * Sets the source configuration [consumer] needs.
     *
     * @throws Throwable if [config] is not compatible with the other consumers' configurations, or
     * if the input refuses the merged configuration
     */
    suspend fun setSourceConfig(consumer: Any, config: C) = withLock {
        checkIsRegistered(consumer)
        input.setSourceConfig(input.merge(configs.filterKeys { it != consumer }.values + config))
        configs[consumer] = config
    }

    /**
     * Removes the source configuration of [consumer], if any, and applies the merge of the remaining
     * ones to the input. It is a clean-up: an error of the input is only logged.
     */
    suspend fun invalidateSourceConfig(consumer: Any) = withLock {
        if ((configs.remove(consumer) == null) || configs.isEmpty()) {
            return@withLock
        }
        try {
            input.setSourceConfig(input.merge(configs.values))
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't apply the ${input.name} source config: ${t.message}")
        }
    }

    /**
     * Starts [consumer]. It starts the input if needed.
     */
    suspend fun start(consumer: Any) = withLock {
        checkIsRegistered(consumer)
        if (consumer in started) {
            return@withLock
        }
        checkCanFeed(configs[consumer])
        input.start()
        started += consumer
        onInputRunningChanged(true)
    }

    /**
     * Stops [consumer]. It stops the input if [consumer] was the last one. It is idempotent.
     */
    suspend fun stop(consumer: Any) = withLock { stopUnsafe(consumer) }

    /**
     * Stops [consumer] and forgets it: its configuration doesn't count anymore, and it can't
     * start again.
     */
    suspend fun unregister(consumer: Any) = withLock {
        synchronized(registered) { registered -= consumer }
        stopUnsafe(consumer)
        configs.remove(consumer)
    }

    private suspend fun stopUnsafe(consumer: Any) {
        if (!started.remove(consumer) || started.isNotEmpty()) {
            return
        }
        try {
            input.stop()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't stop the ${input.name} input: ${t.message}")
        }
        onInputRunningChanged(false)
    }

    /**
     * Throws if the input can't feed a consumer that needs [config].
     */
    private fun checkCanFeed(config: C?) {
        val name = input.name
        require(input.hasSource) { "At least one $name source must be provided" }
        if (config != null) {
            val inputConfig = requireNotNull(input.sourceConfig) {
                "Input $name source config is not set"
            }
            require(input.isCompatible(config, inputConfig)) {
                "Output $name source config is not compatible with input $name source config"
            }
        }
    }

    private suspend fun withLock(block: suspend () -> Unit) =
        withContext(dispatcher) { mutex.withLock { block() } }

    /**
     * What [InputConsumers] needs from an input.
     */
    interface Input<C : Any> {
        /**
         * The media of the input, for the messages: "audio" or "video".
         */
        val name: String
        val hasSource: Boolean
        val sourceConfig: C?

        /**
         * Merges the consumers' configurations into the input configuration.
         *
         * @throws Throwable if they are not compatible
         */
        fun merge(configs: Collection<C>): C

        /**
         * Whether the input configured with [inputConfig] can feed a consumer that needs
         * [config].
         */
        fun isCompatible(config: C, inputConfig: C): Boolean

        /**
         * Applies the merged configuration.
         *
         * @throws Throwable if the input can't apply it, for example because it streams and can't be
         * reconfigured meanwhile
         */
        suspend fun setSourceConfig(config: C)
        suspend fun start()
        suspend fun stop()
    }

    private companion object {
        private const val TAG = "InputConsumers"
    }
}
