package vn.vovgt.plus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.security.MessageDigest

internal object AudioScanContract {
    const val PREFS_NAME = "audio_cleaner_persistent_state"
    const val UNIQUE_WORK_NAME = "vov_audio_cleaner_scan"
    const val KEY_SOURCE_URI = "source_uri"
    const val KEY_SOURCE_NAME = "source_name"
    const val KEY_WORK_ID = "work_id"
    const val KEY_RESULT_FILE = "result_file"
    const val KEY_ERROR = "error_message"
    const val KEY_PROGRESS = "progress"
    const val KEY_PROGRESS_LABEL = "progress_label"

    fun uniqueWorkName(sourceUri: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourceUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "${UNIQUE_WORK_NAME}_${digest.take(16)}"
    }
}

internal object AudioScanResultStore {
    fun save(context: Context, result: AudioScanResult, id: UUID): File {
        val directory = File(context.filesDir, "audio-scan-results")
        check(directory.exists() || directory.mkdirs()) {
            "Không thể tạo thư mục lưu kết quả phân tích."
        }
        val destination = File(directory, "$id.json")
        val temporary = File(directory, "$id.json.tmp")
        val root = JSONObject()
            .put("durationMs", result.durationMs)
            .put("sampleRate", result.sampleRate)
            .put("channels", result.channels)
            .put("framesAnalyzed", result.framesAnalyzed)
            .put("candidateFrames", result.candidateFrames)
            .put("maxSongScore", result.maxSongScore.toDouble())
            .put("maxSingingScore", result.maxSingingScore.toDouble())
            .put("maxMusicScore", result.maxMusicScore.toDouble())
            .put("maxBackgroundScore", result.maxBackgroundScore.toDouble())
            .put("maxSpeechScore", result.maxSpeechScore.toDouble())
            .put("maxThemeScore", result.maxThemeScore.toDouble())
            .put("maxJingleScore", result.maxJingleScore.toDouble())
            .put("maxVocalMusicScore", result.maxVocalMusicScore.toDouble())
            .put("maxAcapellaScore", result.maxAcapellaScore.toDouble())
            .put("highConfidenceFrames", result.highConfidenceFrames)
            .put("vocalCandidateFrames", result.vocalCandidateFrames)
            .put("instrumentalCandidateFrames", result.instrumentalCandidateFrames)
            .put("protectedFrames", result.protectedFrames)
            .put("sourceUri", result.sourceUri)
            .put("sourceName", result.sourceName)
            .put("sourceMimeType", result.sourceMimeType)
            .put("timestampGapCount", result.timestampGapCount)
            .put("timestampGapMs", result.timestampGapMs)
            .put("timestampResetCount", result.timestampResetCount)
            .put("waveform", JSONArray().apply {
                result.waveform.forEach { put(it.toDouble()) }
            })
            .put("segments", JSONArray().apply {
                result.segments.forEach { segment ->
                    put(
                        JSONObject()
                            .put("id", segment.id)
                            .put("startMs", segment.startMs)
                            .put("endMs", segment.endMs)
                            .put("confidence", segment.confidence)
                            .put("reason", segment.reason)
                            .put("enabled", segment.enabled)
                            .put("manual", segment.manual)
                    )
                }
            })
        temporary.writeText(root.toString(), Charsets.UTF_8)
        if (destination.exists()) destination.delete()
        check(temporary.renameTo(destination)) {
            "Không thể lưu kết quả phân tích AI."
        }
        return destination
    }

