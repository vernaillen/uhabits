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
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.isoron.uhabits.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Posts one [org.isoron.uhabits.core.sync.HabitSyncPayload] (already encoded
 * as JSON) to the Health Hub. WorkManager keeps the request until it succeeds,
 * so check-offs made offline are sent once the network is back.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val json = inputData.getString(KEY_PAYLOAD) ?: return@withContext Result.failure()
        val url = BuildConfig.HABIT_SYNC_URL
        if (url.isBlank()) return@withContext Result.success()

        try {
            val code = post(url, BuildConfig.HABIT_SYNC_TOKEN, json)
            when {
                code in 200..299 -> Result.success()
                isTransient(code) -> retryOrGiveUp("HTTP $code")
                else -> {
                    // 4xx other than 408/429: retrying will not help (bad token, bad payload).
                    Log.w(TAG, "Sync rejected with HTTP $code, dropping event")
                    Result.failure()
                }
            }
        } catch (e: IOException) {
            retryOrGiveUp(e.toString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not a network problem (e.g. a missing permission or a malformed URL):
            // retrying will not help, but make sure it shows up under the HabitSync tag.
            Log.e(TAG, "Sync failed, dropping event", e)
            Result.failure()
        }
    }

    private fun retryOrGiveUp(reason: String): Result {
        return if (runAttemptCount < MAX_ATTEMPTS) {
            Log.i(TAG, "Sync failed ($reason), will retry")
            Result.retry()
        } else {
            Log.w(TAG, "Sync failed ($reason) after $runAttemptCount attempts, dropping event")
            Result.failure()
        }
    }

    private fun post(url: String, token: String, json: String): Int {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val KEY_PAYLOAD = "payload"
        private const val TAG = "HabitSync"
        private const val TIMEOUT_MS = 15_000
        private const val MAX_ATTEMPTS = 15

        fun isTransient(code: Int) = code == 408 || code == 429 || code >= 500
    }
}
