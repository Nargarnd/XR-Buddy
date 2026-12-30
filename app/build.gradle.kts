import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Debug builds get their own id, so they install next to the release. Each build knows
// the other's id: only one of them drives the glasses at a time (session/SiblingBuild.kt).
val baseId = providers.gradleProperty("xrbuddy.applicationId").get()
val debugId = baseId + providers.gradleProperty("xrbuddy.debugSuffix").get()

android {
    namespace = "dev.nargarnd.xrbuddy"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = baseId
        minSdk = 35
        targetSdk = 36
        versionCode = 9
        versionName = "0.5.2"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Release signing: keystore.properties (never committed) names the keystore, kept outside the
    // repo, and its passwords. Without it a release build is left unsigned.
    val signing = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use(::load) }
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = providers.gradleProperty("xrbuddy.debugSuffix").get()
            versionNameSuffix = "-debug"
            // The language en-XA: every string resource with accents and longer (docs/TRANSLATING.md).
            isPseudoLocalesEnabled = true
            buildConfigField("String", "SIBLING_ID", "\"$baseId\"")
            manifestPlaceholders["siblingId"] = baseId
        }
        release {
            isMinifyEnabled = false
            if (signing != null) signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("String", "SIBLING_ID", "\"$debugId\"")
            manifestPlaceholders["siblingId"] = debugId
        }
    }

    // The depth model is memory-mapped straight out of the APK.
    androidResources { noCompress += "tflite" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Only what the translations need (docs/TRANSLATING.md); CI runs it on the debug build. Not
    // MissingQuantity: Spanish has one for millions, and no count here gets there.
    lint {
        checkOnly += listOf("MissingTranslation", "ExtraTranslation", "StringFormatInvalid", "StringFormatMatches")
        error += listOf("MissingTranslation", "ExtraTranslation", "StringFormatInvalid", "StringFormatMatches")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":shell"))
    implementation(project(":glasses-sdk"))
    // Moonlight game streaming (Artemis fork, GPL-3.0), opened from Glasses Home.
    implementation(project(":moonlight"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    // SBS video on the glasses (ExoPlayer into our own GL renderer, media/StereoView).
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.nextlib.media3ext)
    // Immersive 3D depth models (LiteRT, GPU), bundled in assets/models (Git LFS; see PackDepthModels below).
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    // Google's dispatch library and compiler plugin for Qualcomm NPUs (Apache-2.0, 1.4 MB). Qualcomm's
    // own runtime (QNN) is not in the APK: the user supplies it in Settings (media/depth/NpuRuntime).
    implementation(libs.litert.npu.qualcomm)

    testImplementation(libs.junit)
}

// A published APK must not carry VITURE's proprietary SDK (docs/BUILDING.md): refuse a release build
// while libglasses.so is in glasses-sdk, unless -PwithVitureSdk says it is for personal use.
val vitureSdk = rootProject.file("glasses-sdk/src/main/jniLibs/arm64-v8a/libglasses.so")
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        if (vitureSdk.exists() && !project.hasProperty("withVitureSdk")) {
            throw GradleException("$vitureSdk is present: a release APK would include VITURE's proprietary SDK. Move it (and glasses-sdk/src/main/cpp/include/) aside, or pass -PwithVitureSdk for a private build.")
        }
    }
}

// Qualcomm's QNN runtime must never be in an APK (its licence doesn't fit GPL-3.0); the
// user supplies it. Fail any build whose native libraries include one.
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }.configureEach {
    doLast {
        val qnn = outputs.files.asFileTree.matching { include("**/libQnn*.so", "**/libSnpe*.so") }.files
        if (qnn.isNotEmpty()) throw GradleException("Qualcomm's QNN runtime would be in the APK: ${qnn.joinToString { it.name }}. It is supplied by the user; remove the dependency that brings it.")
    }
}

// The two bundled depth models share 99 % of their weights (92 MiB). The game model ships
// as a delta against the video model and is rebuilt on the phone the first time the game profile
// runs (media/depth/ModelDelta.kt has the format, DepthEngine.Source.Rebuilt the rebuild). Its own
// .tflite stays out of the APK. Without the real files (a checkout without Git LFS, as in CI) the
// task writes nothing, and the game profile runs the video model.
val depthModels = layout.projectDirectory.dir("src/main/assets/models")
val gameModel = "depth_anything_3_small_224x392.tflite"

android {
    // Any pattern here replaces AGP's default list, so that list comes first (AGP 9.1, aapt's default).
    androidResources {
        ignoreAssetsPatterns += listOf("!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*", "!CVS", "!thumbs.db", "!picasa.ini", "!*~")
        ignoreAssetsPatterns += "!$gameModel"
    }
}

// UntranslatedTextsTest, EnglishTexts and TranslationsTest read these files as they are, not through the classpath: a
// change to one of them runs the tests again.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/main/java"), fileTree("../glasses-sdk/src/main/java")).withPropertyName("textSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("src/main/res") { include("values/strings*.xml") }, fileTree("../glasses-sdk/src/main") { include("res/values/strings*.xml") })
        .withPropertyName("englishTexts").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(listOf("src", "../glasses-sdk/src").map { fileTree(it) { include("*/res/values-*/strings*.xml") } })
        .withPropertyName("translatedTexts").withPathSensitivity(PathSensitivity.RELATIVE)
    val update = providers.environmentVariable("XRBUDDY_UPDATE_TEXTS").getOrElse("")
    environment("XRBUDDY_UPDATE_TEXTS", update)
    // It then changes the lists, which are not an output: run it each time it is asked for.
    if (update == "1") { outputs.upToDateWhen { false }; outputs.cacheIf { false } }
}

