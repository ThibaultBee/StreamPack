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
package io.github.thibaultbee.streampack.ext.flv.elements.endpoints.composites.muxer.utils

import io.github.komedia.komuxer.flv.tags.FLVTag
import io.github.thibaultbee.streampack.core.logger.Logger

/**
 * An [FLVTag] that owns its resources: closing it closes the tag data and calls [onClose], for
 * example to release the frame the tag was built from.
 *
 * @param tag The FLV tag.
 * @param onClose The action to be executed when the tag is no longer needed.
 */
class CloseableFlvTag(
    val tag: FLVTag,
    private val onClose: () -> Unit = {}
) : AutoCloseable {
    override fun close() {
        try {
            tag.data.close()
        } catch (t: Throwable) {
            Logger.e(TAG, "Error while closing FLVTag data: $t")
        } finally {
            onClose()
        }
    }

    companion object {
        private const val TAG = "CloseableFlvTag"
    }
}
