package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.session.TaskLister
import dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas
import dev.nargarnd.xrbuddy.space.windows.PipGuard
import dev.nargarnd.xrbuddy.space.windows.SpaceAskActivity
import dev.nargarnd.xrbuddy.space.windows.SpaceLaunch
import dev.nargarnd.xrbuddy.space.windows.SpacePlacement
import dev.nargarnd.xrbuddy.space.windows.SpaceStore
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** XR Space's windows: where they go, what is kept of them, and the shell output they are opened from. */
class SpaceWindowsTest {
    @Before fun english() = EnglishTexts.install()

    /** A window of 1600 pixels at scale 1 on the Beast (50° diagonal). */
    private val width = SpacePlacement.widthDeg(1600f, 2428f)
    private val spacing = width + SpacePlacement.GAP_DEG

    @Test fun `a 1600 pixel window is about 36 degrees wide on the Beast`() {
        assertEquals(36.5f, width, 0.2f)
    }

    @Test fun `the first window goes straight ahead unless the head is turned well away`() {
        assertEquals(0f, SpacePlacement.yawFor(8f, width, emptyList()), 0f)
        assertEquals(0f, SpacePlacement.yawFor(-11.9f, width, emptyList()), 0f)
        assertEquals(30f, SpacePlacement.yawFor(30f, width, emptyList()), 0f)
        assertEquals(-40f, SpacePlacement.yawFor(-40f, width, emptyList()), 0f)
    }

    @Test fun `the next window goes to the right of the one looked at`() {
        // Yaw is positive to the left: to the right is minus one spacing.
        assertEquals(-spacing, SpacePlacement.yawFor(0f, width, listOf(0f)), 0.01f)
        assertEquals(-spacing, SpacePlacement.yawFor(5f, width, listOf(0f)), 0.01f)
    }

    @Test fun `it goes to the left when the gaze is clearly left of the nearest window`() {
        assertEquals(spacing, SpacePlacement.yawFor(10f, width, listOf(0f)), 0.01f)
    }

    @Test fun `a third window skips the places taken`() {
        val two = listOf(0f, -spacing)
        // Looking at the first one: its right is taken, so the right of the second, or its left.
        val third = SpacePlacement.yawFor(0f, width, two)
        assertTrue(two.all { SpacePlacement.distance(it, third) >= SpacePlacement.MIN_GAP_SPACINGS * spacing })
        assertEquals(-2 * spacing, third, 0.01f)
    }

    @Test fun `looking at empty space puts the window there`() {
        assertEquals(120f, SpacePlacement.yawFor(120f, width, listOf(0f)), 0f)
    }

    @Test fun `yaws wrap around behind the head`() {
        assertEquals(-170f, SpacePlacement.wrap(190f), 1e-4f)
        assertEquals(180f, SpacePlacement.wrap(-180f), 1e-4f)
        assertEquals(20f, SpacePlacement.distance(170f, -170f), 1e-4f)
        // A window right of one at -170 wraps to the other side.
        val y = SpacePlacement.yawFor(-170f, width, listOf(-170f))
        assertTrue(y > 0f)
        assertEquals(spacing, SpacePlacement.distance(y, -170f), 0.01f)
    }

    @Test fun `six windows find six places on the ring`() {
        val yaws = mutableListOf<Float>()
        repeat(6) { yaws += SpacePlacement.yawFor(0f, width, yaws) }
        for (i in yaws.indices) for (j in i + 1 until yaws.size) {
            assertTrue("windows $i and $j overlap", SpacePlacement.distance(yaws[i], yaws[j]) >= SpacePlacement.MIN_GAP_SPACINGS * spacing)
        }
    }

    @Test fun `the store reads back what it wrote`() {
        val records = listOf(
            SpaceStore.Record("com.android.chrome/com.google.android.apps.chrome.Main", 0f, 0f, 1f, 1),
            SpaceStore.Record("com.example/com.example.Shell\$HomeActivity", -40.5f, 2.25f, 0.8f, 3),
        )
        assertEquals(records, SpaceStore.decode(SpaceStore.encode(records)))
        assertEquals(emptyList<SpaceStore.Record>(), SpaceStore.decode(SpaceStore.encode(emptyList())))
    }

