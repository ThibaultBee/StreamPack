package io.github.thibaultbee.streampack.core.elements.processing.video.outputs

import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.processing.video.SurfaceInputInfo

interface ISurfaceOutput {
    val targetSurface: Surface
    val targetResolution: Size
    val type: OutputType

    /**
     * Computes the transform to draw a frame into [targetSurface].
     *
     * Called on the processor thread, for each frame.
     *
     * @param output the computed transform
     * @param input the texture transform of the frame
     * @param inputInfo the info of the input surface the frame comes from
     */
    fun updateTransformMatrix(output: FloatArray, input: FloatArray, inputInfo: SurfaceInputInfo)

    enum class OutputType {
        INTERNAL,
        BITMAP
    }
}