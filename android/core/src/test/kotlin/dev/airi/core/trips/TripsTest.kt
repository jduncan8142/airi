package dev.airi.core.trips

import dev.airi.core.FakeBridge
import dev.airi.core.testContext
import dev.airi.core.tools.createTestServerCall
import dev.airi.core.triggers.Fix
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TripsTest {
    private val min = 60_000L
    private var t = 1_000_000_000L

    private fun north(km: Double) = GeoPoint(40.0 + km / 111.195, -95.0)
    private fun StopTracker.at(km: Double, speed: Double = 0.0, acc: Double = 30.0, after: Long = min): Stop? {
        t += after
        return north(km).let { onFix(Fix(it.latitude, it.longitude, acc, t), speed) }
    }
    private fun StopTracker.stay(km: Double) = repeat(12) { at(km) }

    @Test
    fun stayingMakesAStopAndDrivingLeavesIt() {
        val s = StopTracker()
        repeat(5) { assertNull(s.at(0.0)) }
        assertTrue(s.stops.isEmpty())
        s.stay(0.0)
        assertEquals(1, s.current?.visits)
        assertNull(s.at(0.1, 20.0)) // still there
        assertEquals(1, s.at(1.0, 15.0)?.visits)
        assertNull(s.current)
        assertNull(s.at(2.0, 15.0)) // reported once
    }

    @Test
    fun returningCountsAsTheSamePlace() {
        val s = StopTracker()
        s.stay(0.0); s.at(3.0, 20.0); s.at(6.0, 20.0)
        s.stay(0.1)
        assertEquals(1, s.stops.size)
        assertEquals(2, s.current?.visits)
        val restored = StopTracker(decodeStops(encodeStops(s.stops)), s.current!!.at)
        assertEquals(s.stops, restored.stops)
        assertEquals(2, restored.at(3.0, 20.0)?.visits)
    }

    @Test
    fun walkingAwayEndsTheStopWithoutADeparture() {
        val s = StopTracker()
        s.stay(0.0)
        for (km in listOf(0.4, 0.5, 0.6)) assertNull(s.at(km, 1.4))
        assertNull(s.current)
    }

    @Test
    fun carReportsADepartureOnlyOnce() {
        val s = StopTracker()
        s.stay(0.0)
        assertEquals(1, s.onCar(t)?.visits)
        assertNull(s.onCar(t + min))
        assertNull(s.at(1.0, 15.0))
        assertNull(s.onCar(t)) // on the road
    }

    @Test
    fun speedIsWorkedOutWhenTheFixHasNone() {
        val s = StopTracker()
        s.stay(0.0)
        val p = north(1.0)
        assertEquals(1, s.onFix(Fix(p.latitude, p.longitude, 30.0, t + min), null)?.visits)
    }

    @Test
    fun parkedPhoneIsCheckedRarelyUntilItMoves() {
        val s = StopTracker()
        assertEquals(2 * min, s.nextCheckMs(t, true))
        s.stay(0.0)
        assertEquals(30 * min to 5 * min, s.nextCheckMs(t, true) to s.nextCheckMs(t, false))
        s.onMotion(t)
        assertEquals(min, s.nextCheckMs(t, true))
    }

    @Test
    fun vagueFixesAreIgnored() {
        val s = StopTracker()
        s.stay(0.0)
        assertNull(s.at(5.0, 20.0, acc = 1_500.0))
        assertEquals(1, s.current?.visits)
    }

    private val now = 1_798_900_000_000L
    private fun stop(km: Double, visits: Int) = Stop(north(km), visits, now)
    private fun trip(km: Double?, inMin: Int, done: Boolean = false) = Trip("Event", "1 Main St", now + inMin * min, km?.let { north(it) }, done)
    private fun plan(from: Stop?, trips: List<Trip>, stops: List<Stop> = listOfNotNull(from), battery: Int = 80, plugged: Boolean = false) =
        planDeparture(now, from, stops, trips, Home("Home St 1", north(9.0)), battery, plugged)

    @Test
    fun newDestinationStartsNavigation() {
        val a = assertIs<NavAction.Go>(plan(stop(0.0, 9), listOf(trip(20.0, 45))))
        assertEquals("1 Main St" to false, a.address to a.ask)
    }

    @Test
    fun unknownAddressPositionCountsAsNew() = assertIs<NavAction.Go>(plan(stop(0.0, 9), listOf(trip(null, 45)))).let { }

    @Test
    fun routineTripsAreLeftAlone() {
        val work = stop(20.0, 50)
        assertIs<NavAction.Nothing>(plan(stop(0.0, 9), listOf(trip(20.0, 45)), listOf(stop(0.0, 9), work)))
        assertIs<NavAction.Nothing>(plan(stop(0.0, 9), emptyList()))
        // ...but not when leaving somewhere new
        assertEquals("Event", assertIs<NavAction.Go>(plan(stop(0.0, 1), listOf(trip(20.0, 45)), listOf(stop(0.0, 1), work))).label)
    }

    @Test
    fun leavingSomewhereNewWithNothingPlannedAsksAboutHome() {
        val a = assertIs<NavAction.Go>(plan(stop(0.0, 1), emptyList()))
        assertEquals("Home" to true, a.label to a.ask)
        assertIs<NavAction.Nothing>(planDeparture(now, stop(0.0, 1), emptyList(), emptyList(), null, 80, false))
        assertIs<NavAction.Nothing>(plan(stop(9.0, 1), emptyList())) // already home
        assertIs<NavAction.Nothing>(plan(null, emptyList())) // place unknown to us: don't guess
    }

    @Test
    fun lowBatteryAsksUnlessPluggedIn() {
        fun ask(b: Int, p: Boolean) = assertIs<NavAction.Go>(plan(stop(0.0, 9), listOf(trip(20.0, 45)), battery = b, plugged = p)).ask
        assertEquals(listOf(true, false, false), listOf(ask(39, false), ask(40, false), ask(10, true)))
    }

    @Test
    fun onlyTimelyUndoneTripsCount() {
        val from = stop(0.0, 9)
        for (bad in listOf(trip(20.0, 240), trip(20.0, -45), trip(20.0, 45, done = true), trip(0.05, 30))) assertIs<NavAction.Nothing>(plan(from, listOf(bad)))
        assertIs<NavAction.Go>(plan(from, listOf(trip(300.0, 360)))) // far away: leaving early makes sense
        // Leaving the first event: the next one is used.
        assertEquals("Event", assertIs<NavAction.Go>(plan(from, listOf(trip(0.05, -10), trip(20.0, 45)))).label)
    }

    private fun call(b: FakeBridge, json: String) =
        runBlocking { createTestServerCall(testContext(b), "trips_set", Json.parseToJsonElement(json).jsonObject) }

    @Test
    fun toolSavesTripsAndRejectsBadOnes() {
        val b = FakeBridge()
        val soon = Instant.now().plusSeconds(7_200).atOffset(ZoneOffset.ofHours(-6)).withNano(0)
        fun one(addr: String, at: String) = """{"trips":[{"title":"Dinner","address":"$addr","starts_at":"$at"}]}"""
        val (err, text) = call(b, one("5 Oak St, Town", soon.toString()))
        assertEquals(false, err, text)
        assertContains(text, "Dinner | 5 Oak St, Town")
        assertEquals(soon.toInstant().toEpochMilli(), b.trips!!.saved.single().startsMs)
        for (bad in listOf(one("x", "tomorrow"), one("a\\nb", soon.toString()), one("", soon.toString()), one("x", "2020-01-01T00:00:00Z"), "{}")) {
            assertTrue(call(b, bad).let { it.first && "BAD_ARGS" in it.second }, bad)
        }
        assertEquals(1, b.trips.saved.size) // a bad call changes nothing
        call(b, """{"trips":[]}""")
        assertTrue(b.trips.saved.isEmpty())
    }

    @Test
    fun tripsRoundTrip() = listOf(trip(20.0, 5), trip(null, 9, done = true)).let { assertEquals(it, decodeTrips(encodeTrips(it))) }
}