    @Test fun `the store leaves out what it can't read`() {
        assertEquals(emptyList<SpaceStore.Record>(), SpaceStore.decode(""))
        assertEquals(emptyList<SpaceStore.Record>(), SpaceStore.decode("v0\na/b\t0\t0\t1\t1"))
        val s = "v1\na/b\t0\t0\t1\t1\nnot a line\nc/d\tNaN\t0\t1\t2\ne/f\t1\t2\t3"
        assertEquals(listOf(SpaceStore.Record("a/b", 0f, 0f, 1f, 1)), SpaceStore.decode(s))
    }

    @Test fun `the last space stays in the store until its windows are closed or opened again`() {
        val a = SpaceStore.Record("a/.A", 0f, 0f, 1f, 1)
        val b = SpaceStore.Record("b/.B", -40f, 0f, 1f, 2)
        val c = SpaceStore.Record("c/.C", 40f, 0f, 1f, 1)
        // A new space with only the picker open: the stored windows stay.
        assertEquals(listOf(a, b), SpaceStore.merge(emptyList(), listOf(a, b), null, 6))
        // A new app opened before Resume: added in front, the others kept.
        assertEquals(listOf(c, a, b), SpaceStore.merge(listOf(c), listOf(a, b), null, 6))
        // An app that has a window now is stored at its new place, once.
        val a2 = a.copy(yawDeg = 80f)
        assertEquals(listOf(a2, b), SpaceStore.merge(listOf(a2), listOf(a, b), null, 6))
        // The user closed b's window: it leaves the store.
        assertEquals(listOf(a), SpaceStore.merge(listOf(a), listOf(a, b), "b", 6))
        assertEquals(listOf(c), SpaceStore.merge(listOf(c), listOf(a, b), null, 1))
    }

    @Test fun `picture-in-picture mode is read from the app's own line`() {
        assertEquals("default", PipGuard.parseMode("No operations.\nDefault mode: allow\n"))
        assertEquals("ignore", PipGuard.parseMode("PICTURE_IN_PICTURE: ignore\n"))
        assertEquals("allow", PipGuard.parseMode("PICTURE_IN_PICTURE: allow; time=+1m2s ago\n"))
        // The uid's line is not what `appops set <pkg>` changes.
        assertEquals("default", PipGuard.parseMode("Uid mode: PICTURE_IN_PICTURE: deny\nPICTURE_IN_PICTURE: default\n"))
        assertNull(PipGuard.parseMode("Error: No UID for com.example in user 0\n"))
        assertNull(PipGuard.parseMode("PICTURE_IN_PICTURE: sometimes\n"))
    }

    @Test fun `the launcher activity is the last line of resolve-activity`() {
        val out = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\ncom.sec.android.app.popupcalculator/.Calculator\n"
        assertEquals("com.sec.android.app.popupcalculator/com.sec.android.app.popupcalculator.Calculator", SpaceLaunch.parseResolved(out, "com.sec.android.app.popupcalculator"))
        assertEquals("com.android.chrome/com.google.android.apps.chrome.Main", SpaceLaunch.parseResolved("com.android.chrome/com.google.android.apps.chrome.Main", "com.android.chrome"))
        assertNull(SpaceLaunch.parseResolved("No activity found\n", "com.example"))
        assertNull(SpaceLaunch.parseResolved("com.other/.Main\n", "com.example"))
    }

    @Test fun `the start clears the app's task and quotes the component`() {
        val cmd = SpaceLaunch.startCommand("com.example/.app.Shell\$HomeActivity", 42)
        assertTrue(cmd.startsWith("am start -W --display 42 --activity-clear-task -f 0x10000000 "))
        assertTrue(cmd.endsWith("-n 'com.example/.app.Shell\$HomeActivity'"))
        assertTrue(SpaceLaunch.implicitCommand("com.example", 7).endsWith("-p 'com.example'"))
    }

