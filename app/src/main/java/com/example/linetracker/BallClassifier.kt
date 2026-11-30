package com.example.linetracker

import android.content.Context
import android.media.Image
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

class BallClassifier(context: Context) : AutoCloseable {
    data class Result(val ballProbability: Float, val isBall: Boolean, val available: Boolean)
    private val interpreter: Interpreter?
    private val inputWidth: Int
    private val inputHeight: Int
    private val ballIsOne: Boolean

    init {
        var loaded: Interpreter? = null; var w = 224; var h = 224; var outputOneMeansBall = false
        try {
            val bytes = context.assets.open("model.tflite").use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            model.put(bytes).rewind()
            loaded = Interpreter(model, Interpreter.Options().setNumThreads(2))
            val shape = loaded.getInputTensor(0).shape()
            if (shape.size >= 4) { h = shape[1]; w = shape[2] }
            outputOneMeansBall = runCatching { context.assets.open("model_labels.txt").bufferedReader().use { it.readText() }.contains("ball_output=1") }.getOrDefault(false)
        } catch (_: Exception) { loaded = null }
        interpreter = loaded; inputWidth = w; inputHeight = h; ballIsOne = outputOneMeansBall
    }

    fun classify(image: Image, point: BallTracker.Point): Result {
        val engine = interpreter ?: return Result(0f, false, false)
        val plane = image.planes[0]; val src = plane.buffer.duplicate()
        val crop = max(36f, point.radius * 5f)
        val left=(point.x-crop).coerceAtLeast(0f); val top=(point.y-crop).coerceAtLeast(0f)
        val right=(point.x+crop).coerceAtMost(image.width-1f); val bottom=(point.y+crop).coerceAtMost(image.height-1f)
        val input=ByteBuffer.allocateDirect(inputWidth*inputHeight*3*4).order(ByteOrder.nativeOrder())
        for(y in 0 until inputHeight) {
            val sy=(top+(bottom-top)*(y+.5f)/inputHeight).toInt().coerceIn(0,image.height-1)
            for(x in 0 until inputWidth) {
                val sx=(left+(right-left)*(x+.5f)/inputWidth).toInt().coerceIn(0,image.width-1)
                val o=sy*plane.rowStride+sx*plane.pixelStride
                input.putFloat(if(o<src.limit()) (src.get(o).toInt() and 255).toFloat() else 0f)
                input.putFloat(if(o+1<src.limit()) (src.get(o+1).toInt() and 255).toFloat() else 0f)
                input.putFloat(if(o+2<src.limit()) (src.get(o+2).toInt() and 255).toFloat() else 0f)
            }
        }
        input.rewind(); val output=Array(1){FloatArray(1)}
        return try { engine.run(input,output); val raw=output[0][0].coerceIn(0f,1f); val p=if(ballIsOne) raw else 1f-raw; Result(p,p>=.65f,true) }
        catch(_:Exception) { Result(0f,false,false) }
    }
    override fun close() { interpreter?.close() }
}
