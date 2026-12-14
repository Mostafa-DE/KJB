package app.lyrify.ai

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer

/**
 * CTC emissions from Xenova/wav2vec2-base-960h `onnx/model_q4.onnx` (revision a19f851b), on the CPU, from a [session]
 * its caller opens on its own ONNX Runtime (the add-on's, or KJB's for read-along) and that this closes: input
 * `input_values` (batch, samples) float32 at 16 kHz, any length, output `logits` (batch, frames, 32) float32. Both are
 * bound by those names, else the model's first input and output. A float16 output is read as well (ONNX Runtime
 * converts it); the copy is sized by the output's shape.
 *
 * q4 (90 MB instead of fp32's 378 MB): only the linear layers are 4-bit (74 `com.microsoft:MatMulNBits` nodes, block 32,
 * no zero points, computed in float32); the 8 Convs stay fp32. The bench's model size test (2026-11-04, part 1) checked
 * that every op has an ONNX Runtime 1.30.0 CPU kernel on arm64, and that the timing method accepts the same songs with
 * it as with fp32. Not the fp16 file: that graph computes in float16, and on arm64 ONNX Runtime runs its 16-group
 * positional Conv in `FusedConvFp16`, which pre-packs the weights past its buffer (the native crash on the phone) and
 * gives every group the first group's bias (microsoft/onnxruntime#33598, in no release up to 1.31.1).
 */
class CtcModel(private val session: OrtSession) : AutoCloseable {
    private val inputName: String = bind(session.inputNames, INPUT)
    private val outputName: String = bind(session.outputNames, OUTPUT)

    init {
        val length = (session.inputInfo.getValue(inputName).info as? TensorInfo)?.shape?.lastOrNull()
        if (length != null && length >= 0) fail("the wav2vec2 model takes a fixed length ($length); a dynamic one is needed")
    }

    /** The log-probabilities of one window of the stem, normalised over the window first. */
    fun emissions(window: FloatArray): Emissions {
        val x = Ctc.normalizeAudio(window)
        return OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { tensor ->
            session.run(mapOf(inputName to tensor), setOf(outputName)).use { result ->
                val logits = result.get(0) as OnnxTensor
                val info = logits.info as TensorInfo
                val shape = info.shape
                check(shape.size == 3 && shape[0] == 1L && shape[2] == Ctc.CLASSES.toLong() && shape[1] in 0..x.size.toLong()) {
                    "unexpected wav2vec2 output ${shape.contentToString()}"
                }
                check(info.type == OnnxJavaType.FLOAT || info.type == OnnxJavaType.FLOAT16) { "unexpected wav2vec2 output type ${info.type}" }
                val values = shape[1].toInt() * Ctc.CLASSES
                val buffer = checkNotNull(logits.floatBuffer) { "no float view of the wav2vec2 output" }
                check(buffer.remaining() >= values) { "wav2vec2 output holds ${buffer.remaining()} values, its shape $values" }
                Emissions.fromLogits(FloatArray(values).also { buffer.get(it) }, Ctc.CLASSES)
            }
        }
    }

    /** [wanted] when the model has it, else its first name. */
    private fun bind(names: Set<String>, wanted: String): String =
        if (wanted in names) wanted else names.firstOrNull() ?: fail("the wav2vec2 model has no $wanted or other name to bind")

    /** Closes the model and throws: a model file that is not what the engine expects. */
    private fun fail(problem: String): Nothing {
        close()
        throw IllegalArgumentException(problem)
    }

    override fun close() {
        session.close()
    }

    private companion object {
        const val INPUT = "input_values"
        const val OUTPUT = "logits"
    }
}