    @Test fun `an app's displays come from every task in the stack list`() {
        val out = """
            RootTask id=470 bounds=[0,0][1600,2560] displayId=0 userId=0
             configuration={1.0}
              taskId=470: com.example/.Main bounds=[0,0][1600,2560] userId=0 visible=false topActivity=ComponentInfo{com.example/.Main}

            RootTask id=484 bounds=[0,0][1920,1200] displayId=196 userId=0
              taskId=484: dev.nargarnd.xrbuddy/dev.nargarnd.xrbuddy.home.GlassesHomeActivity bounds=[0,0][1920,1200] userId=0 visible=true topActivity=ComponentInfo{x}
              taskId=490: com.example/.Other bounds=[0,0][1920,1200] userId=0 visible=false topActivity=ComponentInfo{x}

            RootTask id=500 bounds=[0,0][1600,900] displayId=201 userId=0
              taskId=500: com.other/.Main bounds=[0,0][1600,900] userId=0 visible=true topActivity=ComponentInfo{x}
        """.trimIndent()
        assertEquals(setOf(0, 196), TaskLister.displaysOf(out, "com.example"))
        assertEquals(setOf(201), TaskLister.displaysOf(out, "com.other"))
        assertEquals(emptySet<Int>(), TaskLister.displaysOf(out, "com.none"))
    }

    @Test fun `an app's tasks come with their root task and whether it can move`() {
        val out = """
            RootTask id=7246 bounds=[0,0][1200,2608] displayId=0 userId=0
             configuration={1.0 winConfig={ mBounds=Rect(0, 0 - 1200, 2608) mWindowingMode=fullscreen mActivityType=standard} display=0}
              taskId=7246: com.example/.Main bounds=[0,0][1200,2608] userId=0 visible=true topActivity=ComponentInfo{com.example/.Main}

            RootTask id=7300 bounds=[0,0][1200,2608] displayId=0 userId=0
             configuration={1.0 winConfig={ mWindowingMode=multi-window mActivityType=standard}}
              taskId=7301: com.split/.Main bounds=[0,0][1200,1300] userId=0 visible=true topActivity=ComponentInfo{x}
              taskId=7302: com.other/.Main bounds=[0,1300][1200,2608] userId=0 visible=true topActivity=ComponentInfo{x}

            RootTask id=7400 bounds=[700,1800][1150,2500] displayId=0 userId=0
             configuration={1.0 winConfig={ mWindowingMode=pinned mActivityType=standard}}
              taskId=7400: com.pip/.Player bounds=[700,1800][1150,2500] userId=0 visible=true topActivity=ComponentInfo{x}

            RootTask id=7500 bounds=[0,0][1600,900] displayId=201 userId=0
             configuration={1.0 winConfig={ mWindowingMode=fullscreen mActivityType=standard}}
              taskId=7500: com.example/.Second bounds=[0,0][1600,900] userId=0 visible=true topActivity=ComponentInfo{x}
        """.trimIndent()
        val example = TaskLister.tasksOf(out, "com.example")
        assertEquals(listOf(TaskLister.AppTask(7246, 7246, 0, 1, "fullscreen"), TaskLister.AppTask(7500, 7500, 201, 1, "fullscreen")), example)
        assertTrue(example.all { it.movable })
        val split = TaskLister.tasksOf(out, "com.split").single()
        assertEquals(7300, split.rootTaskId)
        assertEquals(false, split.movable)
        assertEquals("multi-window", split.windowingMode)
        assertEquals("It is in split screen", split.notMovable.toString())
        val pip = TaskLister.tasksOf(out, "com.pip").single()
        assertEquals(false, pip.movable)
        assertEquals("It is in picture-in-picture", pip.notMovable.toString())
        assertEquals(emptyList<TaskLister.AppTask>(), TaskLister.tasksOf(out, "com.none"))
    }

    @Test fun `a move takes the root task to the window's display`() {
        assertEquals("am display move-stack 7246 1457", SpaceLaunch.moveCommand(7246, 1457))
        assertNull(SpaceLaunch.moveRefusal(""))
        val err = "\nException occurred while executing 'display':\njava.lang.IllegalArgumentException: Argument expected after \"1457\""
        assertEquals("Exception occurred while executing 'display':", SpaceLaunch.moveRefusal(err))
        assertEquals("It is not full screen", TaskLister.AppTask(1, 1, 0, 1, "undefined").notMovable.toString())
    }