androidComponents {
    onVariants { variant ->
        val pack = tasks.register<PackDepthModels>("pack${variant.name.replaceFirstChar { it.uppercase() }}DepthModels") {
            // A missing model is not an error: the app runs without it (the game profile falls back).
            depthModels.file("depth_anything_3_small_308x546.tflite").takeIf { it.asFile.isFile }?.let { baseModel.set(it) }
            depthModels.file(gameModel).takeIf { it.asFile.isFile }?.let { targetModel.set(it) }
        }
        variant.sources.assets?.addGeneratedSourceDirectory(pack, PackDepthModels::outputDir)
    }
}

/** Writes `models/<target>.delta`: the target model as literal bytes plus ranges copied from the base. */
abstract class PackDepthModels : DefaultTask() {
    @get:InputFile @get:Optional @get:PathSensitive(PathSensitivity.NONE) abstract val baseModel: RegularFileProperty
    @get:InputFile @get:Optional @get:PathSensitive(PathSensitivity.NONE) abstract val targetModel: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun pack() {
        val dir = outputDir.get().asFile
        dir.deleteRecursively()
        if (!baseModel.isPresent || !targetModel.isPresent) {
            logger.warn("A depth model is missing: no game-model delta; the game profile will run the video model.")
            return
        }
        val baseFile = baseModel.get().asFile
        val targetFile = targetModel.get().asFile
        if (isLfsPointer(baseFile) || isLfsPointer(targetFile)) {
            logger.warn("Depth models are Git LFS pointers: no game-model delta; the game profile will run the video model.")
            return
        }
        val base = baseFile.readBytes()
        val target = targetFile.readBytes()
        val sha = { b: ByteArray, off: Int, len: Int -> MessageDigest.getInstance("SHA-256").apply { update(b, off, len) }.digest() }
        // Every weight buffer of the base by size and content; then the target's, in file order.
        val index = HashMap<String, Int>()
        for ((off, len) in buffers(base)) if (len >= MIN_COPY) index.putIfAbsent("$len:" + sha(base, off, len).toHex(), off)
        val ops = mutableListOf<LongArray>() // [op, a, b]: literal (target offset, length) or copy (base offset, length)
        var cursor = 0
        for ((off, len) in buffers(target).sortedBy { it.first }) {
            if (len < MIN_COPY || off < cursor) continue
            val src = index["$len:" + sha(target, off, len).toHex()] ?: continue
            if (off > cursor) ops += longArrayOf(0, cursor.toLong(), (off - cursor).toLong())
            ops += longArrayOf(1, src.toLong(), len.toLong())
            cursor = off + len
        }
        if (cursor < target.size) ops += longArrayOf(0, cursor.toLong(), (target.size - cursor).toLong())

        val out = File(dir, "models/" + targetFile.nameWithoutExtension + ".delta")
        out.parentFile.mkdirs()
        DataOutputStream(out.outputStream().buffered(1 shl 16)).use { d ->
            fun i32(v: Int) = d.writeInt(Integer.reverseBytes(v))
            fun i64(v: Long) = d.writeLong(v.reverseBytesLong())
            i32(0x44425258); i32(1) // "XRBD", version 1
            i64(base.size.toLong()); i64(target.size.toLong()); d.write(sha(target, 0, target.size))
            i32(ops.size)
            for (op in ops) {
                d.writeByte(op[0].toInt())
                if (op[0] == 0L) { i32(op[2].toInt()); d.write(target, op[1].toInt(), op[2].toInt()) }
                else { i64(op[1]); i32(op[2].toInt()) }
            }
        }
        val copied = ops.filter { it[0] == 1L }.sumOf { it[2] }
        logger.lifecycle("Depth models: ${targetFile.name} packed as ${out.length() / 1024} KiB against ${baseFile.name} (${copied / 1048576} MiB shared)")
    }

    private fun isLfsPointer(f: File) = f.length() < 1024 && f.readText().startsWith("version https://git-lfs")

    private fun Long.reverseBytesLong(): Long = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0, this).order(ByteOrder.BIG_ENDIAN).getLong(0)

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    /** (data offset, length) of every Buffer of a TFLite flatbuffer (Model.buffers, field 4; Buffer.data, field 0). */
    private fun buffers(b: ByteArray): List<Pair<Int, Int>> {
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        fun field(table: Int, i: Int): Int? {
            val vt = table - buf.getInt(table)
            val o = 4 + 2 * i
            if (o >= (buf.getShort(vt).toInt() and 0xffff)) return null
            val fo = buf.getShort(vt + o).toInt() and 0xffff
            return if (fo == 0) null else table + fo
        }
        val root = buf.getInt(0)
        val f = field(root, 4) ?: return emptyList()
        val vec = f + buf.getInt(f)
        return (0 until buf.getInt(vec)).mapNotNull { k ->
            val entry = vec + 4 + 4 * k
            val table = entry + buf.getInt(entry)
            val d = field(table, 0) ?: return@mapNotNull null
            val data = d + buf.getInt(d)
            val len = buf.getInt(data)
            if (len > 0) (data + 4) to len else null
        }
    }

    private companion object {
        /** Smaller buffers (shapes, small constants) are not worth a copy operation. */
        const val MIN_COPY = 1024
    }
}
