package dev.nargarnd.xrbuddy.media.depth

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import dev.nargarnd.xrbuddy.text.us
import org.tensorflow.lite.DataType
import org.tensorflow.lite.InterpreterApi
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * One normalized depth map: [bytes] holds width x height values, top row first, 255 = nearest.
 * [sourceTime] is the timestamp of the frame it was computed from (SurfaceTexture clock, ns).
 */
class DepthMap(val width: Int, val height: Int, val bytes: ByteBuffer, val sourceTime: Long = 0)

/** Debug switches of the depth engine. */
object DepthDebug {
    /**
     * Normalise each map on a second thread while the model runs on the next input (diag
     * `sbs:depthoverlap:<0|1>`); off: the depth thread waits for each map's normalising,
     * as before (it still runs on the second thread, so the normaliser is never shared).
     */
    @Volatile var overlap = true

    /**
     * Makes the NPU setup test fail after the model has been compiled and run on the NPU (diag
     * `npu:failtest:<0|1>`): a setup that fails as it can on a phone the NPU path isn't verified on.
     */
    @Volatile var npuFailTest = false

    /**
     * An input equal to one of the last two reuses that one's model output ([SameInputs]); off (diag
     * `sbs:depthsame:0`): every input runs the model, as before. The inputs are compared and counted
     * either way, so the share of equal inputs can be measured with the model running.
     */
    @Volatile var skipSameInput = true

    /**
     * Makes the model give unusable maps (diag `depth:badmap:<nan|inf|const|fail>[:<gpu|gpu32|cpu>]`), as
     * the Pixel 11 Pro XL's GPU seems to (#196): on the NPU and every path up to [upTo] in the
     * fallback order, so the fallback can be seen on a phone whose GPU works. null: off.
     */
    @Volatile var badMap: BadMap? = null
        set(v) { field = v; badMapChanges++ }

    /** Counts the changes of [badMap]: an engine then forgets its kept outputs, which it may have corrupted. */
    @Volatile var badMapChanges = 0
        private set

    class BadMap(val kind: Kind, val upTo: DepthPerf.Step) {
        enum class Kind { Nan, Inf, Const, Fail }

        /** Whether it applies to the path [step] (null: the NPU). */
        fun appliesTo(step: DepthPerf.Step?) = step == null || step <= upTo

        /** Every value NaN; every 50th value +Inf (the rest as it was); one value everywhere; or the run fails (#249). */
        fun corrupt(raw: FloatArray) {
            when (kind) {
                Kind.Nan -> raw.fill(Float.NaN)
                Kind.Inf -> for (i in raw.indices step 50) raw[i] = Float.POSITIVE_INFINITY
                Kind.Const -> raw.fill(1f)
                Kind.Fail -> error("diag depth:badmap:fail")
            }
        }

        override fun toString() = "${kind.name.lowercase()} up to ${upTo.label}"
    }
}

/**
 * What the depth engine that ran last saw (#196), for the device report: the path it runs on, the
 * last raw map's range and the maps it found unusable. Written by the engine's threads, read by
 * the report.
 */
class DepthHealth(val profile: DepthEngine.Profile) {
    @Volatile var path = "loading"
    @Volatile var maps = 0
    @Volatile var badMaps = 0
    /** Model runs that failed with an error (#249). */
    @Volatile var failedRuns = 0
    /** Times the model was compiled anew after failed runs. */
    @Volatile var compiledAnew = 0
    @Volatile var lastMin = Float.NaN
    @Volatile var lastMax = Float.NaN
    @Volatile var lastNonFinite = 0
    @Volatile var lastSampled = 0
    @Volatile var lastFlat = false
    /** Alarms where the model still gave a usable map of the test picture: the picture caused them. */
    @Volatile var alarmsCleared = 0
    /** The fallbacks this engine took, in order. */
    @Volatile var fallbacks = ""

    override fun toString() = "${profile.name} on $path" + (if (path == "GPU") " (LiteRT's default precision)" else "") + "; last raw map " +
        (if (lastMin.isNaN()) "no finite value" else "%.4g..%.4g".us(lastMin, lastMax)) +
        ", $lastNonFinite of $lastSampled sampled values not numbers" + (if (lastFlat) ", no usable range" else "") +
        "; unusable maps $badMaps of $maps model runs" + (if (failedRuns > 0) "; failed runs $failedRuns, model compiled anew $compiledAnew times" else "") + (if (alarmsCleared > 0) "; alarms the test picture cleared $alarmsCleared" else "") +
        fallbacks.ifEmpty { "; no fallback" }

    companion object {
        /** The engine that ran last. */
        @Volatile var last: DepthHealth? = null
    }
}

/**
 * Monocular depth for Immersive 3D. A relative-depth model (Depth Anything style: RGB in, NCHW
 * with ImageNet normalization or NHWC in [0,1], one inverse-depth plane out, larger = nearer)
 * runs on its own thread as a LiteRT 2 CompiledModel on the GPU, falling back to the CPU. (The
 * LiteRT 1 GPU delegate rejected Depth Anything V2: its ViT concatenates 3D tensors, which only the
 * newer GPU backend handles.) The GL thread hands over each new frame whenever the worker is idle
 * ([acquireInput] / [submit]): the input tensor itself, prepared on the GPU, or a
 * downscaled RGBA frame where float render targets are missing. It picks up the newest result with
 * [poll], so video keeps its own frame rate and depth simply follows as fast as the model allows.
 *
 * The model is Depth Anything 3 Small (Apache-2.0, #57), float32, exported by
 * tools/depth-export/export_depth_model.py and bundled uncompressed in the APK, one file per input
 * size, picked by [Profile]: 546x308 for video (~34 ms per inference on the GPU of the POCO F8 Ultra,
 * ~27 ms on its NPU) and 392x224 for games (~15 ms on the NPU: depth keeps up with 60 fps better, at
 * the cost of fine detail). It replaced Depth Anything V2 Small (~30 ms GPU, ~18 ms NPU at 546x308)
 * for fewer artifacts at the edges of near objects, judged on the glasses.
 * One file holding both sizes as signatures sharing the weights ran markedly slower, so they stay
 * apart. The two files share 99 % of their weights, though, so the APK carries the game model as a
 * delta against the video one ([ModelDelta]), rebuilt once in app storage the first time the game
 * profile runs. A model at [modelFile] in app storage overrides both, for trying other models
 * without a rebuild.
 *
 * With Qualcomm's runtime set up ([NpuRuntime]) the model runs on the Snapdragon NPU
 * instead, from LiteRT's compile cache. When it isn't compiled for this phone build yet (a system
 * or app update), the engine starts on the GPU, compiles for the NPU in the background and switches
 * over; any NPU error falls back to the GPU.
 *
 * A model that gives unusable maps (values that aren't numbers, or one depth for a picture with
 * detail, [checkMap]) a few times in a row falls back: the NPU to the GPU, the GPU to the GPU in
 * fp32, then to the CPU; with no path left, AI 3D is off on this phone ([DepthPerf.fallback], #196).
 * Runs that fail with an error a few times in a row do the same ([onFailedRuns], #249).
 */
