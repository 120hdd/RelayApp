package com.erelay.relay

import com.erelay.relay.data.TimePlan
import com.erelay.relay.data.TimeRun
import com.erelay.relay.data.TimeStop
import com.erelay.relay.data.TimedRow
import com.erelay.relay.data.parseTimePlan
import com.erelay.relay.data.parseTimedRow
import com.erelay.relay.ui.firstOf
import com.erelay.relay.ui.howLong
import com.erelay.relay.ui.howMany
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServersTest {
    @Test fun saysTimesAsTheDesktopDoes() {
        assertEquals(listOf("1 min", "97 min", "119 min", "2 h", "6½ h"), listOf(1, 97, 119, 120, 391).map { howLong(it).label })
        assertEquals("minute", howLong(1).unit)
        assertEquals("hours", howLong(120).unit)
    }

    @Test fun readsThePlan() {
        val p = parseTimePlan(JSONObject("""{"ok":true,"total":1572,"pool":226,"scope":"location","stops":[
            {"scope":"company","count":2,"minutes":1},{"scope":"location","count":56,"minutes":2}],
            "companies":[{"name":"M247 AS9009","owner":"M247","asn":"AS9009","count":72}],"chosen":["M247 AS9009"],
            "untraced":820,"sites":["a.example"],"opened":[{"host":"a.example","count":3}]}"""))
        assertEquals(1, p.at)
        assertEquals(setOf("M247 AS9009"), p.chosen)
        assertEquals(listOf("a.example" to 3), p.opened)
        assertEquals("56 of the 226 that company has.", howMany(p, p.stops[1]))
        assertEquals("All 3 of them.", howMany(TimePlan(total = 3), TimeStop("all", 3, 1)))
        assertTrue(parseTimePlan(JSONObject("""{"ok":true}""")).stops.isEmpty())
    }

    @Test fun countsDownByWhatItMeasured() {
        fun row(i: Int, s: Float) = TimedRow("$i", "de", "Berlin", s > 0, s, true)
        val run = TimeRun(running = true, total = 60, minutes = 30, startedAt = 0)
        assertEquals(30, run.minutesLeft(60_000))
        // Ten in one minute: fifty to go are five.
        val ten = run.copy(rows = List(10) { row(it, if (it == 3) 0f else 1f + it) })
        assertEquals(5, ten.minutesLeft(60_000))
        assertEquals(9, ten.up)
        assertEquals("0", ten.quickest?.file)
        assertEquals(1, run.copy(total = 10, rows = ten.rows).minutesLeft(60_000))
    }

    @Test fun aChosenCompanyIsNeverOutOfSight() {
        assertEquals(listOf(1, 2, 9), firstOf((1..9).toList(), 2) { it == 9 })
        assertEquals(listOf(1, 2, 3), firstOf(listOf(1, 2, 3), 2) { false })
    }

    @Test fun readsARow() {
        val r = parseTimedRow(JSONObject("""{"file":"x.ovpn","country":"nl","place":"Amsterdam","up":true,"seconds":0.8,
            "answered":true,"sites":[{"host":"a.example","served":false}]}"""))
        assertEquals(0.8f, r.seconds, 0.001f)
        assertEquals(listOf("a.example" to false), r.sites)
    }
}