    fun read(path: String): AudioScanResult? {
        return try {
            val file = File(path)
            if (!file.isFile) return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val waveformJson = root.getJSONArray("waveform")
            val waveform = List(waveformJson.length()) { index ->
                waveformJson.getDouble(index).toFloat()
            }
            val segmentsJson = root.getJSONArray("segments")
            val segments = List(segmentsJson.length()) { index ->
                val item = segmentsJson.getJSONObject(index)
                AudioCutSegment(
                    id = item.optString("id", UUID.randomUUID().toString()),
                    startMs = item.getLong("startMs"),
                    endMs = item.getLong("endMs"),
                    confidence = item.getInt("confidence"),
                    reason = item.optString("reason", "Bài hát"),
                    enabled = item.optBoolean("enabled", true),
                    manual = item.optBoolean("manual", false)
                )
            }
            AudioScanResult(
                durationMs = root.getLong("durationMs"),
                waveform = waveform,
                segments = segments,
                sampleRate = root.getInt("sampleRate"),
                channels = root.getInt("channels"),
                framesAnalyzed = root.optInt("framesAnalyzed", 0),
                candidateFrames = root.optInt("candidateFrames", 0),
                maxSongScore = root.optDouble("maxSongScore", 0.0).toFloat(),
                maxSingingScore = root.optDouble("maxSingingScore", 0.0).toFloat(),
                maxMusicScore = root.optDouble("maxMusicScore", 0.0).toFloat(),
                maxBackgroundScore = root.optDouble("maxBackgroundScore", 0.0).toFloat(),
                maxSpeechScore = root.optDouble("maxSpeechScore", 0.0).toFloat(),
                maxThemeScore = root.optDouble("maxThemeScore", 0.0).toFloat(),
                maxJingleScore = root.optDouble("maxJingleScore", 0.0).toFloat(),
                maxVocalMusicScore = root.optDouble("maxVocalMusicScore", 0.0).toFloat(),
                maxAcapellaScore = root.optDouble("maxAcapellaScore", 0.0).toFloat(),
                highConfidenceFrames = root.optInt("highConfidenceFrames", 0),
                vocalCandidateFrames = root.optInt("vocalCandidateFrames", 0),
                instrumentalCandidateFrames = root.optInt("instrumentalCandidateFrames", 0),
                protectedFrames = root.optInt("protectedFrames", 0),
                sourceUri = root.optString("sourceUri", ""),
                sourceName = root.optString("sourceName", ""),
                sourceMimeType = root.optString("sourceMimeType", ""),
                timestampGapCount = root.optInt("timestampGapCount", 0),
                timestampGapMs = root.optLong("timestampGapMs", 0L),
                timestampResetCount = root.optInt("timestampResetCount", 0)
            )
        } catch (_: Exception) {
            null
        }
    }
}

class AudioScanWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val uriText = inputData.getString(AudioScanContract.KEY_SOURCE_URI)
            ?: return Result.failure(workDataOf(AudioScanContract.KEY_ERROR to "Không tìm thấy tệp âm thanh đầu vào."))
        val uri = Uri.parse(uriText)
        val sourceName = inputData.getString(AudioScanContract.KEY_SOURCE_NAME).orEmpty()

        return try {
            setForeground(createForegroundInfo("Đang chuẩn bị mô hình AI…"))
            var lastPercent = -1
            val result = AudioCleanerEngine.scan(applicationContext, uri, sourceName) { value, label ->
                val normalized = value.coerceIn(0f, 1f)
                val percent = (normalized * 100f).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    setProgressAsync(
                        workDataOf(
                            AudioScanContract.KEY_PROGRESS to normalized,
                            AudioScanContract.KEY_PROGRESS_LABEL to label
                        )
                    )
                    updateNotification("$label ($percent%)")
                }
            }
            val resultFile = AudioScanResultStore.save(applicationContext, result, id)
            updateNotification("Đã phân tích xong " + sourceName.ifBlank { "bản ghi âm" })
            Result.success(
                workDataOf(AudioScanContract.KEY_RESULT_FILE to resultFile.absolutePath)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Result.failure(
                workDataOf(
                    AudioScanContract.KEY_ERROR to (
                        exception.message ?: "Không thể phân tích tệp âm thanh."
                    )
                )
            )
        }
    }

    private fun createForegroundInfo(message: String): ForegroundInfo {
        ensureNotificationChannel()
        val notification = buildNotification(message)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(message: String) {
        ensureNotificationChannel()
        NotificationManagerCompat.from(applicationContext)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun buildNotification(message: String): Notification {
        val openApp = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            4107,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("VOV Giao thông+ · Audio Cleaner")
            .setContentText(message.take(120))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Phân tích âm thanh",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Hiển thị tiến trình phân tích AI của Audio Cleaner"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private companion object {
        const val CHANNEL_ID = "vov_audio_cleaner_analysis"
        const val NOTIFICATION_ID = 4107
    }
}
