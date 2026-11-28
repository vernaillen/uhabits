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

package org.isoron.uhabits.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.isoron.uhabits.BuildConfig
import org.isoron.uhabits.core.AppScope
import org.isoron.uhabits.core.commands.Command
import org.isoron.uhabits.core.commands.CommandRunner
import org.isoron.uhabits.core.commands.CreateRepetitionCommand
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.Timestamp
import org.isoron.uhabits.core.sync.HabitSyncPayload
import org.isoron.uhabits.core.utils.DateUtils
import org.isoron.uhabits.inject.AppContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Listens to the commands run by the app and queues every check-off for the
 * Health Hub. The app, notifications and widgets all go through
 * [CreateRepetitionCommand], so this one hook covers all three.
 *
 * Does nothing when no sync URL is configured in local.properties.
 */
@AppScope
class HabitSyncListener
@Inject constructor(
    @AppContext private val context: Context,
    private val commandRunner: CommandRunner,
    private val habitList: HabitList
) : CommandRunner.Listener {

    val isConfigured: Boolean
        get() = BuildConfig.HABIT_SYNC_URL.isNotBlank()

    override fun onCommandFinished(command: Command) {
        if (command !is CreateRepetitionCommand) return
        enqueue(command.habit, command.timestamp, command.value, command.notes)
    }

    fun startListening() {
        commandRunner.addListener(this)
    }

    fun stopListening() {
        commandRunner.removeListener(this)
    }

    /**
     * Queues every entry the user made in the last [days] days, for all
     * habits. Uses the original entries (what was actually tapped or typed),
     * not Loop's computed ones, so the server gets the same events the
     * listener would have sent. Returns the number of queued entries.
     */
    fun resyncRecent(days: Int): Int {
        if (!isConfigured) return 0
        val today = DateUtils.getTodayWithOffset()
        val from = today.minus(days - 1)
        var count = 0
        for (habit in habitList) {
            for (entry in habit.originalEntries.getByInterval(from, today)) {
                if (entry.value == Entry.UNKNOWN) continue
                if (enqueue(habit, entry.timestamp, entry.value, entry.notes)) count++
            }
        }
        return count
    }

    private fun enqueue(habit: Habit, timestamp: Timestamp, value: Int, notes: String): Boolean {
        if (!isConfigured) return false
        val payload = HabitSyncPayload.from(habit, timestamp, value, notes) ?: return false
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(SyncWorker.KEY_PAYLOAD to payload.toJson()))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context).enqueue(request)
        return true
    }

    companion object {
        const val WORK_TAG = "habit-sync"
    }
}
