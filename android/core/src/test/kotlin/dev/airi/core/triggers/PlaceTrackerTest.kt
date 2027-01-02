package dev.airi.core.triggers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaceTrackerTest {
    private val home = Place("h", "Home", 40.0, -95.0, radiusM = 200, onLeave = true)
    private var clock = 1_000_000L

    /** A fix [metres] north of home, one minute after the previous one. */
    private fun fix(metres: Double, acc: Double = 30.0) = Fix(40.0 + metres / 111_195.0, -95.0, acc, clock.also { clock += 60_000 })

    private fun PlaceTracker.feed(metres: Double, acc: Double = 30.0) = fix(metres, acc).let { onFix(it, it.timeMs) }.map { it.second }

    @Test
    fun distanceIsRight() = assertEquals(111_195.0, distanceM(40.0, -95.0, 41.0, -95.0), 10.0)

    @Test
    fun firstFixIsOnlyABaseline() {
        val t = PlaceTracker(listOf(home))
        assertEquals(emptyList(), t.feed(0.0))
        assertEquals(emptyList(), t.feed(0.0))
        assertEquals(mapOf("h" to Side.INSIDE), t.sides)
    }

    @Test
    fun crossingNeedsTwoAgreeingFixes() {
        val t = PlaceTracker(listOf(home))
        t.feed(5_000.0)
        assertEquals(emptyList(), t.feed(50.0))
        assertEquals(PlaceTracker.CONFIRM_MS, t.nextCheckMs(true))
        assertEquals(listOf(Crossing.ARRIVE), t.feed(40.0))
        assertEquals(emptyList(), t.feed(900.0))
        assertEquals(listOf(Crossing.LEAVE), t.feed(1_500.0))
    }

    @Test
    fun oneBadFixIsIgnored() {
        val t = PlaceTracker(listOf(home))
        t.feed(0.0)
        assertEquals(emptyList(), t.feed(3_000.0))
        assertEquals(emptyList(), t.feed(10.0))
        assertEquals(emptyList(), t.feed(3_000.0))
    }

    @Test
    fun edgeAndVagueFixesChangeNothing() {
        val t = PlaceTracker(listOf(home))
        t.feed(0.0)
        repeat(4) { assertEquals(emptyList(), t.feed(230.0)) }
        repeat(4) { assertEquals(emptyList(), t.feed(900.0, acc = 1_000.0)) }
        assertEquals(mapOf("h" to Side.INSIDE), t.sides)
        t.feed(9_000.0, acc = 1_000.0) // vague, but far enough to be certain
        assertEquals(listOf(Crossing.LEAVE), t.feed(9_000.0, acc = 1_000.0))
    }

    @Test
    fun staleAndRepeatedFixesAreIgnored() {
        val t = PlaceTracker(listOf(home))
        t.feed(0.0)
        val f = fix(3_000.0)
        assertEquals(emptyList(), t.onFix(f, f.timeMs))
        assertEquals(emptyList(), t.onFix(f, f.timeMs)) // the same fix again is not confirmation
        val old = fix(3_000.0)
        assertEquals(emptyList(), t.onFix(old, old.timeMs + 600_000))
    }

    @Test
    fun savedSidesSurviveARestart() {
        val t = PlaceTracker(listOf(home), mapOf("h" to Side.INSIDE, "gone" to Side.INSIDE))
        assertEquals(setOf("h"), t.sides.keys)
        t.feed(3_000.0)
        assertEquals(listOf(Crossing.LEAVE), t.feed(3_000.0))
    }

    @Test
    fun reportedCrossingsAreNotRepeated() {
        val t = PlaceTracker(listOf(home))
        assertTrue(t.onReported("h", Crossing.ARRIVE))
        assertFalse(t.onReported("h", Crossing.ARRIVE))
        assertTrue(t.onReported("h", Crossing.LEAVE))
        assertFalse(t.onReported("unknown", Crossing.ARRIVE))
    }

    @Test
    fun checksSlowDownFarAwayAndWhenStill() {
        val t = PlaceTracker(listOf(home))
        t.feed(0.0)
        assertEquals(PlaceTracker.MIN_CHECK_MS, t.nextCheckMs(true))
        repeat(6) { t.feed(0.0) }
        assertTrue(t.still)
        assertEquals(PlaceTracker.MAX_CHECK_MS, t.nextCheckMs(true))
        assertEquals(PlaceTracker.MIN_CHECK_MS, t.nextCheckMs(false)) // no motion sensor: keep checking
        t.onMotion()
        assertEquals(PlaceTracker.MIN_CHECK_MS, t.nextCheckMs(true))
        val far = PlaceTracker(listOf(home)).apply { feed(14_000.0) }
        assertTrue(far.nextCheckMs(true) in 300_000..450_000)
    }

    @Test
    fun placesRoundTripAndValidate() {
        val all = listOf(home, home.copy(id = "w", name = "Work \"HQ\", é", cooldownMin = 0))
        assertEquals(all, decodePlaces(encodePlaces(all)))
        assertFailsWith<IllegalArgumentException> { home.copy(name = "a\nevent: x") }
        assertFailsWith<IllegalArgumentException> { home.copy(radiusM = 50) }
        assertFailsWith<IllegalArgumentException> { home.copy(onArrive = false, onLeave = false) }
    }
}
