/*
 * This file is part of a personal fork of Loop Habit Tracker.
 *
 * Loop Habit Tracker is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * Loop Habit Tracker is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package org.isoron.uhabits.core.sync

import org.isoron.uhabits.core.BaseUnitTest
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.Frequency
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.NumericalHabitType
import org.junit.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HabitSyncPayloadTest : BaseUnitTest() {
    private val recordedAt = Instant.parse("2026-11-27T07:52:10Z")

    private fun payload(habit: Habit, value: Int, notes: String = "") =
        HabitSyncPayload.from(
            habit,
            timestamp(2026, 10, 27), // Java months are zero-based: November
            value,
            notes,
            eventId = "evt-1",
            recordedAt = recordedAt
        )!!

    @Test
    fun testYesNoValues() {
        val habit = fixtures.createEmptyHabit()
        assertTrue(payload(habit, Entry.YES_MANUAL).toJson().contains("\"value\":2,"))
        assertTrue(payload(habit, Entry.NO).toJson().contains("\"value\":0,"))
        assertTrue(payload(habit, Entry.SKIP).toJson().contains("\"value\":3,"))
        assertTrue(payload(habit, Entry.UNKNOWN).toJson().contains("\"value\":-1,"))
        assertTrue(payload(habit, Entry.YES_MANUAL).toJson().contains("\"numerical\":false,"))
    }

    @Test
    fun testNumericalValueIsMultipliedByThousand() {
        val habit = fixtures.createEmptyNumericalHabit(NumericalHabitType.AT_LEAST)
        val p = payload(habit, 60_000)
        assertEquals(60_000, p.value)
        assertTrue(p.numerical)
        assertTrue(p.toJson().contains("\"value\":60000,\"numerical\":true,"))
    }

    @Test
    fun testFullJson() {
        val habit = fixtures.createEmptyNumericalHabit(NumericalHabitType.AT_MOST)
        val json = payload(habit, 1_500, notes = "ok").toJson()
        val expected = "{" +
            "\"event_id\":\"evt-1\"," +
            "\"habit_uuid\":\"${habit.uuid}\"," +
            "\"habit_name\":\"Run\"," +
            "\"date\":\"2026-11-27\"," +
            "\"value\":1500," +
            "\"numerical\":true," +
            "\"unit\":\"miles\"," +
            "\"target_type\":\"AT_MOST\"," +
            "\"target_value\":2.0," +
            "\"notes\":\"ok\"," +
            "\"recorded_at\":\"2026-11-27T07:52:10Z\"," +
            "\"frequency_numerator\":1," +
            "\"frequency_denominator\":1" +
            "}"
        assertEquals(expected, json)
    }

    @Test
    fun testFrequency() {
        val habit = fixtures.createEmptyHabit()
        habit.frequency = Frequency.THREE_TIMES_PER_WEEK
        val json = payload(habit, Entry.YES_MANUAL).toJson()
        assertTrue(json.endsWith(",\"frequency_numerator\":3,\"frequency_denominator\":7}"))
    }

    @Test
    fun testEscaping() {
        val habit = fixtures.createEmptyHabit()
        habit.name = "Koude \"afsluiter\"\\"
        val json = payload(habit, Entry.YES_MANUAL, notes = "line1\nline2\t\u0001").toJson()
        assertTrue(json.contains("\"habit_name\":\"Koude \\\"afsluiter\\\"\\\\\""))
        assertTrue(json.contains("\"notes\":\"line1\\nline2\\t\\u0001\""))
    }

    @Test
    fun testMissingUuid() {
        val habit = fixtures.createEmptyHabit()
        habit.uuid = null
        assertNull(HabitSyncPayload.from(habit, timestamp(2026, 10, 27), Entry.YES_MANUAL, ""))
    }
}
