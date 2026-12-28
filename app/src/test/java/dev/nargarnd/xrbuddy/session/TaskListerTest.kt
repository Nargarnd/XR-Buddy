package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskListerTest {
    private val home = "dev.nargarnd.xrbuddy.home.GlassesHomeActivity"

    @Test fun `glasses home's displays come from its own tasks only`() {
        val out = """
            RootTask id=470 bounds=[0,0][1080,2640] displayId=0 userId=0
              taskId=470: dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.ui.MainActivity bounds=[0,0][1080,2640] userId=0 visible=true topActivity=ComponentInfo{x}

            RootTask id=484 bounds=[0,0][1920,1200] displayId=196 userId=0
              taskId=484: dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.home.GlassesHomeActivity bounds=[0,0][1920,1200] userId=0 visible=true topActivity=ComponentInfo{x}

            RootTask id=500 bounds=[0,0][1920,1200] displayId=201 userId=0
              taskId=500: dev.nargarnd.xrbuddy/.home.GlassesHomeActivity bounds=[0,0][1920,1200] userId=0 visible=true topActivity=ComponentInfo{x}
        """.trimIndent()
        assertEquals(setOf(196), TaskLister.displaysOfActivity(out, "dev.nargarnd.xrbuddy.debug", home))
        // The release build, its class written short.
        assertEquals(setOf(201), TaskLister.displaysOfActivity(out, "dev.nargarnd.xrbuddy", home))
        assertEquals(emptySet<Int>(), TaskLister.displaysOfActivity(out, "dev.nargarnd.xrbuddy.debug", "dev.nargarnd.xrbuddy.Other"))
    }
}
