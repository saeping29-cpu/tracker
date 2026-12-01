package com.example.linetracker

import android.content.Context
import android.media.Image
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.DataType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

class BallClassifier(context: Context) : AutoCloseable {
    data class Result(val ballProbability: Float, val isBall: Boolean, val available: Boolean)
    private val interpreter: Interpreter?
    private val inputWidth: Int
    private val inputHeight: Int
    private val ballIsOne: Boolean
    val available: Boolean get() = interpreter != null
    private val input: ByteBuffer
    private val output = Array(1) { FloatArray(1) }

    init {
        var loaded: Interpreter? = null; var w = 224; var h = 224; var outputOneMeansBall = false
        try {
            val bytes = context.assets.open("model.tflite").use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            model.put(bytes).rewind()
            loaded = Interpreter(model, Interpreter.Options().setNumThreads(2))
            val shape = loaded.getInputTensor(0).shape()
            require(shape.size == 4 && shape[0] == 1 && shape[3] == 3 && loaded.getInputTensor(0).dataType() == DataType.FLOAT32)
            require(loaded.getOutputTensor(0).shape().contentEquals(intArrayOf(1,1)) && loaded.getOutputTensor(0).dataType() == DataType.FLOAT32)
            h = shape[1]; w = shape[2]
            require(w in 16..512 && h in 16..512)
            val labels=context.assets.open("model_labels.txt").bufferedReader().use { it.readText() }
            require(labels.contains("ball_output=0") || labels.contains("ball_output=1"))
            outputOneMeansBall = labels.contains("ball_output=1")
        } catch (_: Exception) { loaded?.close(); loaded = null }
        interpreter = loaded; inputWidth = w; inputHeight = h; ballIsOne = outputOneMeansBall
        input = ByteBuffer.allocateDirect(inputWidth*inputHeight*3*4).order(ByteOrder.nativeOrder())
    }

    fun classify(image: Image, point: BallTracker.Point): Result {
        val engine = interpreter ?: return Result(0f, false, false)
        val plane = image.planes[0]; val src = plane.buffer.duplicate()
        val crop = max(36f, point.radius * 5f)
        val left=(point.x-crop).coerceAtLeast(0f); val top=(point.y-crop).coerceAtLeast(0f)
        val right=(point.x+crop).coerceAtMost(image.width-1f); val bottom=(point.y+crop).coerceAtMost(image.height-1f)
        if (plane.pixelStride < 3) return Result(0f,false,false)
        input.clear()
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
        input.rewind()
        return try { engine.run(input,output); val raw=output[0][0].coerceIn(0f,1f); val p=if(ballIsOne) raw else 1f-raw; Result(p,p>=.65f,true) }
        catch(_:Exception) { Result(0f,false,false) }
    }
    override fun close() { interpreter?.close() }
}
