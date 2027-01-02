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
package io.github.thibaultbee.streampack.core.elements.processing.video

import android.util.Size
import io.github.thibaultbee.streampack.core.elements.sources.video.ISourceOrientation

/**
 * Describes the frames of an input surface of a surface processor.
 *
 * It belongs to the input surface, not to the outputs: a frame is always drawn with the info of the
 * source that produced it, even when frames of the previous source are still queued while the
 * source is being replaced.
 *
 * @param surfaceSize the size the input surface has been created with
 * @param orientation the orientation and the mirroring of the source
 */
class SurfaceInputInfo(
    val surfaceSize: Size,
    val orientation: ISourceOrientation
) {
    override fun toString() =
        "SurfaceInputInfo(surfaceSize=$surfaceSize, orientation=$orientation)"
}