class DepthEngine private constructor(
    private val source: Source,
    private val profile: Profile,
    private val log: (String) -> Unit,
    private val npu: NpuRuntime? = null,
    /** Identifies the model for [NpuRuntime]'s compile records ([modelKey] in the companion). */
    private val modelKey: String,
) {
    /**
     * Which bundled model to run: an APK asset, or a [delta] against the video model to rebuild it
     * from (the build packs the game model that way; a build without the delta bundles the asset).
     */
    enum class Profile(val asset: String, val delta: String? = null) {
        Video("models/depth_anything_3_small_308x546.tflite"),
        Game("models/depth_anything_3_small_224x392.tflite", "models/depth_anything_3_small_224x392.delta"),
    }

    /** Where the model comes from: a file in app storage or an uncompressed APK asset. */
    private sealed interface Source {
        val name: String
        fun map(): ByteBuffer
        fun compile(options: CompiledModel.Options, env: Environment): CompiledModel

        class Path(val file: File) : Source {
            override val name: String get() = file.path
            override fun map(): ByteBuffer = FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
            override fun compile(options: CompiledModel.Options, env: Environment) =
                CompiledModel.create(file.path, options, env)
        }

        class Asset(val assets: AssetManager, override val name: String) : Source {
            override fun map(): ByteBuffer = assets.openFd(name).use { fd ->
                FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
            }
            override fun compile(options: CompiledModel.Options, env: Environment) =
                CompiledModel.create(assets, name, options, env)
        }

        /**
         * A model rebuilt from the APK asset [delta] against [base] into app storage, the first time
         * it is needed (on the depth thread, as it copies ~93 MB). The file is named
         * after the model's checksum, so a new APK with another model rebuilds it, and it is only
         * kept once it matched that checksum. If the rebuild fails, [base] runs instead.
         */
        class Rebuilt(private val context: Context, private val delta: String, private val base: Asset, private val log: (String) -> Unit) : Source {
            private var file: File? = null
            private var failed = false
            override val name: String get() = file?.path ?: if (failed) base.name else "$delta (rebuilt from ${base.name})"
            override fun map(): ByteBuffer = current().map()
            override fun compile(options: CompiledModel.Options, env: Environment) = current().compile(options, env)

            private fun current(): Source {
                file?.let { return Path(it) }
                if (failed) return base
                val f = synchronized(REBUILD_LOCK) {
                    runCatching { rebuild() }.onFailure { log("Depth: could not rebuild $delta (${it.message}); running ${base.name}") }.getOrNull()
                }
                if (f == null) { failed = true; return base }
                file = f
                return Path(f)
            }

            /**
             * The rebuilt file could not be read or compiled: delete it, so the next start rebuilds
             * it instead of failing on it again (it is only kept after matching its checksum, so this
             * takes damage on disk after that).
             */
            fun discard() {
                file?.let { log("Depth: discarding ${it.name}; it is rebuilt at the next start"); it.delete() }
                file = null
            }

            private fun rebuild(): File {
                // First: an old model's file must not take the free space the rebuild needs.
                pruneRebuilt(context, log)
                val t = SystemClock.uptimeMillis()
                val (out, rebuilt) = ModelDelta.rebuildInto(
                    rebuiltDir(context),
                    delta.substringAfterLast('/').substringBeforeLast('.'),
                    openDelta = { context.assets.open(delta) },
                    base = { base.map() },
                )
                if (rebuilt) log("Depth: rebuilt ${out.name} from ${base.name} in ${SystemClock.uptimeMillis() - t} ms")
                return out
            }
        }
    }

    @Volatile var inputWidth = 0; private set
    @Volatile var inputHeight = 0; private set
    @Volatile var ready = false; private set

    /** Debug: flip near/far if a model turns out to output depth instead of inverse depth. */
    @Volatile var invert = false

    /** Called on a depth thread after each new result, once the worker can take the next input. */
    @Volatile var onResult: (() -> Unit)? = null

    /**
     * Called on the depth thread as soon as the engine can take a new input: once the model's output
     * is read, before it is normalised on [normThread]. The renderer offers the next
     * picture then instead of waiting for the published map.
     */
    @Volatile var onIdle: (() -> Unit)? = null

    private val thread = HandlerThread("depth").apply { start() }
    private val handler = Handler(thread.looper)
    /** Normalises and publishes each map, so the model can run on the next input meanwhile. */
    private val normThread = HandlerThread("depth-norm").apply { start() }
    private val normHandler = Handler(normThread.looper)
    private val busy = AtomicBoolean(true) // until the model is loaded
    private val latest = AtomicReference<DepthMap?>(null)
    /**
     * Free depth-map buffers: a map's buffer comes back through [recycle] once the
     * renderer has uploaded it, instead of a new 168 KB direct buffer per map. Three are in use at
     * most: one being written, one published, one being uploaded.
     */
    private val freeMaps = ArrayBlockingQueue<ByteBuffer>(MAP_POOL)
    /** Normalise time accumulated on [normThread], in µs, and the maps it covers, for the stage report. */
    private val normUs = AtomicLong()
    private val normCount = AtomicInteger()
    // Games flash and cut constantly: a steadier range keeps the whole scene from pumping in depth.
    private val normalizer = DepthNormalizer(if (profile == Profile.Game) 0.06f else 0.12f)

    private var env: Environment? = null
    private var loaded: LoadedModel? = null
    private var accelerator = Accelerator.NONE
    /** The path in the fallback order the model runs on; null on the NPU. */
    @Volatile private var step: DepthPerf.Step? = null
    /** Counts the models put in place ([swapModel]): a map from an earlier one starts no fallback. */
    @Volatile private var modelGen = 0
    /** [normThread]: unusable maps in a row from model [badGen], and whether diag `depth:badmap` made any of them. */
    private var badRun = 0
    private var badGen = -1
    private var badRunForced = false
    /** The model that gave a usable map of the test picture after an alarm ([onBadMaps]): no more checks for it. */
    private var clearedGen = -1
    /** Depth thread: what to do about failed runs on the path in use ([inferenceFailed]). */
    private val failures = FailedRuns(BAD_RUN)
    /** [DepthDebug.badMapChanges] when the kept outputs were last cleared. */
    private var seenBadMapChanges = 0
    /** The last input had detail enough ([sceneCut]) that a flat map from it is a broken model's. */
    private var textured = false
    /** A fallback came from diag `depth:badmap`: this engine's speed isn't recorded ([DepthPerf]). */
    @Volatile private var forcedPath = false
    val health = DepthHealth(profile).also { DepthHealth.last = it }
    /** The signature run, or null for a model without signatures (input/output 0). */
    private var signature: String? = null
    /** Channel-planar input ([1, 3, H, W]) instead of interleaved ([1, H, W, 3]). */
    private var planar = false
    /** Per-channel (value / 255 - mean) / std applied to the input. */
    private var mean = floatArrayOf(0f, 0f, 0f)
    private var std = floatArrayOf(1f, 1f, 1f)
    private lateinit var rgba: ByteBuffer
    /** The input tensor as floats, prepared on the GPU: [floatTarget] texels of 4 floats. */
    private lateinit var floats: ByteBuffer
    /** Whether the buffer handed out by [acquireInput] is [floats] (GL thread sets it, the depth thread reads it). */
    @Volatile private var floatInput = false

    /** How the GL thread lays the input out when it prepares it ([acquireInput] with floats); null until loaded. */
    class FloatLayout(val planar: Boolean, val mean: FloatArray, val std: FloatArray)
    @Volatile var floatLayout: FloatLayout? = null; private set
    private lateinit var input: FloatArray
    /** [rgba] copied out in one go: indexing a ByteBuffer per byte is several times slower. */
    private lateinit var pixels: ByteArray
    private var prevThumb: FloatArray? = null
    /** The picture inside black bars, from the last [sceneCut]: left, top, right, bottom in input pixels; null = no bars. */
    @Volatile private var content: IntArray? = null
    private var blackBars: BlackBars? = null

    private var runs = 0
    private var inferMs = 0L

    /** The last inputs and their model outputs: an equal input reuses the output ([DepthDebug.skipSameInput]). */
    private val sameInputs = SameInputs(SAME_INPUTS_KEPT)
    /** Inputs since the last stage report, and how many of them were equal to a kept one. */
    private var inputsSinceReport = 0
    private var sameSinceReport = 0
    /** Since the engine started, for diag `sbs:depth`: inputs, inputs equal to a kept one, model runs skipped. */
    @Volatile private var inputsTotal = 0
    @Volatile private var sameTotal = 0
    @Volatile private var skippedTotal = 0
    /**
     * With skipping off, the model's output for an input equal to a kept one is compared with the
     * kept output: how many were compared, and how many differed in any value. Shows whether this
     * accelerator gives the same output for the same input, which skipping relies on.
     */
    @Volatile private var comparedTotal = 0
    @Volatile private var differedTotal = 0
    /**
     * How long the last model run held the worker, from its input's preparation to its output: a
     * skipped input holds it as long ([dispatch]), so equal inputs never come faster than model runs
     * did. An app that posts unchanged frames at the display rate would otherwise feed the depth and
     * norm threads (prep, compare, normalise, upload) up to 120 times a second instead of about 30.
     */
    private var lastRunMs = 0L
    /** Time spent comparing inputs with the kept ones ([SameInputs.find]) since the engine started, µs. */
    @Volatile private var findUs = 0L
    /** Accumulated stage times (ms): prepare, write, run, read, normalize. */
    private val stageMs = LongArray(5)

    init {
        handler.post {
            // An error here (no memory for the buffers, a driver) must cost the 3D, not the app.
            guarded("loading") { load() }.onFailure {
                ready = false
                loaded?.close(); loaded = null
                env?.close(); env = null
                health.path = "none (loading failed)"
            }
        }
    }

    /** Depth thread: an exception on it would end the app. */
    private fun guarded(what: String, block: () -> Unit): Result<Unit> = runCatching(block).onFailure { log("Depth: $what failed: $it") }

    /** A compiled model with its buffers, all there or none: nothing is left open when one can't be made. */
    private class LoadedModel(private val model: CompiledModel, private val signature: String?) {
        private var inputs: List<TensorBuffer> = emptyList()
        private var outputs: List<TensorBuffer> = emptyList()

        init {
            try {
                inputs = if (signature != null) model.createInputBuffers(signature) else model.createInputBuffers()
                outputs = if (signature != null) model.createOutputBuffers(signature) else model.createOutputBuffers()
            } catch (t: Throwable) { close(); throw t }
        }

        fun write(input: FloatArray) = inputs[0].writeFloat(input)
        fun run() = if (signature != null) model.run(inputs, outputs, signature) else model.run(inputs, outputs)
        /** A new array each time: LiteRT 2.3 has no read into an existing one. */
        fun read(): FloatArray = outputs[0].readFloat()

        fun close() {
            (inputs + outputs).forEach { runCatching { it.close() } }
            inputs = emptyList(); outputs = emptyList()
            runCatching { model.close() }
        }
    }

    /** [close] was called: a model not compiled yet is not compiled any more ([load]). */
    @Volatile private var closed = false

    private fun load() {
        // Closed before its turn came (a film that stopped at once, #90): nothing to load.
        if (closed) return
        // CompiledModel only reports tensor types by name, so read the signature through the
        // classic interpreter API (no tensors are allocated until it runs).
        val shapes = runCatching {
            InterpreterApi.create(source.map(), InterpreterApi.Options()).let { i ->
                try {
                    val keys = i.signatureKeys.orEmpty()
                    signature = keys.firstOrNull()
                    val sig = signature
                    val inT = if (sig != null) i.getInputTensorFromSignature(i.getSignatureInputs(sig)[0], sig) else i.getInputTensor(0)
                    val outT = if (sig != null) i.getOutputTensorFromSignature(i.getSignatureOutputs(sig)[0], sig) else i.getOutputTensor(0)
                    listOf(inT.shape().toList(), outT.shape().toList(), listOf(inT.dataType(), outT.dataType()))
                } finally { i.close() }
            }
        }.getOrElse { log("Depth: cannot read ${source.name}: ${it.message}"); (source as? Source.Rebuilt)?.discard(); return }
        @Suppress("UNCHECKED_CAST") val inShape = shapes[0] as List<Int>
        @Suppress("UNCHECKED_CAST") val outShape = shapes[1] as List<Int>
        val inType = shapes[2][0]; val outType = shapes[2][1]

        // Two input conventions are supported, told apart by the tensor shape:
        //  - [1, 3, H, W]: Depth Anything as tools/depth-export exports it (the bundled model),
        //    RGB / 255 normalized with the ImageNet mean and std;
        //  - [1, H, W, 3]: RGB / 255 as is (the model used for early testing).
        planar = inShape.size == 4 && inShape[1] == 3 && inShape[3] != 3
        val interleaved = inShape.size == 4 && inShape[3] == 3
        if ((!planar && !interleaved) || inType != DataType.FLOAT32) {
            log("Depth: unsupported input $inShape $inType"); return
        }
        if (planar) {
            inputHeight = inShape[2]; inputWidth = inShape[3]
            mean = IMAGENET_MEAN; std = IMAGENET_STD
        } else {
            inputHeight = inShape[1]; inputWidth = inShape[2]
            mean = floatArrayOf(0f, 0f, 0f); std = floatArrayOf(1f, 1f, 1f)
        }
        if (outShape.fold(1) { a, b -> a * b } != inputWidth * inputHeight || outType != DataType.FLOAT32) {
            log("Depth: unsupported output $outShape $outType"); return
        }

        // With the NPU set up, one environment serves the NPU, the GPU and the CPU alike.
        var npuEnv = false
        val e = runCatching { if (npu?.dir != null) npu.environment().also { npuEnv = true } else Environment.create() }
            .recoverCatching { log("Depth: NPU environment failed (${it.message}); using the GPU"); Environment.create() }
            .getOrElse { log("Depth: LiteRT environment failed: ${it.message}"); return }
        env = e
        // The NPU when its model is compiled; then the GPU; the CPU path (XNNPACK) works for any
        // model but is far slower for a ViT. A path that gave unusable maps on this phone build is
        // skipped ([DepthPerf.fallback], #196).
        val useNpu = npuEnv && npu!!.isCompiled(profile, modelKey)
        val start = DepthPerf.startStep
        if (start != DepthPerf.Step.Gpu) log("Depth: starting on ${start.label}: ${DepthPerf.fallback.value?.why}")
        // The paths to try, null for the NPU.
        val paths = buildList<DepthPerf.Step?> {
            if (useNpu) add(null)
            if (start <= DepthPerf.Step.GpuFp32) add(start)
            if (start <= DepthPerf.Step.Cpu) add(DepthPerf.Step.Cpu)
        }
        var m: LoadedModel? = null
        for (s in paths) {
            // A compile can't be given up, but the next one need not start.
            if (closed) break
            m = compileFor(s, e)
            if (m != null) { setPath(s); break }
        }
        if (m == null) {
            when {
                closed -> log("Depth: closed before the model was compiled")
                // No path to try, or only the NPU, which rejected it: the model file isn't at fault.
                start == DepthPerf.Step.Off -> {
                    log("Depth: AI 3D is off on this phone; " + if (useNpu) "the NPU didn't load the model either" else "the model isn't loaded")
                    health.path = "none (AI 3D off)"
                }
                else -> { log("Depth: model failed to load"); (source as? Source.Rebuilt)?.discard() }
            }
            env?.close(); env = null; return
        }

        loaded = m
        val px = inputWidth * inputHeight
        rgba = ByteBuffer.allocateDirect(px * 4).order(ByteOrder.nativeOrder())
        val (tw, th) = floatTarget(inputWidth, inputHeight)
        floats = ByteBuffer.allocateDirect(tw * th * 16).order(ByteOrder.nativeOrder())
        floatLayout = FloatLayout(planar, mean.copyOf(), std.copyOf())
        input = FloatArray(px * 3)
        pixels = ByteArray(px * 4)
        log("Depth: ${source.name}${signature?.let { " [$it]" } ?: ""} $inShape -> $outShape on ${pathName(step)}")
        ready = true
        busy.set(false)
        if (npuEnv && accelerator != Accelerator.NPU) {
            log("Depth: the NPU model isn't compiled for this phone build yet; running on $accelerator while it compiles")
            npu!!.compileInBackground(profile, modelKey, { env -> source.compile(NpuRuntime.options(), env) }) { handler.post { guarded("the switch to the NPU") { switchToNpu() } } }
        }
    }

    /** Compiles the model for the path [s] (null: the NPU) and makes its buffers; null when it is rejected. */
    private fun compileFor(s: DepthPerf.Step?, e: Environment): LoadedModel? {
        val t = SystemClock.uptimeMillis()
        val options = when (s) {
            null -> NpuRuntime.options()
            DepthPerf.Step.Gpu -> CompiledModel.Options(Accelerator.GPU)
            // fp32 all through: slower, but a GPU whose fp16 gives unusable maps may get it right.
            DepthPerf.Step.GpuFp32 -> CompiledModel.Options(Accelerator.GPU).apply {
                gpuOptions = CompiledModel.GpuOptions(precision = CompiledModel.GpuOptions.Precision.FP32)
            }
            else -> CompiledModel.Options(Accelerator.CPU)
        }
        return runCatching { LoadedModel(source.compile(options, e), signature) }
            .onFailure { log("Depth: ${pathName(s)} rejected the model (${it.message})") }
            .getOrNull()
            ?.also { log("Depth: compiled for ${pathName(s)} in ${SystemClock.uptimeMillis() - t} ms") }
    }

    /** The model now runs on [s] (null: the NPU). */
    private fun setPath(s: DepthPerf.Step?) {
        step = s
        accelerator = when (s) { null -> Accelerator.NPU; DepthPerf.Step.Gpu, DepthPerf.Step.GpuFp32 -> Accelerator.GPU; else -> Accelerator.CPU }
        health.path = pathName(s)
    }

    /** Depth thread: puts [m] in place of the current model (same input and output shapes). */
    private fun swapModel(m: LoadedModel, s: DepthPerf.Step?) {
        loaded?.close()
        loaded = m
        setPath(s)
        modelGen++
        runs = 0; inferMs = 0; stageMs.fill(0); normUs.set(0); normCount.set(0)
        // Another accelerator may give slightly other values: the kept outputs are this model's no longer,
        // and the check that equal inputs give equal outputs starts again for this one.
        sameInputs.clear()
        comparedTotal = 0; differedTotal = 0
    }

    /** Depth thread: the NPU model has been compiled in the background; load it from the cache. */
    private fun switchToNpu() {
        val e = env ?: return
        // Not after the user turned the NPU off or removed it while it compiled.
        if (!ready || accelerator == Accelerator.NPU || npuFailed || npu?.dir == null) return
        val m = compileFor(null, e) ?: return
        swapModel(m, null)
        log("Depth: switched to the NPU")
    }

    /** Set after an NPU error: this engine stays on the GPU. */
    private var npuFailed = false

    /** Depth thread: the NPU failed during inference; carry on with the GPU (or the path it falls back to). */
    private fun fallBackFromNpu(error: Throwable) {
        npuFailed = true
        failures.reset()
        log("Depth: NPU inference failed (${error.message}); switching to the GPU")
        val e = env ?: return
        val start = DepthPerf.startStep
        val took = listOf(start, DepthPerf.Step.Cpu).distinct().any { s ->
            val m = if (s <= DepthPerf.Step.Cpu) compileFor(s, e) else null
            m?.let { swapModel(it, s) } != null
        }
        if (!took) giveUp()
        health.fallbacks += "; NPU -> ${health.path} (${error.message})"
    }

    /**
     * Depth thread: [BAD_RUN] unusable maps in a row ([why]) from model [gen] (#196). First the
     * model in use runs on the fixed test picture ([selfTest]): a usable map there means the film
     * caused the alarm, and that model is not checked again. Otherwise it falls back along
     * [DepthPerf.Step]: the GPU in fp32, then the CPU, each new model checked first on the test
     * picture; with no path left, AI 3D is off on this phone. Each step is one log line, and the path
     * stays recorded for this phone build ([DepthPerf.recordFallback]) unless diag `depth:badmap`
     * caused it.
     */
    private fun onBadMaps(gen: Int, why: String, forcedMaps: Boolean) {
        // Forced if the diag made any of the maps, or is on now: it also corrupts the test picture
        // below, so the outcome is the diag's either way and isn't stored.
        val forced = forcedMaps || DepthDebug.badMap != null
        if (gen != modelGen || !ready || closed || (gen == clearedGen && !forced)) return
        val current = loaded ?: return
        val from = step
        // First the model in use, on the test picture (about 0.1 s, once per model): a usable map
        // there means the film's picture caused the alarm, not the GPU.
        if (selfTest(current, from)) {
            clearedGen = gen
            health.alarmsCleared++
            log("Depth: $why on ${pathName(from)}, but its map of the test picture is usable: the picture caused it; no fallback")
            return
        }
        if (forced) forcedPath = true
        // The NPU: as an NPU error (its setup checked it against the CPU, so the GPU comes next).
        if (from == null) { fallBackFromNpu(IllegalStateException(why)); return }
        fallBack(from, why, forced, store = !forced)
    }

    /**
     * Depth thread: from the path [from], which failed ([why]), to the next one that works on the
     * test picture. [forced], [store]: for [DepthPerf.recordFallback].
     */
    private fun fallBack(from: DepthPerf.Step, why: String, forced: Boolean, store: Boolean) {
        val e = env ?: return
        log("Depth: $why on ${pathName(from)}; falling back")
        var next = DepthPerf.Step.entries[from.ordinal + 1]
        failures.reset() // for the path that comes
        while (next != DepthPerf.Step.Off && !closed) {
            val m = compileFor(next, e)
            // The CPU too: it is the reference, so a CPU that fails the test picture means the
            // model or the check is wrong, and only that turns AI 3D off.
            if (m != null && selfTest(m, next)) {
                DepthPerf.recordFallback(next, "${pathName(from)}: $why", forced, store)
                swapModel(m, next)
                health.fallbacks += "; ${pathName(from)} -> ${pathName(next)} ($why)"
                log("Depth: switched to ${pathName(next)}" + if (forced) " (diag depth:badmap ${DepthDebug.badMap})" else "")
                return
            }
            m?.close()
            next = DepthPerf.Step.entries[next.ordinal + 1]
        }
        if (closed) return
        DepthPerf.recordFallback(DepthPerf.Step.Off, "${pathName(from)}: $why", forced, store)
        health.fallbacks += "; ${pathName(from)} -> none ($why)"
        log("Depth: no depth path left; AI 3D is off " + (if (store) "on this phone" else "until the app restarts") + if (forced) " (diag depth:badmap ${DepthDebug.badMap})" else "")
        giveUp()
    }

    /** Depth thread: a model run failed with [error]. On the NPU the GPU takes over at once; else [failures] says what to do. */
    private fun inferenceFailed(error: Throwable) {
        val n = ++health.failedRuns
        // Every new picture runs the model again: a line for each would push all else out of the log.
        if (n and (n - 1) == 0) log("Depth: inference failed on ${pathName(step)} ($n so far): ${error.message}")
        if (accelerator == Accelerator.NPU) {
            guarded("the fallback to the GPU") { fallBackFromNpu(error) }
            return
        }
        val act = failures.failed()
        if (act != FailedRuns.Act.None) guarded("the fallback") { onFailedRuns(act, "$BAD_RUN failed runs in a row (${error.message})") }
    }

    /**
     * Depth thread: [BAD_RUN] model runs in a row failed ([why], #249), and [act] is what to do about
     * it ([FailedRuns]). The next path is kept until the app restarts, not stored for the phone build
     * as after unusable maps: an error may come from something that passes, such as no memory.
     */
    private fun onFailedRuns(act: FailedRuns.Act, why: String) {
        if (!ready || closed) return
        val current = loaded ?: return
        val from = step ?: return
        val e = env ?: return
        val forced = DepthDebug.badMap != null
        if (forced) forcedPath = true
        if (act == FailedRuns.Act.TestPicture && selfTest(current, from)) {
            log("Depth: $why on ${pathName(from)}, but the test picture runs; going on")
            return
        }
        if (act != FailedRuns.Act.NextPath && !closed) {
            failures.compiledAnew()
            val fresh = compileFor(from, e)
            if (fresh != null && selfTest(fresh, from)) {
                swapModel(fresh, from)
                health.compiledAnew++
                log("Depth: $why on ${pathName(from)}; the model was compiled anew")
                return
            }
            fresh?.close()
        }
        if (!closed) fallBack(from, why, forced, store = false)
    }

    /**
     * Depth thread: one run of [m] (for the path [s]) on the fixed test picture ([testPicture]);
     * whether its map is usable. Only for the planar input of the bundled models; other models pass.
     */
    private fun selfTest(m: LoadedModel, s: DepthPerf.Step?): Boolean {
        if (!planar) return true
        val t = SystemClock.uptimeMillis()
        // Any Throwable: with no memory left it is an Error, and the caller still has to close [m].
        val problem = try {
            m.write(testPicture(inputWidth, inputHeight))
            m.run()
            val raw = m.read()
            DepthDebug.badMap?.takeIf { it.appliesTo(s) }?.corrupt(raw)
            mapProblem(raw)
        } catch (e: Throwable) {
            "the run failed (${e.message ?: e})"
        }
        log("Depth: test picture on ${pathName(s)}: ${problem ?: "usable"} (${SystemClock.uptimeMillis() - t} ms)")
        return problem == null
    }

    /**
     * Depth thread: no path gives usable maps. The model is released, and the screen plane is
     * published in place of the last map, which would otherwise stay under every frame that follows.
     */
    private fun giveUp() {
        ready = false
        loaded?.close(); loaded = null
        modelGen++
        health.path = "none (AI 3D off)"
        val w = inputWidth; val h = inputHeight
        normHandler.post {
            val flat = (freeMaps.poll() ?: ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder()))
            flat.clear()
            while (flat.hasRemaining()) flat.put(128.toByte())
            flat.rewind()
            // The last map's frame time: the renderer matches maps to the frames it kept.
            latest.getAndSet(DepthMap(w, h, flat, lastSourceTime))?.let(::recycle)
            onResult?.invoke()
        }
    }

    /**
     * GL thread: a buffer to fill, or null while busy. RGBA, inputWidth x inputHeight, top row first;
     * or with [asFloats] the input tensor as prepared on the GPU ([floatLayout], [floatTarget]).
     */
    fun acquireInput(asFloats: Boolean = false): ByteBuffer? {
        if (!ready || !busy.compareAndSet(false, true)) return null
        floatInput = asFloats
        val b = if (asFloats) floats else rgba
        b.clear()
        return b
    }

    /** GL thread: the buffer from [acquireInput] is filled with the frame shown at [frameTime]; run the model on it. */
    fun submit(frameTime: Long = 0) {
        handler.post {
            val outcome = runCatching { infer(frameTime) }.getOrElse { inferenceFailed(it); NOTHING }
            // HANDED_OFF: infer freed the worker itself, so busy may already belong to the
            // renderer's next input, and the norm thread reports the map.
            if (outcome != HANDED_OFF) busy.set(false)
            // After busy is cleared: the renderer offers the next input as soon as it hears of the map.
            if (outcome == PUBLISHED) onResult?.invoke()
        }
    }

    /** GL thread: the buffer from [acquireInput] could not be filled after all; free the worker. */
    fun cancel() = busy.set(false)

    /** For the renderer's own measurements (StereoView has no log of its own). */
    fun note(message: String) = log(message)

    /** The newest depth map not yet taken, if any. Hand it back with [recycle] once uploaded. */
    fun poll(): DepthMap? = latest.getAndSet(null)

    /** Any thread: [map]'s bytes are no longer needed (uploaded with glTexSubImage2D, which copies them). */
    fun recycle(map: DepthMap) {
        if (map.bytes.capacity() == inputWidth * inputHeight) freeMaps.offer(map.bytes)
    }

    fun reset() {
        handler.post { prevThumb = null }
        normHandler.post { normalizer.reset() }
    }

    fun close() {
        ready = false
        closed = true
        handler.post {
            loaded?.close(); loaded = null
            env?.close(); env = null
            thread.quitSafely()
            normThread.quitSafely()
        }
    }

    /** [NOTHING], [PUBLISHED] or [HANDED_OFF] ([submit]). */
    private fun infer(frameTime: Long): Int {
        val m = loaded ?: return NOTHING
        val px = inputWidth * inputHeight
        val tPrep = SystemClock.uptimeMillis()
        val cut: Boolean
        if (floatInput) {
            // Prepared on the GPU: one bulk copy.
            floats.rewind()
            floats.asFloatBuffer().get(input, 0, input.size)
            cut = sceneCut { i ->
                val r: Float; val g: Float; val b: Float
                if (planar) { r = input[i]; g = input[px + i]; b = input[2 * px + i] }
                else { r = input[3 * i]; g = input[3 * i + 1]; b = input[3 * i + 2] }
                // Undo the normalisation for these few samples only.
                // Rounded: the round trip gives 99.99997 for 100, and truncating would move samples a bin.
                val r8 = ((r * std[0] + mean[0]) * 255f + 0.5f).toInt(); val g8 = ((g * std[1] + mean[1]) * 255f + 0.5f).toInt(); val b8 = ((b * std[2] + mean[2]) * 255f + 0.5f).toInt()
                (77 * r8.coerceIn(0, 255) + 150 * g8.coerceIn(0, 255) + 29 * b8.coerceIn(0, 255)) shr 8
            }
        } else {
            cut = prepareOnCpu(px)
        }
        // Kept outputs from before a change of diag depth:badmap may be corrupted, or should be.
        if (DepthDebug.badMapChanges != seenBadMapChanges) { seenBadMapChanges = DepthDebug.badMapChanges; sameInputs.clear() }
        val tFind = SystemClock.elapsedRealtimeNanos()
        val kept = sameInputs.find(input)
        findUs += (SystemClock.elapsedRealtimeNanos() - tFind) / 1000
        inputsSinceReport++; inputsTotal++
        if (kept != null) { sameSinceReport++; sameTotal++ }
        if (kept != null && DepthDebug.skipSameInput) {
            // The model would give the same output again: only the normaliser runs, as it would on
            // that output, so its smoothing and the map stay as they are with the model running.
            skippedTotal++
            if (cut) log("Depth: scene cut, normalization reset")
            // A replay, not a model run: it doesn't count for the unusable-map check ([checkMap]).
            return dispatch(kept, frameTime, cut, holdMs = lastRunMs - (SystemClock.uptimeMillis() - tPrep), fromModel = false)
        }
        return runModel(m, frameTime, cut, tPrep, kept)
    }

    /** The CPU path: the RGBA picture to the input tensor, one multiply-add per value. */
    private fun prepareOnCpu(px: Int): Boolean {
        rgba.rewind()
        rgba.get(pixels)
        rgba.rewind()
        val src = pixels
        // value / 255, then (v - mean) / std per channel: one multiply-add per value.
        val scaleR = 1f / (255f * std[0]); val scaleG = 1f / (255f * std[1]); val scaleB = 1f / (255f * std[2])
        val offR = -mean[0] / std[0]; val offG = -mean[1] / std[1]; val offB = -mean[2] / std[2]
        for (i in 0 until px) {
            val p = i * 4
            val r = (src[p].toInt() and 0xff) * scaleR + offR
            val g = (src[p + 1].toInt() and 0xff) * scaleG + offG
            val b = (src[p + 2].toInt() and 0xff) * scaleB + offB
            if (planar) { input[i] = r; input[px + i] = g; input[2 * px + i] = b }
            else { input[3 * i] = r; input[3 * i + 1] = g; input[3 * i + 2] = b }
        }
        return sceneCut { i ->
            val p = i * 4
            (77 * (src[p].toInt() and 0xff) + 150 * (src[p + 1].toInt() and 0xff) + 29 * (src[p + 2].toInt() and 0xff)) shr 8
        }
    }

    /** [PUBLISHED], or [HANDED_OFF] when it freed the worker itself ([submit]). */
    private fun runModel(m: LoadedModel, frameTime: Long, cut: Boolean, tPrep: Long, kept: FloatArray? = null): Int {
        val t0 = SystemClock.uptimeMillis()
        m.write(input)
        val t1 = SystemClock.uptimeMillis()
        m.run()
        val t2 = SystemClock.uptimeMillis()
        val raw = m.read()
        val t3 = SystemClock.uptimeMillis()
        val corrupted = DepthDebug.badMap?.takeIf { it.appliesTo(step) }?.also { it.corrupt(raw) } != null
        failures.worked()
        lastRunMs = t3 - tPrep
        if (kept != null) { comparedTotal++; if (!kept.contentEquals(raw)) differedTotal++ }
        // Kept for an equal input later; the input array is the cache's now, the next goes in another.
        input = sameInputs.remember(input, raw)
        val ms = t3 - t0
        stageMs[0] += t0 - tPrep; stageMs[1] += t1 - t0; stageMs[2] += t2 - t1; stageMs[3] += t3 - t2

        // The bookkeeping first: once busy is cleared below, nothing here may throw, or submit would
        // clear it again under the renderer's next input.
        runs++; inferMs += ms
        if (cut && runs > 1) log("Depth: scene cut, normalization reset")
        // First report after 5 runs (slow CPU fallbacks never reach 30 in a short clip), then every 30.
        if (runs == 5 || (runs > 5 && (runs - 5) % 30 == 0)) {
            val n = if (runs == 5) 5 else 30
            // The norm stage over the maps normalised so far (with overlap, the last may still run).
            val norms = normCount.getAndSet(0)
            stageMs[4] = if (norms > 0) normUs.getAndSet(0) / 1000 * n / norms else 0
            log("Depth: ${inferMs / n} ms per inference (model only); stages prep/write/run/read/norm = " +
                stageMs.joinToString("/") { (it / n).toString() } + " ms; same input " +
                "$sameSinceReport of $inputsSinceReport" + if (DepthDebug.skipSameInput) " (model skipped)" else " (model run)")
            // Not a path diag depth:badmap forced: a slow CPU would grey the 3D out after the test.
            if (!forcedPath && DepthDebug.badMap == null) DepthPerf.record(profile, accelerator.toString(), inferMs / n)
            inferMs = 0; stageMs.fill(0); inputsSinceReport = 0; sameSinceReport = 0
        }
        return dispatch(raw, frameTime, cut, corrupted = corrupted)
    }

    /**
     * Normalises the model output [raw] and publishes the map: on the norm thread while the model
     * takes the next input ([DepthDebug.overlap]), else waiting for it. [raw] is only read: it may be
     * kept ([sameInputs]) for a later input. [holdMs] > 0 keeps the worker that much longer (a
     * skipped input, [lastRunMs]). [fromModel]: false for a replay of a kept output, which
     * [checkMap] doesn't count; [corrupted]: diag `depth:badmap` changed it. [PUBLISHED], or
     * [HANDED_OFF] when it freed the worker.
     */
    private fun dispatch(kept: FloatArray, frameTime: Long, cut: Boolean, holdMs: Long = 0, fromModel: Boolean = true, corrupted: Boolean = false): Int {
        // Read once: publish() turns an inverted output round in place, so it gets its own copy, and a
        // switch between here and there must not reach the kept array.
        val inverted = invert
        val raw = if (inverted) kept.copyOf() else kept
        val w = inputWidth; val h = inputHeight
        val box = content
        val gen = modelGen; val tex = textured
        if (DepthDebug.overlap && normHandler.post { publish(raw, w, h, cut, frameTime, report = true, box, inverted, gen, tex, fromModel, corrupted) }) {
            // The input and the model are free again: the next frame can go in while this one is
            // normalised on the other thread (the normaliser keeps its order there).
            if (holdMs > 0) handler.postDelayed(freeWorker, holdMs) else freeWorker.run()
            return HANDED_OFF
        }
        // Without overlap, as before, but still on the norm thread: the normaliser is never shared.
        val done = CountDownLatch(1)
        if (normHandler.post { try { publish(raw, w, h, cut, frameTime, report = false, box, inverted, gen, tex, fromModel, corrupted) } finally { done.countDown() } }) done.await()
        if (holdMs > 0) SystemClock.sleep(holdMs)
        return PUBLISHED
    }

    /** Frees the worker for the next input ([dispatch]): the renderer hears it at once. */
    private val freeWorker = Runnable {
        busy.set(false)
        onIdle?.invoke()
    }

    /**
     * [normThread]: normalises [raw] into a pooled buffer and publishes it; with [report], tells
     * [onResult]. [box]: the picture inside black bars ([content]), or null. [gen]: the model that
     * gave it ([modelGen]); [tex], [fromModel], [corrupted]: for [checkMap].
     */
    private fun publish(raw: FloatArray, w: Int, h: Int, cut: Boolean, frameTime: Long, report: Boolean, box: IntArray?, inverted: Boolean, gen: Int, tex: Boolean, fromModel: Boolean, corrupted: Boolean) {
        val t = SystemClock.elapsedRealtimeNanos()
        // Caught here: this thread has no runCatching around it, and a throw would end the app.
        val out = try {
            if (inverted) for (i in raw.indices) raw[i] = -raw[i]
            (freeMaps.poll() ?: ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder()))
                .also { normalizer.process(raw, w, h, it, reset = cut, content = box) }
        } catch (e: RuntimeException) {
            log("Depth: normalisation failed: ${e.message}"); return
        } catch (e: OutOfMemoryError) {
            log("Depth: normalisation failed: ${e.message}"); return
        }
        normUs.addAndGet((SystemClock.elapsedRealtimeNanos() - t) / 1000)
        normCount.incrementAndGet()
        if (fromModel) checkMap(gen, tex, corrupted)
        lastSourceTime = frameTime
        // A map the renderer never took goes straight back to the pool.
        latest.getAndSet(DepthMap(w, h, out, frameTime))?.let(::recycle)
        if (report) onResult?.invoke()
    }

    /** The frame time of the last map published ([giveUp]). */
    @Volatile private var lastSourceTime = 0L

    /**
     * [normThread]: the statistics of the map just normalised, for the device report, and whether
     * it was usable (#196). Unusable: more than one value in [NON_FINITE_SHARE] not a number (never
     * from a working model), or no range at all from an input with detail ([tex]): a black frame or
     * a fade may give a flat map, a picture with detail never does. [BAD_RUN] in a row from the same
     * model start the fallback on the depth thread ([onBadMaps]), as forced if diag `depth:badmap`
     * made any of them ([corrupted]). Model runs only: a replay of a kept output ([sameInputs]) would
     * count one odd output many times on a still picture. Reads fields the normaliser has already
     * set: no pass over the map.
     */
    private fun checkMap(gen: Int, tex: Boolean, corrupted: Boolean) {
        val n = normalizer
        val hl = health
        hl.maps++
        hl.lastMin = n.lastMin; hl.lastMax = n.lastMax
        hl.lastNonFinite = n.lastNonFinite; hl.lastSampled = n.lastSampled; hl.lastFlat = n.lastFlat
        val why = when {
            n.lastNonFinite > 0 && n.lastNonFinite.toLong() * NON_FINITE_SHARE > n.lastSampled -> "values that aren't numbers"
            n.lastFlat && tex -> "the same depth everywhere"
            else -> null
        }
        if (gen != badGen) { badGen = gen; badRun = 0; badRunForced = false }
        if (why == null) { badRun = 0; badRunForced = false; return }
        hl.badMaps++
        badRunForced = badRunForced || corrupted
        // Counted again from 0 after each alarm: an alarm the depth thread couldn't act on (no model
        // at that moment) comes back after BAD_RUN more, rather than never.
        if (++badRun >= BAD_RUN) {
            val what = "$BAD_RUN maps in a row with $why"
            val forced = badRunForced
            badRun = 0; badRunForced = false
            handler.post { guarded("the fallback") { onBadMaps(gen, what, forced) } }
        }
    }

    /**
     * Compares the luma histogram of a coarse sample of the frame with the previous one; a large
     * change resets the normalizer. A histogram ignores where things are, so motion and camera pans
     * (even of high-contrast texture) don't count, while a cut to a different shot does.
     * The same samples find black bars ([content], [BlackBars]).
     */
    // Inline: a lambda called through an interface boxes each sample, which cost 1-5 ms a map.
    private inline fun sceneCut(lumaAt: (Int) -> Int): Boolean {
        val hist = FloatArray(HIST_BINS)
        val step = 4
        val rowMax = IntArray((inputHeight + step - 1) / step)
        val colMax = IntArray((inputWidth + step - 1) / step)
        if (lumas.size < rowMax.size * colMax.size) lumas = IntArray(rowMax.size * colMax.size)
        val ls = lumas
        var n = 0
        for (y in 0 until inputHeight step step) for (x in 0 until inputWidth step step) {
            val l = lumaAt(y * inputWidth + x)
            ls[n] = l
            hist[l * HIST_BINS shr 8]++
            n++
            if (l > rowMax[y / step]) rowMax[y / step] = l
            if (l > colMax[x / step]) colMax[x / step] = l
        }
        for (i in hist.indices) hist[i] /= n
        val prev = prevThumb
        prevThumb = hist
        var d = 0f
        if (prev != null) for (i in hist.indices) d += abs(hist[i] - prev[i])
        // Half the L1 distance: share of pixels whose brightness class changed.
        val cut = prev == null || d * 0.5f > SCENE_CUT
        run {
            val b = blackBars?.takeIf { it.matches(inputWidth, inputHeight) } ?: BlackBars(inputWidth, inputHeight, step).also { blackBars = it }
            b.update(rowMax, colMax, cut)
            content = b.box
        }
        textured = hasDetail(ls, step, content)
        return cut
    }

    /** The coarse luma samples of [sceneCut], reused input after input. */
    private var lumas = IntArray(0)

    /**
     * Whether the luma samples [ls] (every [step]th pixel, row by row) inside the picture [box]
     * spread enough that a model's flat map from them is a broken model's ([checkMap]): a standard
     * deviation of [DETAIL_STD] levels or more. About 10,000 additions per input.
     */
    private fun hasDetail(ls: IntArray, step: Int, box: IntArray?): Boolean {
        var s = 0L; var s2 = 0L; var m = 0; var k = 0
        for (y in 0 until inputHeight step step) for (x in 0 until inputWidth step step) {
            val l = ls[k++]
            if (box == null || (x >= box[0] && x < box[2] && y >= box[1] && y < box[3])) { s += l; s2 += l * l; m++ }
        }
        // m² x variance = m x sum of squares - sum²; whole numbers, no division.
        return m >= 64 && s2 * m - s * s >= DETAIL_STD * DETAIL_STD * m.toLong() * m
    }

    /** Diag `sbs:depth`: the depth shaping in use. */
    fun shapingReport(): String = "Depth shaping: curve ${normalizer.curveAmount}, black bars " +
        (content?.joinToString(",", "box ") ?: "none") +
        "; inputs $inputsTotal, same as one of the last $SAME_INPUTS_KEPT: $sameTotal, model runs skipped: $skippedTotal, " +
        "comparing ${if (inputsTotal > 0) findUs / inputsTotal else 0} µs per input" +
        if (DepthDebug.skipSameInput) "" else " (skipping off; model output for those on $accelerator: $differedTotal of $comparedTotal differed from the kept one)"

    companion object {
        private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private const val SCENE_CUT = 0.35f
        private const val HIST_BINS = 32
        /** Inputs kept with their outputs ([SameInputs]): two, for a caret that blinks between two states. */
        private const val SAME_INPUTS_KEPT = 2
        /** Depth-map buffers kept for reuse ([freeMaps]). */
        private const val MAP_POOL = 4
        /** What a run did ([infer]): no map; a map published here; a map handed to the norm thread. */
        private const val NOTHING = 0
        private const val PUBLISHED = 1
        private const val HANDED_OFF = 2
        /**
         * Unusable maps in a row that start a fallback ([checkMap]): a few, not one, so a single odd
         * map never does. About 0.15 s of film on the GPU.
         */
        private const val BAD_RUN = 5
        /** A map with more than one value in this many not a number is unusable ([checkMap]). */
        private const val NON_FINITE_SHARE = 1000
        /** Luma spread (standard deviation, of 255) of an input with detail ([hasDetail]). */
        private const val DETAIL_STD = 10

        /** A path's name in the log and the device report (null: the NPU). */
        internal fun pathName(s: DepthPerf.Step?): String = when (s) {
            null -> "NPU"
            DepthPerf.Step.Gpu -> "GPU"
            DepthPerf.Step.GpuFp32 -> "GPU (fp32)"
            DepthPerf.Step.Cpu -> "CPU"
            DepthPerf.Step.Off -> "none"
        }

        /**
         * Why the model output [o] is no usable depth map, or null when it is ([selfTest]): any value
         * that isn't a number, or no range ([DepthNormalizer.FLAT]).
         */
        internal fun mapProblem(o: FloatArray): String? {
            var nonFinite = 0
            var min = Float.POSITIVE_INFINITY
            var max = Float.NEGATIVE_INFINITY
            for (v in o) if (v - v == 0f) { if (v < min) min = v; if (v > max) max = v } else nonFinite++
            val range = max - min
            return when {
                nonFinite > 0 -> "$nonFinite of ${o.size} values aren't numbers"
                !(range > DepthNormalizer.FLAT * maxOf(abs(min), abs(max))) || range == Float.POSITIVE_INFINITY -> "no usable range (%.4g..%.4g)".us(min, max)
                else -> null
            }
        }

        /** The model shipped in the APK (assets/, stored uncompressed so it can be memory-mapped). */
        /** The model every profile falls back to. */
        val BUNDLED = Profile.Video.asset

        /**
         * The RGBA32F target the GL thread prepares a w x h input in: w texels wide, each
         * texel four consecutive floats of the 3 x w x h tensor.
         */
        fun floatTarget(w: Int, h: Int): Pair<Int, Int> {
            val texels = (3 * w * h + 3) / 4
            return w to (texels + w - 1) / w
        }

        /** Debug override: a model placed here (adb push / run-as) is used instead of [BUNDLED]. */
        fun modelFile(context: Context) = File(context.filesDir, "models/depth.tflite")

        /** One rebuild at a time: two engines of the same profile would write the same file. */
        private val REBUILD_LOCK = Any()

        /** Where models rebuilt from a delta are kept (excluded from backups: they are rebuilt on demand). */
        fun rebuiltDir(context: Context) = File(context.noBackupFilesDir, "models")

        /**
         * Deletes rebuilt models no profile rebuilds any more: a model change renames the file
         * (Depth Anything V2's game model, ~98 MB, after #57). A profile's older rebuild is replaced
         * by [ModelDelta.rebuildInto] already.
         */
        internal fun pruneRebuilt(context: Context, log: (String) -> Unit) {
            val stems = Profile.entries.mapNotNull { p -> p.delta?.substringAfterLast('/')?.substringBeforeLast('.') }
            val rebuiltName = Regex("(.+)-[0-9a-f]{16}\\.tflite(\\.tmp)?")
            rebuiltDir(context).listFiles()?.forEach { f ->
                val stem = rebuiltName.matchEntire(f.name)?.groupValues?.get(1) ?: return@forEach
                if (stem !in stems) { log("Depth: removing ${f.name}, a model no profile uses any more"); f.delete() }
            }
        }

        /** Debug (diag `sbs:profile:<video|game>`): forces the profile of engines opened from now on. */
        @Volatile var profileOverride: Profile? = null

        fun open(context: Context, log: (String) -> Unit, profile: Profile = Profile.Video): DepthEngine {
            val p = profileOverride ?: profile
            val npu = (context.applicationContext as? dev.nargarnd.xrbuddy.XrBuddyApp)?.npu
            return DepthEngine(sourceFor(context, p, log), p, log, npu, modelKey(context, p))
        }

        private fun sourceFor(context: Context, p: Profile, log: (String) -> Unit): Source {
            val f = modelFile(context)
            fun bundled(a: String) = runCatching { context.assets.openFd(a).close() }.isSuccess
            fun packed(a: String) = runCatching { context.assets.open(a).close() }.isSuccess
            return when {
                f.isFile -> Source.Path(f)
                bundled(p.asset) -> Source.Asset(context.assets, p.asset)
                p.delta != null && packed(p.delta) ->
                    Source.Rebuilt(context.applicationContext, p.delta, Source.Asset(context.assets, BUNDLED), log)
                // A profile whose model is not bundled (a build without the models) runs the video one.
                else -> Source.Asset(context.assets, BUNDLED)
            }
        }

        /**
         * Which model [p] runs, for [NpuRuntime]'s compile records: the debug override has its own, and
         * the bundled model's file is in its key, so a new model is compiled again, also in a build with
         * the same version code.
         */
        /**
         * Whether [p]'s model runs on the NPU at the next start: the runtime is set up and the model
         * is in its compile cache ([DepthPerf.broken] lets AI 3D run there after the GPU and CPU failed).
         */
        internal fun npuReady(context: Context, p: Profile): Boolean {
            val npu = (context.applicationContext as? dev.nargarnd.xrbuddy.XrBuddyApp)?.npu ?: return false
            return npu.dir != null && npu.isCompiled(profileOverride ?: p, modelKey(context, profileOverride ?: p))
        }

        private fun modelKey(context: Context, p: Profile): String =
            modelFile(context).takeIf { it.isFile }?.let { "file:${it.length()}:${it.lastModified()}" } ?: "${p.name}:${p.asset}"

        class Prepared(val ok: Boolean, val detail: String)

        /**
         * NPU setup ([NpuRuntime]): compiles [profile]'s model for the NPU, which fills the compile
         * cache, and with [test] runs one inference on a fixed picture on the NPU and on the CPU and
         * compares the two. Blocking: seconds.
         */
        fun prepareNpu(context: Context, profile: Profile, npu: NpuRuntime, test: Boolean, log: (String) -> Unit): Prepared =
            npu.compiling { prepareNpuLocked(context, profile, npu, test, log) }

        private fun prepareNpuLocked(context: Context, profile: Profile, npu: NpuRuntime, test: Boolean, log: (String) -> Unit): Prepared {
            val source = sourceFor(context, profile, log)
            val key = modelKey(context, profile)
            // Each step names itself in its error, with the error's type: a report then tells a
            // failed compile from a failed run or a failed reference run.
            fun <T> step(name: String, block: () -> T): T =
                try { block() } catch (t: Throwable) { throw IllegalStateException("$name failed: $t", t) }
            val env = step("the NPU environment") { npu.environment() }
            try {
                val t = SystemClock.uptimeMillis()
                val before = npu.cacheSnapshot()
                val model = step("the compile for the NPU") { source.compile(NpuRuntime.options(), env) }
                val compileMs = SystemClock.uptimeMillis() - t
                try {
                    if (!test) { npu.markCompiled(profile, key, before); return Prepared(true, "compiled in $compileMs ms") }
                    val (npuOut, npuMs) = step("the test run on the NPU") { runOnce(model, source) }
                    val reference = Environment.create()
                    try {
                        // The reference runs on the CPU (XNNPACK): on the Galaxy Tab S8 (Adreno 730) the GPU
                        // gave the same value for every pixel in this test and failed a working NPU.
                        val refOut = step("the reference run on the CPU") {
                            val cpu = source.compile(CompiledModel.Options(Accelerator.CPU), reference)
                            try { runOnce(cpu, source).first } finally { cpu.close() }
                        }
                        val r = NpuRuntime.correlation(npuOut, refOut)
                        val detail = "compiled in $compileMs ms, one inference $npuMs ms, correlation with the CPU %.5f".us(r)
                        val failed = when {
                            npuOut.any { !it.isFinite() } -> "the NPU output has values that aren't numbers"
                            npuOut.all { it == npuOut[0] } -> "the NPU output is ${npuOut[0]} everywhere"
                            r < NpuRuntime.MIN_CORRELATION -> "under the ${NpuRuntime.MIN_CORRELATION} the test needs"
                            DepthDebug.npuFailTest -> "failed on purpose (diag npu:failtest)"
                            else -> null
                        }
                        // Both outputs' ranges tell a broken NPU output from a broken reference.
                        fun range(o: FloatArray) = "%.4g..%.4g".us(o.min(), o.max())
                        if (failed != null) return Prepared(false, "$detail: $failed (NPU output ${range(npuOut)}, reference ${range(refOut)})")
                        npu.markCompiled(profile, key, before)
                        return Prepared(true, detail)
                    } finally { reference.close() }
                } finally { model.close() }
            } finally { env.close() }
        }

        /** One inference of [model] on [testPicture]; the output and the ms it took. */
        private fun runOnce(model: CompiledModel, source: Source): Pair<FloatArray, Long> {
            val i = InterpreterApi.create(source.map(), InterpreterApi.Options())
            val (sig, shape) = try {
                val sig = i.signatureKeys.orEmpty().firstOrNull()
                sig to (if (sig != null) i.getInputTensorFromSignature(i.getSignatureInputs(sig)[0], sig) else i.getInputTensor(0)).shape()
            } finally { i.close() }
            check(shape.size == 4 && shape[1] == 3) { "the setup test needs a [1, 3, H, W] model, not ${shape.toList()}" }
            val inputs = if (sig != null) model.createInputBuffers(sig) else model.createInputBuffers()
            val outputs = if (sig != null) model.createOutputBuffers(sig) else model.createOutputBuffers()
            try {
                inputs[0].writeFloat(testPicture(shape[3], shape[2]))
                val t = SystemClock.uptimeMillis()
                if (sig != null) model.run(inputs, outputs, sig) else model.run(inputs, outputs)
                return outputs[0].readFloat() to (SystemClock.uptimeMillis() - t)
            } finally { (inputs + outputs).forEach { it.close() } }
        }

        /**
         * A fixed synthetic picture with depth in it, as the model's planar input: a sky, a checkered
         * floor going back to the horizon and three discs, normalized like [infer] does.
         */
        internal fun testPicture(w: Int, h: Int): FloatArray {
            val out = FloatArray(3 * w * h)
            val horizon = 0.45f * h
            val discs = listOf(Triple(0.25f, 0.70f, 0.16f), Triple(0.62f, 0.60f, 0.11f), Triple(0.80f, 0.52f, 0.06f))
            val colours = listOf(floatArrayOf(0.85f, 0.25f, 0.2f), floatArrayOf(0.2f, 0.6f, 0.85f), floatArrayOf(0.85f, 0.75f, 0.3f))
            for (y in 0 until h) for (x in 0 until w) {
                var rgb = if (y < horizon) {
                    val t = y / horizon
                    floatArrayOf(0.45f + 0.3f * t, 0.6f + 0.25f * t, 0.9f)
                } else {
                    val z = h / (y - horizon + 1f)
                    val sq = (kotlin.math.floor((x - w / 2f) * z / w * 8f) + kotlin.math.floor(z * 2f)).toInt() and 1
                    val v = 0.3f + 0.45f * sq
                    floatArrayOf(v, v, v)
                }
                discs.forEachIndexed { i, (cx, cy, r) ->
                    val dx = x - cx * w; val dy = y - cy * h; val rr = r * h
                    if (dx * dx + dy * dy < rr * rr) {
                        val shade = 0.55f + 0.45f * (1f - (dx + dy) / (2f * rr)).coerceIn(0f, 1f)
                        rgb = FloatArray(3) { c -> colours[i][c] * shade }
                    }
                }
                for (c in 0..2) out[c * w * h + y * w + x] = (rgb[c] - IMAGENET_MEAN[c]) / IMAGENET_STD[c]
            }
            return out
        }
    }
}
