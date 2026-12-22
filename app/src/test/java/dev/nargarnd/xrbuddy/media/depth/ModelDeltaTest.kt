package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.security.MessageDigest

class ModelDeltaTest {

    private val base = ByteArray(4096) { (it * 7 + 3).toByte() }

    /** A target made of: 100 own bytes, base[1000, 1500), 20 own bytes, base[0, 64). */
    private val target = ByteArray(100) { (200 - it).toByte() } + base.copyOfRange(1000, 1500) +
        ByteArray(20) { 9 } + base.copyOfRange(0, 64)

    private val ops = listOf(
        ModelDelta.OP_LITERAL to longArrayOf(0, 100),
        ModelDelta.OP_COPY to longArrayOf(1000, 500),
        ModelDelta.OP_LITERAL to longArrayOf(600, 20),
        ModelDelta.OP_COPY to longArrayOf(0, 64),
    )

    private fun rebuild(delta: ByteArray, base: ByteArray = this.base): ByteArray {
        val d = ByteArrayInputStream(delta).deltaStream()
        val header = ModelDelta.readHeader(d)
        val out = ByteArrayOutputStream()
        ModelDelta.apply(header, d, ByteBuffer.wrap(base), Channels.newChannel(out))
        return out.toByteArray()
    }

    @Test fun rebuildsTheTarget() {
        assertArrayEquals(target, rebuild(ModelDelta.write(base.size.toLong(), target, ops)))
    }

    @Test fun headerNamesTheTarget() {
        val h = ModelDelta.readHeader(ByteArrayInputStream(ModelDelta.write(base.size.toLong(), target, ops)).deltaStream())
        assertEquals(target.size.toLong(), h.targetSize)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(target), h.targetSha256)
        assertEquals(16, h.tag.length)
    }

    @Test fun refusesAnotherBase() {
        val other = base.copyOf().also { it[1200] = (it[1200] + 1).toByte() }
        assertThrows(IOException::class.java) { rebuild(ModelDelta.write(base.size.toLong(), target, ops), other) }
    }

    @Test fun refusesABaseOfAnotherSize() {
        assertThrows(IOException::class.java) { rebuild(ModelDelta.write(base.size.toLong(), target, ops), base.copyOf(4000)) }
    }

    @Test fun refusesACopyOutsideTheBase() {
        val bad = listOf(ModelDelta.OP_COPY to longArrayOf(4000, 200))
        assertThrows(IOException::class.java) { rebuild(ModelDelta.write(base.size.toLong(), base.copyOfRange(4000, 4096), bad)) }
    }

    @Test fun refusesSomethingElse() {
        assertThrows(IOException::class.java) { rebuild(ByteArray(64)) }
    }

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    @Test fun rebuildIntoWritesOnceThenReuses() {
        val delta = ModelDelta.write(base.size.toLong(), target, ops)
        var opened = 0
        val open = { opened++; ByteArrayInputStream(delta) }
        val dir = tmp.newFolder("models")
        val (first, built) = ModelDelta.rebuildInto(dir, "game", open) { ByteBuffer.wrap(base) }
        assertEquals(true, built)
        assertArrayEquals(target, first.readBytes())
        val before = opened
        val (again, builtAgain) = ModelDelta.rebuildInto(dir, "game", open) { error("the base must not be read again") }
        assertEquals(false, builtAgain)
        assertEquals(first, again)
        assertEquals("only the header is read when the file is there", before + 1, opened)
        assertEquals(listOf(first.name), dir.list()!!.toList())
    }

    @Test fun rebuildIntoDropsAnOlderModelAndHalfWrittenFiles() {
        val dir = tmp.newFolder("models")
        File(dir, "game-0123456789abcdef.tflite").writeBytes(ByteArray(10))
        File(dir, "game-feedfacecafebeef.tflite.tmp").writeBytes(ByteArray(10))
        File(dir, "depth.tflite").writeBytes(ByteArray(10)) // another model: left alone
        File(dir, "game-int8-0123456789abcdef.tflite").writeBytes(ByteArray(10)) // another stem: left alone
        val delta = ModelDelta.write(base.size.toLong(), target, ops)
        val (out, _) = ModelDelta.rebuildInto(dir, "game", { ByteArrayInputStream(delta) }) { ByteBuffer.wrap(base) }
        assertEquals(setOf(out.name, "depth.tflite", "game-int8-0123456789abcdef.tflite"), dir.list()!!.toSet())
    }

    @Test fun rebuildIntoKeepsNothingWhenTheBaseIsWrong() {
        val dir = tmp.newFolder("models")
        val delta = ModelDelta.write(base.size.toLong(), target, ops)
        val other = base.copyOf().also { it[1200] = (it[1200] + 1).toByte() }
        assertThrows(IOException::class.java) {
            ModelDelta.rebuildInto(dir, "game", { ByteArrayInputStream(delta) }) { ByteBuffer.wrap(other) }
        }
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    /**
     * The delta the build packed, applied to the real video model, gives the real game model back
     * byte for byte. Needs the models from Git LFS and a build that packed them (assembleDebug);
     * skipped otherwise (CI checks out without LFS).
     */
    @Test fun packedDeltaRebuildsTheBundledGameModel() {
        val models = File("src/main/assets/models")
        val video = File(models, "depth_anything_3_small_308x546.tflite")
        val game = File(models, "depth_anything_3_small_224x392.tflite")
        val delta = File("build/generated/assets/packDebugDepthModels/models/depth_anything_3_small_224x392.delta").takeIf { it.isFile }
        assumeTrue("models not checked out from Git LFS", video.length() > 1 shl 20 && game.length() > 1 shl 20)
        assumeTrue("no packed delta (run :app:assembleDebug first)", delta != null)
        val rebuilt = rebuild(delta!!.readBytes(), video.readBytes())
        val sha = MessageDigest.getInstance("SHA-256")
        assertArrayEquals(sha.digest(game.readBytes()), sha.digest(rebuilt))
        assertEquals(game.length(), rebuilt.size.toLong())
    }
}
