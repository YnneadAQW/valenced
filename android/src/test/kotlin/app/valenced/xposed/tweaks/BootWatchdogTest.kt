package app.valenced.xposed.tweaks

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class BootWatchdogTest {
    private val dir: File = Files.createTempDirectory("valenced-watchdog-test").toFile()

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun StartClock.ticks(count: Int, inForeground: Boolean) = List(count) { tick(inForeground) }

    @Test
    fun `stalls after the foreground seconds`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 100)

        assertEquals(listOf(StartState.Waiting, StartState.Waiting, StartState.Stalled), clock.ticks(3, true))
    }

    @Test
    fun `background seconds don't count toward a stall`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 100)

        assertTrue(clock.ticks(10, false).all { it == StartState.Waiting })
        assertEquals(listOf(StartState.Waiting, StartState.Waiting, StartState.Stalled), clock.ticks(3, true))
    }

    @Test
    fun `foreground seconds add up across time in the background`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 100)

        assertEquals(StartState.Waiting, clock.tick(true))
        assertEquals(StartState.Waiting, clock.tick(false))
        assertEquals(StartState.Waiting, clock.tick(true))
        assertEquals(StartState.Waiting, clock.tick(false))
        assertEquals(StartState.Stalled, clock.tick(true))
    }

    @Test
    fun `a started app never stalls`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 100)

        clock.ticks(2, true)
        clock.markStarted()

        assertTrue(clock.ticks(10, true).all { it == StartState.Done })
    }

    @Test
    fun `stops watching a start that stays in the background`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 5)

        assertTrue(clock.ticks(4, false).all { it == StartState.Waiting })
        assertEquals(StartState.Done, clock.tick(false))
    }

    @Test
    fun `starts over for the next JS load`() {
        val clock = StartClock(stallSeconds = 3, watchSeconds = 100)

        clock.ticks(2, true)
        clock.markStarted()
        clock.reset()

        assertEquals(listOf(StartState.Waiting, StartState.Waiting, StartState.Stalled), clock.ticks(3, true))
    }

    @Test
    fun `only the second stall in a row finds the marker`() {
        val marker = File(dir, "files/valenced/stalled_boot")

        assertFalse(marker.markStalled())
        assertTrue(marker.isFile)
        assertTrue(marker.markStalled())

        // A good start deletes it
        marker.delete()
        assertFalse(marker.markStalled())
    }
}