    /** `am start` takes them as words between quotes: names, never a text in the user's language. */
    @Test fun `the question gets the place and the reason by name`() {
        val extras = SpaceAskActivity.extras("com.example", SpaceAskActivity.Where.Glasses, TaskLister.NotMovable.Split)
        assertEquals(mapOf("package" to "com.example", "where" to "Glasses", "cant_move" to "Split"), extras)
        assertEquals(setOf("package", "where"), SpaceAskActivity.extras("com.example", SpaceAskActivity.Where.Phone, null).keys)
    }

    @Test fun `space open's argument names the app and how it comes in`() {
        val ask = dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Arrival.Ask
        val move = dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Arrival.Move
        val fresh = dev.nargarnd.xrbuddy.space.windows.SpaceWindows.Arrival.Fresh
        assertEquals("com.example" to ask, dev.nargarnd.xrbuddy.session.DiagReceiver.openTarget("com.example"))
        assertEquals("com.example" to move, dev.nargarnd.xrbuddy.session.DiagReceiver.openTarget("com.example:move"))
        assertEquals("com.example/.Main" to fresh, dev.nargarnd.xrbuddy.session.DiagReceiver.openTarget("com.example/.Main:fresh"))
        assertEquals("com.example" to ask, dev.nargarnd.xrbuddy.session.DiagReceiver.openTarget("com.example:ask"))
    }

    @Test fun `the bar of a window whose app left is its own part of the atlas`() {
        assertEquals(SpaceChromeAtlas.BAR_LEFT, SpaceChromeAtlas.barFor(1600, 900, left = true))
        assertEquals(SpaceChromeAtlas.BAR, SpaceChromeAtlas.barFor(1600, 900))
        assertEquals(SpaceChromeAtlas.BAR.width, SpaceChromeAtlas.BAR_LEFT.width)
        assertEquals(SpaceChromeAtlas.BAR.height, SpaceChromeAtlas.BAR_LEFT.height)
    }

    /** #103: what happens to a space kept under the model's name when the serial is read. */
    @Test fun `a space kept under the model's name moves to the serial once`() {
        val one = SpaceStore.encode(listOf(SpaceStore.Record("com.example/.Main", 0f, 0f, 1f, 1)))
        val empty = SpaceStore.encode(emptyList())
        assertEquals(SpaceStore.Adoption.None, SpaceStore.adoption(null, one))
        assertEquals(SpaceStore.Adoption.Moved, SpaceStore.adoption(one, null))
        // An SDK build stores an empty space under the serial: it does not block the move.
        assertEquals(SpaceStore.Adoption.Moved, SpaceStore.adoption(one, empty))
        assertEquals(SpaceStore.Adoption.Dropped, SpaceStore.adoption(empty, null))
        assertEquals(SpaceStore.Adoption.Dropped, SpaceStore.adoption(empty, one))
        // Both with windows: none is lost.
        assertEquals(SpaceStore.Adoption.Kept, SpaceStore.adoption(one, one))
    }

    /** [SpaceLaunch.appears] with an app that is there at the looks [seen] says, and the time it took. */
    private fun look(limitMs: Long, seen: (Int) -> Boolean): Pair<Boolean, Long> {
        var t = 0L
        var n = 0
        return SpaceLaunch.appears(limitMs, now = { t }, sleep = { t += it }) { seen(n++) } to t
    }

    @Test fun `an app that is there at once is found after two looks`() =
        assertEquals(true to SpaceLaunch.STEP_MS, look(500) { true })

    @Test fun `an app that shows up and goes away is not there`() {
        assertEquals(false, look(500) { it == 0 }.first)
        assertEquals(false, look(500) { it % 2 == 0 }.first)
    }

    @Test fun `an app that never shows up is given up at the limit`() = assertEquals(false to 500L, look(500) { false })

    @Test fun `an app first seen at the limit gets one more look`() {
        assertEquals(true to 600L, look(500) { it >= 5 })
        assertEquals(false, look(500) { it == 5 }.first)
    }
}
