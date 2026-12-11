package dev.nargarnd.xrbuddy.media.depth

/**
 * The last [size] model inputs and the model's output for each ([DepthEngine]). On the 3D desktop
 * many frames give the same input again: an app that redraws unchanged content, or a caret that
 * blinks between two states (hence more than one). Such an input reuses the output it had: the same
 * map, without the model's run. Depth thread only.
 *
 * The inputs are kept, not copied: [remember] takes the input array and gives back another one to
 * fill next (the oldest kept, once [size] are kept), so the depth thread copies nothing per frame.
 */
internal class SameInputs(private val size: Int) {
    private val inputs = ArrayDeque<FloatArray>()
    private val outputs = ArrayDeque<FloatArray>()

    /** The output kept for an input equal to [input] (every value bit for bit), or null. */
    fun find(input: FloatArray): FloatArray? {
        for (i in inputs.indices) if (inputs[i].contentEquals(input)) return outputs[i]
        return null
    }

    /**
     * Keeps [input] with the model's [output] for it. Returns the array to fill with the next input:
     * the oldest kept input once [size] are kept, else a new array of the same size. The caller must
     * not write to [input] or [output] after this.
     */
    fun remember(input: FloatArray, output: FloatArray): FloatArray {
        inputs.addFirst(input)
        outputs.addFirst(output)
        if (inputs.size <= size) return FloatArray(input.size)
        outputs.removeLast()
        return inputs.removeLast().takeIf { it.size == input.size } ?: FloatArray(input.size)
    }

    /** Forgets everything: another model (or accelerator) may give another output for the same input. */
    fun clear() { inputs.clear(); outputs.clear() }

    val count: Int get() = inputs.size
}
