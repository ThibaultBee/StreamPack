/*
 * Copyright (C) 2023 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.sources.video

import android.util.Size

/**
 * Interface to get the orientation of a source and the size of the surface it needs.
 */
interface ISourceInfoProvider : ISourceOrientation {
    /**
     * Gets the size of the surface to allocate to display the source.
     *
     * @param targetResolution the target resolution
     * @return the size of the surface to allocate
     */
    fun getSurfaceSize(targetResolution: Size): Size
}
