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

import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * One check-off (or entered value) as sent to the Health Hub endpoint
 * `POST /ingest/habits`. See docs/BOUWPLAN.md.
 *
 * [value] is Loop's raw entry value: YES_MANUAL=2, YES_AUTO=1, NO=0, SKIP=3,
 * UNKNOWN=-1 (the check was cleared), and for numerical habits the amount
 * multiplied by 1000.
 *
 * The schedule is sent as [frequencyNumerator] times per [frequencyDenominator]
 * days (1/1 = daily), so the server can tell daily from weekly habits.
 */
data class HabitSyncPayload(
    val eventId: String,
    val habitUuid: String,
    val habitName: String,
    val date: String,
    val value: Int,
    val numerical: Boolean,
    val unit: String,
    val targetType: String,
    val targetValue: Double,
    val notes: String,
    val recordedAt: String,
    val frequencyNumerator: Int,
    val frequencyDenominator: Int
) {
    fun toJson(): String = buildString {
        append('{')
        appendField("event_id", eventId)
        append(',')
        appendField("habit_uuid", habitUuid)
        append(',')
        appendField("habit_name", habitName)
        append(',')
        appendField("date", date)
        append(",\"value\":").append(value)
        append(",\"numerical\":").append(numerical)
        append(',')
        appendField("unit", unit)
        append(',')
        appendField("target_type", targetType)
        append(",\"target_value\":").append(if (targetValue.isFinite()) targetValue else 0.0)
        append(',')
        appendField("notes", notes)
        append(',')
        appendField("recorded_at", recordedAt)
        append(",\"frequency_numerator\":").append(frequencyNumerator)
        append(",\"frequency_denominator\":").append(frequencyDenominator)
        append('}')
    }

    private fun StringBuilder.appendField(key: String, value: String) {
        append('"').append(key).append("\":\"").append(escape(value)).append('"')
    }

    companion object {
        /**
         * Builds the payload for one entry. Returns null when the habit has no
         * uuid, since the server keys entries on it.
         */
        fun from(
            habit: Habit,
            timestamp: Timestamp,
            value: Int,
            notes: String,
            eventId: String = UUID.randomUUID().toString(),
            recordedAt: Instant = Instant.now()
        ): HabitSyncPayload? {
            val uuid = habit.uuid ?: return null
            return HabitSyncPayload(
                eventId = eventId,
                habitUuid = uuid,
                habitName = habit.name,
                date = timestamp.toString(),
                value = value,
                numerical = habit.isNumerical,
                unit = habit.unit,
                targetType = habit.targetType.name,
                targetValue = habit.targetValue,
                notes = notes,
                recordedAt = recordedAt.toString(),
                frequencyNumerator = habit.frequency.numerator,
                frequencyDenominator = habit.frequency.denominator
            )
        }

        fun escape(s: String): String = buildString {
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
                }
            }
        }
    }
}
