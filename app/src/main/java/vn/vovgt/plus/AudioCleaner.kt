package vn.vovgt.plus

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import net.qiujuer.lame.Lame
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf

internal data class AudioCutSegment(
    val id: String = UUID.randomUUID().toString(),
    val startMs: Long,
    val endMs: Long,
    val confidence: Int,
    val reason: String = "Bài hát",
    val enabled: Boolean = true,
    val manual: Boolean = false
)

internal data class AudioFrameScores(
    val startMs: Long,
    val endMs: Long,
    val song: Float,
    val singing: Float,
    val music: Float,
    val background: Float,
    val theme: Float,
    val jingle: Float,
    val speech: Float,
    val vocalMusic: Float = 0f,
    val acapella: Float = 0f
)

internal data class SongFrameDecision(
    val candidate: Boolean,
    val highConfidence: Boolean,
    val confidence: Int,
    val vocal: Boolean,
    val instrumental: Boolean,
    val isProtected: Boolean
)

internal object SongFrameClassifier {
    fun classify(frame: AudioFrameScores): SongFrameDecision {
        val strongVocal = frame.song >= 0.16f ||
            frame.singing >= 0.24f ||
            frame.vocalMusic >= 0.24f ||
            frame.acapella >= 0.20f

        val cueProtected = maxOf(frame.theme, frame.jingle) >= 0.30f
        val backgroundBedProtected =
            frame.background >= 0.25f &&
            frame.speech >= 0.35f &&
            !strongVocal &&
            frame.song < 0.06f

        val vocalCandidate =
            frame.music >= 0.30f &&
            (frame.song >= 0.06f ||
                frame.singing >= 0.10f ||
                frame.vocalMusic >= 0.10f ||
                frame.acapella >= 0.10f)

        val instrumentalCandidate =
            frame.music >= 0.72f &&
            frame.speech <= 0.22f &&
            frame.background < 0.45f

        val candidate = (frame.song >= 0.08f || vocalCandidate || instrumentalCandidate) &&
            !cueProtected &&
            !backgroundBedProtected

        val highConfidence = candidate && (
            frame.song >= 0.16f ||
                (frame.singing >= 0.24f && frame.music >= 0.45f) ||
                (frame.vocalMusic >= 0.25f && frame.music >= 0.45f) ||
                (frame.acapella >= 0.20f && frame.music >= 0.45f) ||
                (instrumentalCandidate &&
                    frame.music >= 0.90f &&
                    frame.speech <= 0.12f &&
                    frame.background <= 0.20f)
            )

        val rawConfidence = maxOf(
            frame.song * 1.15f,
            frame.singing,
            frame.vocalMusic,
            frame.acapella,
            if (instrumentalCandidate) frame.music * 0.72f else 0f
        )
        return SongFrameDecision(
            candidate = candidate,
            highConfidence = highConfidence,
            confidence = (rawConfidence * 100f).toInt().coerceIn(1, 99),
            vocal = vocalCandidate,
            instrumental = instrumentalCandidate,
            isProtected = cueProtected || backgroundBedProtected
        )
    }
}

private data class AudioTrackInfo(
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val timestampGapCount: Int = 0,
    val timestampGapMs: Long = 0L,
    val timestampResetCount: Int = 0,
    val mimeType: String = ""
)

internal data class AudioScanResult(
    val durationMs: Long,
    val waveform: List<Float>,
    val segments: List<AudioCutSegment>,
    val sampleRate: Int,
    val channels: Int,
    val framesAnalyzed: Int = 0,
    val candidateFrames: Int = 0,
    val maxSongScore: Float = 0f,
    val maxSingingScore: Float = 0f,
    val maxMusicScore: Float = 0f,
    val maxBackgroundScore: Float = 0f,
    val maxSpeechScore: Float = 0f,
    val maxThemeScore: Float = 0f,
    val maxJingleScore: Float = 0f,
    val maxVocalMusicScore: Float = 0f,
    val maxAcapellaScore: Float = 0f,
    val highConfidenceFrames: Int = 0,
    val vocalCandidateFrames: Int = 0,
    val instrumentalCandidateFrames: Int = 0,
    val protectedFrames: Int = 0,
    val sourceUri: String = "",
    val sourceName: String = "",
    val sourceMimeType: String = "",
    val timestampGapCount: Int = 0,
    val timestampGapMs: Long = 0L,
    val timestampResetCount: Int = 0
)

internal data class AudioExportResult(
    val previewFile: File,
    val sourceUri: Uri,
    val sourceName: String,
    val sourceMimeType: String,
    val fileName: String,
    val reportText: String,
    val removedMs: Long,
    val keptMs: Long,
    val timestampGapMs: Long = 0L,
    val bitrateKbps: Int = Mp3OutputConfig.BITRATE_KBPS
)

internal enum class AudioSaveChoice {
    BOTH,
    EDITED_ONLY,
    ORIGINAL_ONLY
}

internal data class AudioSaveSummary(
    val savedFiles: List<String>,
    val failures: List<String>
)

internal object Mp3OutputConfig {
    const val BITRATE_KBPS = 192
    private val lowerSampleRates = listOf(32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000)

    fun sampleRateFor(inputSampleRate: Int): Int {
        require(inputSampleRate >= 8_000) { "Tần số lấy mẫu dưới 8 kHz chưa được MP3 encoder hỗ trợ." }
        return if (inputSampleRate >= 44_100) {
            44_100
        } else {
            lowerSampleRates.firstOrNull { it <= inputSampleRate }
                ?: error("Không tìm được tần số MP3 phù hợp cho nguồn âm thanh.")
        }
    }

    fun bitrateFor(sampleRate: Int): Int = when {
        sampleRate >= 32_000 -> 192
        sampleRate >= 16_000 -> 160
        else -> 64
    }

    // LAME's documented worst-case output buffer: 1.25 * samplesPerChannel + 7200.
    // The Android wrapper's getMp3bufferSize(samples) calculation under-allocates for MPEG-1.
    fun outputBufferSize(samplesPerChannel: Int): Int {
        require(samplesPerChannel > 0) { "Số mẫu PCM phải lớn hơn 0." }
        val size = (samplesPerChannel.toLong() * 5L + 3L) / 4L + 7_200L
        require(size <= Int.MAX_VALUE) { "PCM buffer quá lớn để mã hóa MP3." }
        return size.toInt()
    }
}

internal object AudioTimelineCompactor {
    fun overlapDurationUs(
        gapStartUs: Long,
        gapEndUs: Long,
        keepIntervalsMs: List<Pair<Long, Long>>
    ): Long {
        if (gapEndUs <= gapStartUs) return 0L
        return keepIntervalsMs.sumOf { (startMs, endMs) ->
            val overlapStartUs = max(gapStartUs, startMs.coerceAtLeast(0L) * 1_000L)
            val overlapEndUs = min(gapEndUs, endMs.coerceAtLeast(0L) * 1_000L)
            (overlapEndUs - overlapStartUs).coerceAtLeast(0L)
        }
    }
}

internal object SongSegmentDetector {
    private const val JOIN_GAP_MS = 1_600L
    private const val EDGE_PADDING_MS = 320L
    private const val MIN_SEGMENT_MS = 900L
    private const val SPEECH_BARRIER_SCORE = 0.45f

    fun detect(frames: List<AudioFrameScores>, durationMs: Long): List<AudioCutSegment> {
        val ordered = frames.sortedBy { it.startMs }
        val speechBarriers = ordered.filter(::isSpeechBarrier)
        val groups = mutableListOf<MutableList<AudioFrameScores>>()
        var current: MutableList<AudioFrameScores>? = null
        var lastCandidateEndMs = -1L
        var blockedUntilMs = 0L

        for (frame in ordered) {
            if (isSpeechBarrier(frame)) {
                current = null
                lastCandidateEndMs = -1L
                blockedUntilMs = max(blockedUntilMs, frame.endMs)
                continue
            }

            // A YAMNet window can overlap the speech window on both sides.
            // Do not auto-cut overlapping windows; false negatives are safer than deleting speech.
            if (frame.startMs < blockedUntilMs) {
                current = null
                lastCandidateEndMs = -1L
                continue
            }

            val decision = SongFrameClassifier.classify(frame)
            if (decision.candidate) {
                if (current == null || frame.startMs - lastCandidateEndMs > JOIN_GAP_MS) {
                    current = mutableListOf()
                    groups += current
                }
                current.add(frame)
                lastCandidateEndMs = max(lastCandidateEndMs, frame.endMs)
            } else if (current != null && frame.startMs - lastCandidateEndMs > JOIN_GAP_MS) {
                current = null
            }
        }

        return groups.mapNotNull { group ->
            val first = group.first()
            val last = group.maxBy { it.endMs }
            val previousSpeech = speechBarriers.lastOrNull { it.startMs <= first.startMs }
            val nextSpeech = speechBarriers.firstOrNull { it.startMs >= last.startMs }
            val start = maxOf(
                0L,
                first.startMs - EDGE_PADDING_MS,
                previousSpeech?.endMs ?: 0L
            )
            val end = minOf(
                durationMs,
                last.endMs + EDGE_PADDING_MS,
                nextSpeech?.startMs ?: durationMs
            )
            if (end - start < MIN_SEGMENT_MS) return@mapNotNull null

            val decisions = group.map(SongFrameClassifier::classify)
            val strongFrames = decisions.count { it.highConfidence }
            val requiredStrongFrames = max(2, kotlin.math.ceil(group.size * 0.40).toInt())
            val highConfidence = strongFrames >= requiredStrongFrames && end - start >= 2_000L
            val confidence = decisions.map { it.confidence }.average().toInt().coerceIn(1, 99)

            AudioCutSegment(
                startMs = start,
                endMs = end,
                confidence = confidence,
                reason = if (highConfidence) "Bài hát" else "Âm nhạc cần nghe kiểm tra",
                enabled = highConfidence
            )
        }
    }

    private fun isSpeechBarrier(frame: AudioFrameScores): Boolean {
        val strongSongVocal = frame.song >= 0.16f ||
            frame.singing >= 0.24f ||
            frame.vocalMusic >= 0.24f ||
            frame.acapella >= 0.20f
        return frame.speech >= SPEECH_BARRIER_SCORE && !strongSongVocal
    }
}

@Composable
internal fun AudioCleanerScreen(
    onPreview: (Uri, String, Long) -> Unit,
    report: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanPrefs = remember(context) {
        context.getSharedPreferences(AudioScanContract.PREFS_NAME, Context.MODE_PRIVATE)
    }
    var sourceUri by remember {
        mutableStateOf(scanPrefs.getString(AudioScanContract.KEY_SOURCE_URI, null)?.let(Uri::parse))
    }
    var sourceName by remember {
        mutableStateOf(scanPrefs.getString(AudioScanContract.KEY_SOURCE_NAME, "").orEmpty())
    }
    var scanResult by remember { mutableStateOf<AudioScanResult?>(null) }
    var segments by remember { mutableStateOf<List<AudioCutSegment>>(emptyList()) }
    var scanWorkId by remember {
        mutableStateOf(scanPrefs.getString(AudioScanContract.KEY_WORK_ID, null))
    }
    var scanBusy by remember { mutableStateOf(scanWorkId != null) }
    var exportBusy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var progressLabel by remember { mutableStateOf(if (scanWorkId != null) "Đang khôi phục tác vụ phân tích…" else "") }
    var errorMessage by remember { mutableStateOf("") }
    var showManualDialog by remember { mutableStateOf(false) }
    var manualStart by remember { mutableStateOf("00:00") }
    var manualEnd by remember { mutableStateOf("00:15") }
    var exportResult by remember { mutableStateOf<AudioExportResult?>(null) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var saveChoice by remember { mutableStateOf(AudioSaveChoice.EDITED_ONLY) }
    var saveBusy by remember { mutableStateOf(false) }
    var saveMessage by remember { mutableStateOf("") }

    fun clearExportPreview() {
        exportResult?.previewFile?.delete()
        exportResult = null
        showSaveDialog = false
        saveMessage = ""
    }

    DisposableEffect(exportResult?.previewFile?.absolutePath) {
        val previewFile = exportResult?.previewFile
        onDispose { previewFile?.delete() }
    }

    LaunchedEffect(Unit) {
        val savedResultPath = scanPrefs.getString(AudioScanContract.KEY_RESULT_FILE, null)
        if (savedResultPath != null && scanWorkId == null) {
            val restored = withContext(Dispatchers.IO) {
                AudioScanResultStore.read(savedResultPath)
            }
            if (restored != null && restored.sourceUri == sourceUri?.toString()) {
                scanResult = restored
                segments = restored.segments
                progress = 1f
                progressLabel = "Đã khôi phục kết quả của tệp này."
            } else {
                scanPrefs.edit().remove(AudioScanContract.KEY_RESULT_FILE).apply()
            }
        }
    }

    LaunchedEffect(scanWorkId) {
        val workIdText = scanWorkId ?: return@LaunchedEffect
        val workId = runCatching { UUID.fromString(workIdText) }.getOrNull()
        if (workId == null) {
            scanPrefs.edit().remove(AudioScanContract.KEY_WORK_ID).apply()
            scanWorkId = null
            scanBusy = false
            errorMessage = "Không tìm thấy mã tác vụ phân tích. Vui lòng quét lại."
            return@LaunchedEffect
        }
        val workManager = WorkManager.getInstance(context)
        while (true) {
            val info = try {
                withContext(Dispatchers.IO) { workManager.getWorkInfoById(workId).get() }
            } catch (exception: Exception) {
                null
            }
            if (info == null) {
                scanBusy = false
                scanPrefs.edit().remove(AudioScanContract.KEY_WORK_ID).apply()
                scanWorkId = null
                errorMessage = "Không thể khôi phục trạng thái phân tích. Vui lòng thử lại."
                return@LaunchedEffect
            }
            progress = info.progress.getFloat(AudioScanContract.KEY_PROGRESS, progress).coerceIn(0f, 1f)
            progressLabel = info.progress.getString(AudioScanContract.KEY_PROGRESS_LABEL)
                ?: if (info.state == androidx.work.WorkInfo.State.ENQUEUED) "Đang chờ chạy phân tích…" else "Đang phân tích âm thanh…"
            when (info.state) {
                androidx.work.WorkInfo.State.SUCCEEDED -> {
                    val resultPath = info.outputData.getString(AudioScanContract.KEY_RESULT_FILE)
                    val restored = if (resultPath != null) {
                        withContext(Dispatchers.IO) { AudioScanResultStore.read(resultPath) }
                    } else null
                    if (restored != null && restored.sourceUri == sourceUri?.toString()) {
                        scanResult = restored
                        segments = restored.segments
                        progress = 1f
                        progressLabel = "Đã hoàn tất quét."
                        scanPrefs.edit()
                            .putString(AudioScanContract.KEY_RESULT_FILE, resultPath)
                            .remove(AudioScanContract.KEY_WORK_ID)
                            .apply()
                        report("AI đã quét xong bản ghi: ${restored.segments.size} đoạn nghi là bài hát.")
                    } else {
                        errorMessage = "Tác vụ đã kết thúc nhưng không đọc được kết quả. Vui lòng quét lại."
                        scanPrefs.edit().remove(AudioScanContract.KEY_WORK_ID).apply()
                    }
                    scanBusy = false
                    scanWorkId = null
                    return@LaunchedEffect
                }
                androidx.work.WorkInfo.State.FAILED -> {
                    errorMessage = info.outputData.getString(AudioScanContract.KEY_ERROR)
                        ?: "Phân tích AI không hoàn tất. Vui lòng thử lại."
                    scanBusy = false
                    scanPrefs.edit().remove(AudioScanContract.KEY_WORK_ID).apply()
                    scanWorkId = null
                    report(errorMessage)
                    return@LaunchedEffect
                }
                androidx.work.WorkInfo.State.CANCELLED -> {
                    errorMessage = "Tác vụ phân tích đã bị hủy. Bạn có thể bắt đầu quét lại."
                    scanBusy = false
                    scanPrefs.edit().remove(AudioScanContract.KEY_WORK_ID).apply()
                    scanWorkId = null
                    return@LaunchedEffect
                }
                else -> {
                    scanBusy = true
                    delay(750L)
                }
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) { }
            sourceUri = uri
            sourceName = queryAudioName(context, uri)
            scanPrefs.edit()
                .putString(AudioScanContract.KEY_SOURCE_URI, uri.toString())
                .putString(AudioScanContract.KEY_SOURCE_NAME, sourceName)
                .remove(AudioScanContract.KEY_RESULT_FILE)
                .apply()
            scanResult = null
            segments = emptyList()
            clearExportPreview()
            errorMessage = ""
            progress = 0f
            progressLabel = "Đã chọn tệp. Hãy bắt đầu quét."
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Audio Cleaner", fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Tự nhận diện bài hát trong bản ghi, giữ nhạc nền và nhạc hiệu.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(22.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(48.dp).background(
                        MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                        RoundedCornerShape(15.dp)
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(27.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("AI phân tích ngay trên thiết bị", fontWeight = FontWeight.Bold)
                    Text(
                        "Âm thanh gốc không được tải lên máy chủ. AI chạy nền với thông báo tiến trình; bạn có thể chuyển sang tab khác trong lúc chờ.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 1.dp
        ) {
            Column(
                Modifier.fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AudioFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("1. Chọn bản ghi âm", fontWeight = FontWeight.Bold)
                }
                Text(
                    "Hỗ trợ MP3, MP4 có luồng âm thanh, M4A, AAC, FLAC và WAV. MP4 chỉ lấy luồng âm thanh.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (sourceUri != null) {
                    Text(
                        sourceName,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { sourceUri?.let { onPreview(it, sourceName, 0L) } },
                            enabled = !scanBusy && !exportBusy
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Nghe bản gốc")
                        }
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("audio/*", "video/mp4")) },
                            enabled = !scanBusy && !exportBusy
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Đổi tệp")
                        }
                    }
                } else {
                    Button(
                        onClick = { filePicker.launch(arrayOf("audio/*", "video/mp4")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(7.dp))
                        Text("Chọn tệp âm thanh")
                    }
                }
            }
        }

        if (sourceUri != null) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 1.dp
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("2. Quét tìm bài hát", fontWeight = FontWeight.Bold)
                    Text(
                        "AI tìm các đoạn có đặc trưng bài hát/giọng hát; các đoạn được nhận diện là nhạc nền, nhạc hiệu hoặc jingle sẽ được ưu tiên giữ lại.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            val uri = sourceUri ?: return@Button
                            val request = OneTimeWorkRequestBuilder<AudioScanWorker>()
                                .setInputData(
                                    workDataOf(
                                        AudioScanContract.KEY_SOURCE_URI to uri.toString(),
                                        AudioScanContract.KEY_SOURCE_NAME to sourceName
                                    )
                                )
                                .build()
                            scanPrefs.edit()
                                .putString(AudioScanContract.KEY_WORK_ID, request.id.toString())
                                .remove(AudioScanContract.KEY_RESULT_FILE)
                                .apply()
                            scanWorkId = request.id.toString()
                            scanBusy = true
                            exportResult = null
                            errorMessage = ""
                            progress = 0f
                            progressLabel = "Đang chuẩn bị mô hình AI…"
                            WorkManager.getInstance(context).enqueueUniqueWork(
                                AudioScanContract.uniqueWorkName(uri.toString()),
                                ExistingWorkPolicy.REPLACE,
                                request
                            )
                        },
                        enabled = !scanBusy && !exportBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (scanBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Đang quét…")
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null)
                            Spacer(Modifier.width(7.dp))
                            Text(if (scanResult == null) "Bắt đầu quét AI" else "Quét lại")
                        }
                    }
                    if (scanBusy || progress > 0f) {
                        LinearProgressIndicator(
                            progress = progress,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(progressLabel, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (errorMessage.isNotBlank()) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(8.dp))
                    Text(errorMessage, color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 12.sp)
                }
            }
        }

        val result = scanResult
        if (result != null) {
            val selected = segments.filter { it.enabled }
            val removedMs = selected.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
            val keptMs = (result.durationMs - removedMs).coerceAtLeast(0L)

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 1.dp
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("3. Kiểm tra timeline", fontWeight = FontWeight.Bold)
                    }
                    AudioWaveform(
                        waveform = result.waveform,
                        durationMs = result.durationMs,
                        segments = segments,
                        modifier = Modifier.fillMaxWidth().height(76.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                            Spacer(Modifier.width(5.dp))
                            Text("Giữ lại", fontSize = 10.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(Color(0xFFE05C67), CircleShape))
                            Spacer(Modifier.width(5.dp))
                            Text("Đánh dấu xóa", fontSize = 10.sp)
                        }
                    }
                    Divider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("Tổng thời lượng", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatAudioTime(result.durationMs), fontWeight = FontWeight.Bold)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Dự kiến giữ lại", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatAudioTime(keptMs), fontWeight = FontWeight.Bold, color = Color(0xFF16845E))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Số đoạn sẽ xóa: ${selected.size}", fontSize = 11.sp)
                        Text("Tổng xóa: ${formatAudioTime(removedMs)}", fontSize = 11.sp, color = Color(0xFFE05C67))
                    }
                }
            }

            Text(
                "Nguồn: ${result.sourceName} (${result.sourceMimeType}) · ${result.framesAnalyzed} cửa sổ · ${result.candidateFrames} cửa sổ nghi là bài hát · ${result.highConfidenceFrames} cửa sổ tin cậy cao · Song ${(result.maxSongScore * 100).toInt()}% · Singing ${(result.maxSingingScore * 100).toInt()}% · Vocal music ${(result.maxVocalMusicScore * 100).toInt()}% · Music ${(result.maxMusicScore * 100).toInt()}% · Speech ${(result.maxSpeechScore * 100).toInt()}%" +
                    if (result.timestampGapCount > 0) {
                        " · Đã hiệu chỉnh ${result.timestampGapCount} khoảng timestamp (${formatAudioTime(result.timestampGapMs)})"
                    } else {
                        ""
                    },
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("4. Duyệt các đoạn nghi là bài hát", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        clearExportPreview()
                        segments = result.segments.map {
                            it.copy(enabled = it.manual || it.reason == "Bài hát")
                        }
                    },
                    enabled = segments.isNotEmpty()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Khôi phục")
                }
            }

            if (segments.isEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(14.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            if (result.candidateFrames > 0) {
                                "Có tín hiệu nghi là nhạc nhưng chưa đủ liên tục để tạo đoạn cắt. Hãy nghe kiểm tra các vùng có điểm cao."
                            } else {
                                "AI chưa tìm thấy đoạn vượt ngưỡng nhận diện bài hát. Điều này không có nghĩa chắc chắn file không có bài hát."
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Đã phân tích ${result.framesAnalyzed} cửa sổ · Song ${(result.maxSongScore * 100).toInt()}% · Singing ${(result.maxSingingScore * 100).toInt()}% · Vocal music ${(result.maxVocalMusicScore * 100).toInt()}% · Music ${(result.maxMusicScore * 100).toInt()}% · Speech ${(result.maxSpeechScore * 100).toInt()}% · Background music ${(result.maxBackgroundScore * 100).toInt()}% · Theme ${(result.maxThemeScore * 100).toInt()}% · Jingle ${(result.maxJingleScore * 100).toInt()}%",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (result.timestampGapCount > 0 || result.timestampResetCount > 0) {
                            Text(
                                "Đã hiệu chỉnh ${result.timestampGapCount} khoảng gián đoạn timestamp (${formatAudioTime(result.timestampGapMs)}) và ${result.timestampResetCount} lần đặt lại timestamp.",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            } else {
                segments.forEachIndexed { index, segment ->
                    AudioCutSegmentCard(
                        index = index,
                        segment = segment,
                        onToggle = { checked ->
                            clearExportPreview()
                            segments = segments.map { if (it.id == segment.id) it.copy(enabled = checked) else it }
                        },
                        onAdjustStart = { delta ->
                            clearExportPreview()
                            segments = segments.map {
                                if (it.id == segment.id) {
                                    it.copy(startMs = (it.startMs + delta).coerceIn(0L, it.endMs - 1000L))
                                } else it
                            }
                        },
                        onAdjustEnd = { delta ->
                            clearExportPreview()
                            segments = segments.map {
                                if (it.id == segment.id) {
                                    it.copy(endMs = (it.endMs + delta).coerceIn(it.startMs + 1000L, result.durationMs))
                                } else it
                            }
                        },
                        onPreview = {
                            sourceUri?.let { onPreview(it, sourceName, segment.startMs) }
                        }
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    manualStart = "00:00"
                    manualEnd = "00:15"
                    showManualDialog = true
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !exportBusy
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Thêm đoạn cần cắt thủ công")
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 1.dp
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("5. Nghe thử và lưu bản đã chỉnh sửa", fontWeight = FontWeight.Bold)
                    Text(
                        "Tạo một bản MP3 tạm để nghe toàn bộ trước. File gốc không bị thay đổi; bạn quyết định lưu bản gốc, bản đã sửa hoặc cả hai.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            val uri = sourceUri ?: return@Button
                            val snapshot = segments.toList()
                            clearExportPreview()
                            exportBusy = true
                            errorMessage = ""
                            progress = 0f
                            progressLabel = "Đang chuẩn bị tạo bản nghe thử…"
                            scope.launch {
                                try {
                                    val preview = AudioCleanerEngine.export(
                                        context = context,
                                        sourceUri = uri,
                                        sourceName = sourceName,
                                        durationMs = result.durationMs,
                                        allSegments = snapshot
                                    ) { value, label ->
                                        progress = value.coerceIn(0f, 1f)
                                        progressLabel = label
                                    }
                                    exportResult = preview
                                    progress = 1f
                                    progressLabel = "Đã tạo bản nghe thử. Chưa lưu file."
                                    report("Đã tạo bản nghe thử toàn bộ. Hãy nghe kiểm tra rồi chọn bản cần lưu.")
                                } catch (exception: Exception) {
                                    errorMessage = exception.message ?: "Không thể tạo bản nghe thử."
                                    report(errorMessage)
                                } finally {
                                    exportBusy = false
                                }
                            }
                        },
                        enabled = !exportBusy && !saveBusy && !scanBusy && selected.isNotEmpty() && keptMs > 0L,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (exportBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Đang xử lý…")
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(7.dp))
                            Text("Tạo bản nghe thử toàn bộ")
                        }
                    }
                    if (exportBusy) {
                        LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                        Text(progressLabel, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    exportResult?.let { preview ->
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .55f),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(13.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF16845E))
                                    Spacer(Modifier.width(7.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Bản nghe thử đã sẵn sàng", fontWeight = FontWeight.Bold)
                                        Text(
                                            preview.fileName,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Text(
                                    "Đã loại bỏ " + formatAudioTime(preview.removedMs) +
                                        " · nén gap " + formatAudioTime(preview.timestampGapMs) +
                                        " · còn " + formatAudioTime(preview.keptMs) +
                                        " · MP3 CBR " + preview.bitrateKbps + " kbps",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedButton(
                                    onClick = {
                                        onPreview(preview.sourceUri, "Bản gốc · " + preview.sourceName, 0L)
                                    },
                                    enabled = !saveBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Nghe toàn bộ bản gốc")
                                }
                                Button(
                                    onClick = {
                                        onPreview(
                                            Uri.fromFile(preview.previewFile),
                                            "Bản đã chỉnh sửa · " + preview.fileName,
                                            0L
                                        )
                                    },
                                    enabled = !saveBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Nghe thử toàn bộ bản đã chỉnh sửa")
                                }
                                OutlinedButton(
                                    onClick = { showSaveDialog = true },
                                    enabled = !saveBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.SaveAlt, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Chọn lưu bản gốc, bản sửa hoặc cả hai")
                                }
                                if (saveBusy) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Đang lưu vào Kho tệp…", fontSize = 11.sp)
                                    }
                                }
                                if (saveMessage.isNotBlank()) {
                                    Text(
                                        saveMessage,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Text(
            "Lưu ý: AI đề xuất đoạn cần cắt, không tự động xóa ngay. Hãy nghe thử và kiểm tra timeline trước khi xuất.",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (showManualDialog && scanResult != null) {
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Thêm đoạn cắt thủ công") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Nhập mốc theo định dạng phút:giây (mm:ss).", fontSize = 12.sp)
                    OutlinedTextField(
                        value = manualStart,
                        onValueChange = { manualStart = it },
                        label = { Text("Bắt đầu") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = manualEnd,
                        onValueChange = { manualEnd = it },
                        label = { Text("Kết thúc") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val start = parseAudioTime(manualStart)
                    val end = parseAudioTime(manualEnd)
                    val duration = scanResult?.durationMs ?: 0L
                    if (start == null || end == null || start < 0L || end <= start || end > duration) {
                        errorMessage = "Mốc thời gian không hợp lệ hoặc vượt quá thời lượng tệp."
                    } else {
                        clearExportPreview()
                        segments = (segments + AudioCutSegment(
                            startMs = start,
                            endMs = end,
                            confidence = 100,
                            reason = "Đoạn cắt thủ công",
                            manual = true
                        )).sortedBy { it.startMs }
                        errorMessage = ""
                        showManualDialog = false
                    }
                }) { Text("Thêm đoạn") }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Hủy") }
            }
        )
    }
}

    if (showSaveDialog && exportResult != null) {
        val preview = exportResult ?: return
        AlertDialog(
            onDismissRequest = { if (!saveBusy) showSaveDialog = false },
            title = { Text("Bạn muốn lưu bản nào?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Chọn lưu cả hai file hoặc chỉ một file. File gốc luôn được giữ nguyên.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = saveChoice == AudioSaveChoice.BOTH,
                            onClick = { saveChoice = AudioSaveChoice.BOTH }
                        )
                        Column(Modifier.weight(1f)) {
                            Text("Lưu cả hai bản", fontWeight = FontWeight.SemiBold)
                            Text("Bản gốc + bản đã chỉnh sửa", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = saveChoice == AudioSaveChoice.EDITED_ONLY,
                            onClick = { saveChoice = AudioSaveChoice.EDITED_ONLY }
                        )
                        Column(Modifier.weight(1f)) {
                            Text("Chỉ lưu bản đã chỉnh sửa", fontWeight = FontWeight.SemiBold)
                            Text("MP3 đã loại bỏ các đoạn bạn chọn", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = saveChoice == AudioSaveChoice.ORIGINAL_ONLY,
                            onClick = { saveChoice = AudioSaveChoice.ORIGINAL_ONLY }
                        )
                        Column(Modifier.weight(1f)) {
                            Text("Chỉ lưu bản gốc", fontWeight = FontWeight.SemiBold)
                            Text("Sao chép nguyên file, không chỉnh sửa", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saveBusy,
                    onClick = {
                        saveBusy = true
                        scope.launch {
                            try {
                                val summary = withContext(Dispatchers.IO) {
                                    AudioCleanerEngine.saveExport(context, preview, saveChoice)
                                }
                                val message = buildString {
                                    if (summary.savedFiles.isNotEmpty()) {
                                        append("Đã lưu vào Kho tệp: ")
                                        append(summary.savedFiles.joinToString(", "))
                                        append(".")
                                    }
                                    if (summary.failures.isNotEmpty()) {
                                        if (isNotEmpty()) append(" ")
                                        append("Có lỗi: ")
                                        append(summary.failures.joinToString("; "))
                                    }
                                    if (isEmpty()) append("Không lưu được file nào.")
                                }
                                saveMessage = message
                                report(message)
                            } catch (exception: Exception) {
                                val message = "Lưu file thất bại: " +
                                    (exception.message ?: "Lỗi không xác định.")
                                saveMessage = message
                                report(message)
                            } finally {
                                saveBusy = false
                                showSaveDialog = false
                            }
                        }
                    }
                ) {
                    Text(if (saveBusy) "Đang lưu…" else "Lưu vào Kho tệp")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !saveBusy,
                    onClick = { showSaveDialog = false }
                ) { Text("Để sau") }
            }
        )
    }


@Composable
private fun AudioCutSegmentCard(
    index: Int,
    segment: AudioCutSegment,
    onToggle: (Boolean) -> Unit,
    onAdjustStart: (Long) -> Unit,
    onAdjustEnd: (Long) -> Unit,
    onPreview: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(17.dp),
        tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = segment.enabled, onCheckedChange = onToggle)
                Column(Modifier.weight(1f)) {
                    Text(
                        "Đoạn ${(index + 1).toString().padStart(2, '0')} · ${segment.reason}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        if (segment.manual) "Thêm thủ công" else "Điểm tín hiệu AI · ${segment.confidence}/100 (không phải xác suất)",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onPreview) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Nghe đoạn này", tint = MaterialTheme.colorScheme.primary)
                }
            }
            Divider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Bắt đầu", fontSize = 10.sp, modifier = Modifier.width(55.dp))
                IconButton(onClick = { onAdjustStart(-500L) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Remove, contentDescription = "Lùi mốc bắt đầu 0,5 giây")
                }
                Text(formatAudioTime(segment.startMs), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { onAdjustStart(500L) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "Tiến mốc bắt đầu 0,5 giây")
                }
                Spacer(Modifier.weight(1f))
                Text("Kết thúc", fontSize = 10.sp, modifier = Modifier.width(52.dp))
                IconButton(onClick = { onAdjustEnd(-500L) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Remove, contentDescription = "Lùi mốc kết thúc 0,5 giây")
                }
                Text(formatAudioTime(segment.endMs), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { onAdjustEnd(500L) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "Tiến mốc kết thúc 0,5 giây")
                }
            }
            if (!segment.enabled) {
                Text("Đoạn này sẽ được giữ lại khi xuất.", fontSize = 10.sp, color = Color(0xFF16845E))
            }
        }
    }
}

@Composable
private fun AudioWaveform(
    waveform: List<Float>,
    durationMs: Long,
    segments: List<AudioCutSegment>,
    modifier: Modifier = Modifier
) {
    val background = MaterialTheme.colorScheme.surfaceVariant
    val keepColor = MaterialTheme.colorScheme.primary
    Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(background)) {
        if (waveform.isEmpty() || size.width <= 0f) return@Canvas
        val count = min(waveform.size, size.width.toInt().coerceAtLeast(240))
        val stride = waveform.size.toFloat() / count.toFloat()
        val barStep = size.width / count.toFloat()
        for (index in 0 until count) {
            val from = (index * stride).toInt().coerceIn(0, waveform.lastIndex)
            val toExclusive = ((index + 1) * stride).toInt().coerceAtLeast(from + 1).coerceAtMost(waveform.size)
            var peak = 0f
            for (sampleIndex in from until toExclusive) {
                peak = max(peak, waveform[sampleIndex])
            }
            val amplitude = peak.coerceIn(0f, 1f)
            val timeMs = (index.toLong() * durationMs / count).coerceAtMost(durationMs)
            val marked = segments.any { it.enabled && timeMs in it.startMs..it.endMs }
            val color = if (marked) Color(0xFFE05C67) else keepColor
            val halfHeight = (amplitude * size.height * .44f).coerceAtLeast(0.75f)
            val x = (index + .5f) * barStep
            drawLine(
                color = color,
                start = Offset(x, size.height / 2f - halfHeight),
                end = Offset(x, size.height / 2f + halfHeight),
                strokeWidth = max(1f, barStep * .58f),
                cap = StrokeCap.Round
            )
        }
    }
}

internal object AudioCleanerEngine {
    private const val MODEL_URL =
        "https://huggingface.co/litert-community/MediaPipe-AudioClassifier-YAMNet/resolve/main/yamnet.tflite"
    private const val MODEL_SHA256 =
        "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"
    private const val MODEL_RATE = 16_000
    private const val MODEL_WINDOW = 15_600
    private const val SONG_INDEX = 261
    private const val SINGING_INDEX = 24
    private const val MUSIC_INDEX = 132
    private const val BACKGROUND_MUSIC_INDEX = 262
    private const val THEME_MUSIC_INDEX = 263
    private const val JINGLE_INDEX = 264

    suspend fun scan(
        context: Context,
        uri: Uri,
        sourceName: String = "",
        onProgress: (Float, String) -> Unit
    ): AudioScanResult = withContext(Dispatchers.IO) {
        val model = ensureModel(context) { value ->
            postProgress(onProgress, value * .12f, "Đang tải mô hình AI…")
        }
        val interpreter = Interpreter(
            model,
            Interpreter.Options()
                .setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                .setUseXNNPACK(true)
        )
        try {
            val scanner = YamnetStreamScanner(interpreter)
            var resampler: StreamingMonoResampler? = null
            postProgress(onProgress, .12f, "Đang đọc và phân tích âm thanh…")
            val info = AudioPcmDecoder.decode(context, uri, { samples, sampleRate, channels, chunkPtsUs ->
                if (resampler == null || resampler?.sourceRate != sampleRate) {
                    resampler = StreamingMonoResampler(sampleRate) { sample, timeUs ->
                        scanner.accept(sample, timeUs)
                    }
                }
                val activeResampler = resampler ?: return@decode
                val safeChannels = channels.coerceAtLeast(1)
                val frameCount = samples.size / safeChannels
                for (frame in 0 until frameCount) {
                    var sum = 0f
                    for (channel in 0 until safeChannels) {
                        sum += samples[frame * safeChannels + channel].toFloat() / 32768f
                    }
                    val sampleTimeUs = chunkPtsUs + frame.toLong() * 1_000_000L / sampleRate
                    activeResampler.accept(sum / safeChannels, sampleTimeUs)
                }
            }) { value ->
                postProgress(
                    onProgress,
                    .12f + value.coerceIn(0f, 1f) * .84f,
                    "AI đang quét: ${(value * 100).toInt().coerceIn(0, 100)}%"
                )
            }
            val duration = info.durationMs.takeIf { it > 0L }
                ?: scanner.timelineDurationUs / 1000L
            scanner.finish(duration * 1000L)
            val frames = scanner.frames
            val decisions = frames.map(SongFrameClassifier::classify)
            val segments = makeSongSegments(frames, duration)
            postProgress(onProgress, 1f, "Hoàn tất phân tích.")
            AudioScanResult(
                durationMs = duration,
                waveform = scanner.waveform,
                segments = segments,
                sampleRate = info.sampleRate,
                channels = info.channels,
                framesAnalyzed = frames.size,
                candidateFrames = decisions.count { it.candidate },
                maxSongScore = frames.maxOfOrNull { it.song } ?: 0f,
                maxSingingScore = frames.maxOfOrNull { it.singing } ?: 0f,
                maxMusicScore = frames.maxOfOrNull { it.music } ?: 0f,
                maxBackgroundScore = frames.maxOfOrNull { it.background } ?: 0f,
                maxSpeechScore = frames.maxOfOrNull { it.speech } ?: 0f,
                maxThemeScore = frames.maxOfOrNull { it.theme } ?: 0f,
                maxJingleScore = frames.maxOfOrNull { it.jingle } ?: 0f,
                maxVocalMusicScore = frames.maxOfOrNull { it.vocalMusic } ?: 0f,
                maxAcapellaScore = frames.maxOfOrNull { it.acapella } ?: 0f,
                highConfidenceFrames = decisions.count { it.highConfidence },
                vocalCandidateFrames = decisions.count { it.vocal },
                instrumentalCandidateFrames = decisions.count { it.instrumental },
                protectedFrames = decisions.count { it.isProtected },
                sourceUri = uri.toString(),
                sourceName = sourceName,
                sourceMimeType = info.mimeType,
                timestampGapCount = info.timestampGapCount,
                timestampGapMs = info.timestampGapMs,
                timestampResetCount = info.timestampResetCount
            )
        } finally {
            interpreter.close()
        }
    }

    suspend fun export(
        context: Context,
        sourceUri: Uri,
        sourceName: String,
        durationMs: Long,
        allSegments: List<AudioCutSegment>,
        onProgress: (Float, String) -> Unit
    ): AudioExportResult = withContext(Dispatchers.IO) {
        val selected = allSegments.filter { it.enabled }.sortedBy { it.startMs }
        require(selected.isNotEmpty()) { "Chưa chọn đoạn nào để loại bỏ." }
        val mergedRemoved = mergeIntervals(selected.map {
            it.startMs.coerceAtLeast(0L) to it.endMs.coerceAtMost(durationMs)
        }.filter { it.second > it.first })
        val keepIntervals = mutableListOf<Pair<Long, Long>>()
        var cursor = 0L
        mergedRemoved.forEach { (start, end) ->
            if (start > cursor) keepIntervals += cursor to start
            cursor = max(cursor, end)
        }
        if (cursor < durationMs) keepIntervals += cursor to durationMs
        val timelineKeptMs = keepIntervals.sumOf { it.second - it.first }
        require(timelineKeptMs >= 1_000L) { "Không còn đủ nội dung để xuất sau khi cắt." }

        val info = AudioPcmDecoder.inspect(context, sourceUri)
        require(info.channels in 1..2) {
            "Bản ghi nhiều hơn 2 kênh chưa được hỗ trợ xuất MP3. Hãy dùng bản mono hoặc stereo."
        }
        val targetRate = Mp3OutputConfig.sampleRateFor(info.sampleRate)
        val targetChannels = info.channels
        val targetBitrate = Mp3OutputConfig.bitrateFor(targetRate)
        val fileId = UUID.randomUUID().toString()
        val tempFile = File(context.cacheDir, "vov-cleaned-$fileId.mp3")
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val baseName = safeBaseName(sourceName)
        val outputName = "$baseName-cleaned-$timestamp.mp3"

        var encoder: Mp3EncoderWriter? = null
        try {
            val activeEncoder = Mp3EncoderWriter(
                outputFile = tempFile,
                sampleRate = targetRate,
                channels = targetChannels,
                bitrateKbps = targetBitrate
            )
            encoder = activeEncoder
            val sink = PcmByteSink(activeEncoder, targetChannels)
            val resampler = InterleavedResampler(info.sampleRate, targetRate, targetChannels) { frame ->
                sink.append(frame)
            }
            var activeInterval = -1
            var lastDecodedEndUs: Long? = null
            var compactedGapUs = 0L
            val fadeMs = 12L
            val channelFrame = FloatArray(targetChannels)

            AudioPcmDecoder.decode(context, sourceUri, { samples, sampleRate, channels, chunkPtsUs ->
                require(sampleRate == info.sampleRate && channels == info.channels) {
                    "Định dạng âm thanh thay đổi trong quá trình giải mã."
                }
                val frames = samples.size / channels
                val previousEndUs = lastDecodedEndUs
                if (previousEndUs != null && chunkPtsUs - previousEndUs > 250_000L) {
                    // A PTS gap is missing time, not silence to be re-created in the output.
                    // Count only the part that falls inside kept intervals, then restart interpolation.
                    compactedGapUs += AudioTimelineCompactor.overlapDurationUs(
                        previousEndUs,
                        chunkPtsUs,
                        keepIntervals
                    )
                    resampler.reset()
                }

                for (frameIndex in 0 until frames) {
                    val timeUs = chunkPtsUs + frameIndex.toLong() * 1_000_000L / sampleRate
                    val timeMs = timeUs / 1000L
                    while (
                        activeInterval < keepIntervals.lastIndex &&
                        timeMs >= (keepIntervals.getOrNull(activeInterval + 1)?.first ?: Long.MAX_VALUE)
                    ) {
                        activeInterval++
                        resampler.reset()
                    }
                    val interval = keepIntervals.getOrNull(activeInterval)
                    if (interval != null && timeMs >= interval.first && timeMs < interval.second) {
                        val fromStart = timeMs - interval.first
                        val toEnd = interval.second - timeMs
                        val gain = min(
                            1f,
                            min(fromStart.toFloat() / fadeMs.toFloat(), toEnd.toFloat() / fadeMs.toFloat())
                        ).coerceIn(0f, 1f)
                        for (channel in 0 until targetChannels) {
                            channelFrame[channel] =
                                (samples[frameIndex * channels + channel].toFloat() / 32768f) * gain
                        }
                        resampler.accept(channelFrame)
                    }
                }
                lastDecodedEndUs = chunkPtsUs + frames.toLong() * 1_000_000L / sampleRate
                sink.flushIfNeeded()
            }) { value ->
                postProgress(onProgress, value.coerceIn(0f, 1f), "Đang ghép và mã hóa MP3…")
            }

            sink.flush()
            activeEncoder.finish()
            activeEncoder.close()
            encoder = null

            require(tempFile.exists() && tempFile.length() > 128L) {
                "Bộ mã hóa không tạo được tệp MP3 hợp lệ."
            }
            FileInputStream(tempFile).use { input ->
                val signature = ByteArray(3)
                val read = input.read(signature)
                val hasId3Header = read == 3 && String(signature, Charsets.US_ASCII) == "ID3"
                val hasMpegFrameSync = read >= 2 &&
                    (signature[0].toInt() and 0xff) == 0xff &&
                    (signature[1].toInt() and 0xe0) == 0xe0
                require(hasId3Header || hasMpegFrameSync) {
                    "Tệp đầu ra không có header MP3 hợp lệ."
                }
            }

            val removedMs = mergedRemoved.sumOf { it.second - it.first }
            val actualKeptMs = sink.durationMs(targetRate)
            val compactedGapMs = compactedGapUs / 1_000L
            val reportText = buildString {
                appendLine("VOV GIAO THÔNG+ — BÁO CÁO AUDIO CLEANER")
                appendLine("Tệp gốc: $sourceName")
                appendLine("Tệp xuất: $outputName")
                appendLine("Thời lượng nguồn theo timeline: ${formatAudioTime(durationMs)}")
                appendLine("Thời lượng các khoảng đã cắt: ${formatAudioTime(removedMs)}")
                appendLine("Timestamp gap đã nén trong vùng giữ: ${formatAudioTime(compactedGapMs)}")
                appendLine("Thời lượng PCM còn lại: ${formatAudioTime(actualKeptMs)}")
                appendLine("Định dạng: MP3 CBR $targetBitrate kbps")
                appendLine("Tần số lấy mẫu: $targetRate Hz")
                appendLine("Số kênh: $targetChannels")
                appendLine("Mô hình nhận diện: YAMNet (xử lý trên thiết bị)")
                appendLine()
                appendLine("CÁC ĐOẠN ĐÃ LOẠI BỎ")
                mergedRemoved.forEachIndexed { index, pair ->
                    appendLine("${index + 1}. ${formatAudioTime(pair.first)} – ${formatAudioTime(pair.second)}")
                }
                appendLine()
                appendLine("File gốc không bị thay đổi. Hãy nghe kiểm tra bản xuất trước khi sử dụng.")
            }
            val sourceMimeType = context.contentResolver.getType(sourceUri)
                ?: info.mimeType.ifBlank { "application/octet-stream" }
            postProgress(onProgress, 1f, "Đã tạo bản nghe thử MP3 CBR $targetBitrate kbps.")
            AudioExportResult(
                previewFile = tempFile,
                sourceUri = sourceUri,
                sourceName = sourceName,
                sourceMimeType = sourceMimeType,
                fileName = outputName,
                reportText = reportText,
                removedMs = removedMs,
                keptMs = actualKeptMs,
                timestampGapMs = compactedGapMs,
                bitrateKbps = targetBitrate
            )
        } catch (exception: Exception) {
            encoder?.close()
            tempFile.delete()
            throw exception
        }
    }


    suspend fun saveExport(
        context: Context,
        result: AudioExportResult,
        choice: AudioSaveChoice
    ): AudioSaveSummary = withContext(Dispatchers.IO) {
        val saved = mutableListOf<String>()
        val failures = mutableListOf<String>()

        if (choice == AudioSaveChoice.BOTH || choice == AudioSaveChoice.ORIGINAL_ONLY) {
            val originalName = originalOutputName(result.sourceName)
            runCatching {
                val mime = context.contentResolver.getType(result.sourceUri)
                    ?: result.sourceMimeType.ifBlank { "application/octet-stream" }
                publishUri(
                    context = context,
                    sourceUri = result.sourceUri,
                    name = originalName,
                    mime = mime,
                    folder = "Audio Originals"
                )
            }.onSuccess {
                saved += originalName
            }.onFailure {
                failures += "Bản gốc: " + (it.message ?: "không thể sao chép.")
            }
        }

        if (choice == AudioSaveChoice.BOTH || choice == AudioSaveChoice.EDITED_ONLY) {
            runCatching {
                publishFile(context, result.previewFile, result.fileName, "audio/mpeg", "Audio Cleaned")
            }.onSuccess {
                saved += result.fileName
                val reportName = result.fileName.substringBeforeLast('.') + "-report.txt"
                runCatching {
                    publishText(context, reportName, result.reportText, "Audio Cleaned")
                }.onFailure {
                    failures += "Báo cáo: " + (it.message ?: "không thể lưu báo cáo.")
                }
            }.onFailure {
                failures += "Bản đã chỉnh sửa: " + (it.message ?: "không thể lưu MP3.")
            }
        }

        AudioSaveSummary(saved, failures)
    }

    private fun originalOutputName(sourceName: String): String {
        val extension = sourceName.substringAfterLast('.', "")
            .takeIf { it.isNotBlank() && it.length <= 8 && it.all { ch -> ch.isLetterOrDigit() } }
            ?.let { ".$it" }.orEmpty()
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return safeBaseName(sourceName) + "-original-" + timestamp + extension
    }

    private fun ensureModel(context: Context, onProgress: (Float) -> Unit): File {
        val directory = File(context.filesDir, "audio-models")
        if (!directory.exists()) directory.mkdirs()
        val model = File(directory, "yamnet.tflite")
        if (model.exists() && sha256(model) == MODEL_SHA256) return model
        val partial = File(directory, "yamnet.tflite.part")
        val request = Request.Builder().url(MODEL_URL).get().build()
        val client = OkHttpClient.Builder().followRedirects(true).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Không tải được mô hình AI (HTTP ${response.code}).")
            val body = response.body ?: error("Máy chủ không trả về mô hình AI.")
            val total = body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (total > 0L) onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                    }
                    output.flush()
                }
            }
        }
        require(sha256(partial) == MODEL_SHA256) {
            partial.delete()
            "Mô hình AI tải về không đúng checksum. Hãy thử lại khi có mạng ổn định."
        }
        if (model.exists()) model.delete()
        check(partial.renameTo(model)) { "Không thể lưu mô hình AI vào bộ nhớ ứng dụng." }
        return model
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun makeSongSegments(
        frames: List<AudioFrameScores>,
        durationMs: Long
    ): List<AudioCutSegment> = SongSegmentDetector.detect(frames, durationMs)

    private fun mergeIntervals(intervals: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals.sortedBy { it.first }
        val result = mutableListOf<Pair<Long, Long>>()
        var start = sorted.first().first
        var end = sorted.first().second
        for (interval in sorted.drop(1)) {
            if (interval.first <= end) end = max(end, interval.second)
            else {
                result += start to end
                start = interval.first
                end = interval.second
            }
        }
        result += start to end
        return result
    }

    private fun publishFile(
        context: Context,
        source: File,
        name: String,
        mime: String,
        folder: String = "Audio Cleaned"
    ): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/VOV Giao Thong+/" + folder
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val destination = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Không thể tạo tệp trong thư mục Download.")
            try {
                context.contentResolver.openOutputStream(destination, "w")?.use { output ->
                    FileInputStream(source).use { input -> input.copyTo(output) }
                } ?: error("Không thể ghi tệp đầu ra.")
                context.contentResolver.update(
                    destination,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
                return destination
            } catch (exception: Exception) {
                context.contentResolver.delete(destination, null, null)
                throw exception
            }
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val directory = File(base, "VOV Giao Thong+/" + folder)
        if (!directory.exists() && !directory.mkdirs()) error("Không thể tạo thư mục lưu file.")
        val destination = File(directory, name)
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output -> input.copyTo(output) }
        }
        return Uri.fromFile(destination)
    }

    private fun publishUri(
        context: Context,
        sourceUri: Uri,
        name: String,
        mime: String,
        folder: String
    ): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/VOV Giao Thong+/" + folder
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val destination = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Không thể tạo bản sao của file gốc.")
            try {
                val input = context.contentResolver.openInputStream(sourceUri)
                    ?: error("Không còn quyền đọc file gốc. Hãy chọn lại file nguồn.")
                input.use { source ->
                    context.contentResolver.openOutputStream(destination, "w")?.use { output ->
                        source.copyTo(output)
                    } ?: error("Không thể ghi bản sao của file gốc.")
                }
                context.contentResolver.update(
                    destination,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
                return destination
            } catch (exception: Exception) {
                context.contentResolver.delete(destination, null, null)
                throw exception
            }
        }

        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val directory = File(base, "VOV Giao Thong+/" + folder)
        if (!directory.exists() && !directory.mkdirs()) error("Không thể tạo thư mục lưu bản gốc.")
        val destination = File(directory, name)
        try {
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: error("Không còn quyền đọc file gốc. Hãy chọn lại file nguồn.")
            input.use { source ->
                FileOutputStream(destination).use { output -> source.copyTo(output) }
            }
            return Uri.fromFile(destination)
        } catch (exception: Exception) {
            destination.delete()
            throw exception
        }
    }

    private fun publishText(
        context: Context,
        name: String,
        content: String,
        folder: String = "Audio Cleaned"
    ): Uri? {
        val temp = File(context.cacheDir, "clean-report-${UUID.randomUUID()}.txt")
        temp.writeText(content, Charsets.UTF_8)
        return try {
            publishFile(context, temp, name, "text/plain", folder)
        } finally {
            temp.delete()
        }
    }

    private fun safeBaseName(name: String): String {
        val base = name.substringBeforeLast('.', name).trim()
            .map { if (it.isLetterOrDigit() || it in " -_().") it else '_' }
            .joinToString("")
            .trim()
            .take(72)
        return base.ifBlank { "VOV-recording" }
    }

    private fun postProgress(callback: (Float, String) -> Unit, value: Float, label: String) {
        Handler(Looper.getMainLooper()).post { callback(value, label) }
    }
}

private class YamnetStreamScanner(private val interpreter: Interpreter) {
    private val window = FloatArray(15_600)
    private val output = arrayOf(FloatArray(521))
    private val hopSize = 10_240 // 0.64s hop; fewer model invocations while retaining overlap
    private var count = 0
    private var newSamplesSinceInference = 0
    private var windowStartUs = 0L
    private var lastSampleTimeUs: Long? = null
    var samplesProcessed = 0L
        private set
    var timelineDurationUs = 0L
        private set
    val frames = mutableListOf<AudioFrameScores>()
    private val waveformBins = mutableListOf<Float>()
    private var waveformBinIndex = -1L
    private var rmsSum = 0.0
    private var rmsCount = 0

    fun accept(sample: Float, timeUs: Long) {
        val previousTimeUs = lastSampleTimeUs
        if (previousTimeUs != null) {
            val deltaUs = timeUs - previousTimeUs
            if (deltaUs > 250_000L) {
                count = 0
                newSamplesSinceInference = 0
                windowStartUs = timeUs
            } else if (deltaUs <= 0L) {
                return
            }
        }
        if (count == 0) windowStartUs = timeUs

        appendWaveformSample(sample, timeUs)
        window[count++] = sample.coerceIn(-1f, 1f)
        samplesProcessed++
        newSamplesSinceInference++
        timelineDurationUs = max(timelineDurationUs, timeUs + 1_000_000L / 16_000L)
        lastSampleTimeUs = timeUs

        if (count == window.size) {
            inferWindow(windowStartUs, windowStartUs + 975_000L)
            System.arraycopy(window, hopSize, window, 0, window.size - hopSize)
            count = window.size - hopSize
            windowStartUs += hopSize.toLong() * 1_000_000L / 16_000L
            newSamplesSinceInference = 0
        }
    }

    fun finish(durationUs: Long) {
        if (count >= window.size / 2 && newSamplesSinceInference >= hopSize / 2) {
            val actualEndUs = (lastSampleTimeUs ?: windowStartUs) + 1_000_000L / 16_000L
            for (index in count until window.size) window[index] = 0f
            inferWindow(windowStartUs, min(windowStartUs + 975_000L, actualEndUs))
        }
        if (rmsCount > 0) flushWaveformBin()
        val targetBins = ((durationUs.coerceAtLeast(0L) + 499_999L) / 500_000L).toInt()
        while (waveformBins.size < targetBins) waveformBins += 0f
    }

    val waveform: List<Float>
        get() = waveformBins.toList()

    private fun inferWindow(startUs: Long, actualEndUs: Long) {
        interpreter.run(window, output)
        val scores = output[0]
        val endUs = min(startUs + 975_000L, actualEndUs)
        if (endUs <= startUs) return
        frames += AudioFrameScores(
            startMs = startUs / 1000L,
            endMs = endUs / 1000L,
            song = scores[261],
            singing = scores[24],
            music = scores[132],
            background = scores[262],
            theme = scores[263],
            jingle = scores[264],
            speech = scores[0],
            vocalMusic = scores[249],
            acapella = scores[250]
        )
    }

    private fun appendWaveformSample(sample: Float, timeUs: Long) {
        val bin = timeUs / 500_000L
        if (waveformBinIndex < 0L) {
            waveformBinIndex = bin
        } else if (bin > waveformBinIndex) {
            if (rmsCount > 0) flushWaveformBin()
            while (waveformBinIndex + 1L < bin) {
                waveformBins += 0f
                waveformBinIndex++
            }
            waveformBinIndex = bin
        }
        rmsSum += sample.toDouble() * sample.toDouble()
        rmsCount++
    }

    private fun flushWaveformBin() {
        waveformBins += sqrt(rmsSum / rmsCount.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
        rmsSum = 0.0
        rmsCount = 0
    }
}

private class StreamingMonoResampler(
    val sourceRate: Int,
    private val onSample: (Float, Long) -> Unit
) {
    private var previous = 0f
    private var previousTimeUs = 0L
    private var hasPrevious = false
    private var phase = 0.0
    private val ratio = 16_000.0 / sourceRate.toDouble()

    fun reset() {
        hasPrevious = false
        phase = 0.0
    }

    fun accept(sample: Float, timeUs: Long) {
        if (!hasPrevious) {
            previous = sample
            previousTimeUs = timeUs
            hasPrevious = true
            onSample(sample, timeUs)
            return
        }

        val deltaUs = timeUs - previousTimeUs
        val expectedDeltaUs = 1_000_000.0 / sourceRate.toDouble()
        if (deltaUs <= 0L || deltaUs > expectedDeltaUs * 2.5) {
            reset()
            previous = sample
            previousTimeUs = timeUs
            hasPrevious = true
            onSample(sample, timeUs)
            return
        }

        phase += ratio
        while (phase >= 1.0) {
            val fraction = (1.0 - (phase - 1.0) / ratio).coerceIn(0.0, 1.0).toFloat()
            val interpolated = previous + (sample - previous) * fraction
            val interpolatedTimeUs = previousTimeUs + (deltaUs * fraction).toLong()
            onSample(interpolated, interpolatedTimeUs)
            phase -= 1.0
        }
        previous = sample
        previousTimeUs = timeUs
    }
}

private class InterleavedResampler(
    private val sourceRate: Int,
    private val targetRate: Int,
    private val channels: Int,
    private val onFrame: (FloatArray) -> Unit
) {
    private val previous = FloatArray(channels)
    private val output = FloatArray(channels)
    private var hasPrevious = false
    private var phase = 0.0
    private val ratio = targetRate.toDouble() / sourceRate.toDouble()

    fun reset() {
        hasPrevious = false
        phase = 0.0
    }

    fun accept(frame: FloatArray) {
        if (!hasPrevious) {
            for (channel in 0 until channels) previous[channel] = frame[channel]
            hasPrevious = true
            onFrame(previous)
            return
        }
        phase += ratio
        while (phase >= 1.0) {
            val fraction = (1.0 - (phase - 1.0) / ratio).coerceIn(0.0, 1.0).toFloat()
            for (channel in 0 until channels) {
                output[channel] = previous[channel] + (frame[channel] - previous[channel]) * fraction
            }
            onFrame(output)
            phase -= 1.0
        }
        for (channel in 0 until channels) previous[channel] = frame[channel]
    }
}

private interface PcmEncoderWriter : java.io.Closeable {
    fun write(pcm: ByteArray)
    fun finish()
}

private class PcmByteSink(
    private val encoder: PcmEncoderWriter,
    private val channels: Int
) {
    private val buffer = ByteArray(64 * 1024)
    private var size = 0
    var frameCount: Long = 0L
        private set

    fun append(frame: FloatArray) {
        for (channel in 0 until channels) {
            val sample = (frame[channel].coerceIn(-1f, 1f) * 32767f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort().toInt()
            buffer[size++] = (sample and 0xff).toByte()
            buffer[size++] = ((sample shr 8) and 0xff).toByte()
        }
        frameCount++
        if (size >= buffer.size - channels * 2) flush()
    }

    fun durationMs(sampleRate: Int): Long =
        if (sampleRate > 0) frameCount * 1_000L / sampleRate else 0L

    fun flushIfNeeded() {
        if (size >= buffer.size - channels * 2) flush()
    }

    fun flush() {
        if (size <= 0) return
        encoder.write(buffer.copyOf(size))
        size = 0
    }
}

private class Mp3EncoderWriter(
    outputFile: File,
    sampleRate: Int,
    private val channels: Int,
    bitrateKbps: Int
) : PcmEncoderWriter {
    private val lame = Lame(
        sampleRate,
        channels,
        sampleRate,
        bitrateKbps,
        if (channels == 1) Lame.LameModel.MONO else Lame.LameModel.JOINT_STEREO,
        Lame.LameQuality.GOOD
    )
    private val stream = FileOutputStream(outputFile)
    private var finished = false
    private var closed = false

    override fun write(pcm: ByteArray) {
        check(!closed && !finished) { "MP3 encoder đã đóng hoặc hoàn tất." }
        require(pcm.size % (channels * 2) == 0) { "PCM buffer không căn theo frame." }

        val sampleCount = pcm.size / 2
        if (sampleCount == 0) return
        val samples = ShortArray(sampleCount) { index ->
            val low = pcm[index * 2].toInt() and 0xff
            val high = pcm[index * 2 + 1].toInt()
            ((high shl 8) or low).toShort()
        }
        val samplesPerChannel = sampleCount / channels
        val output = ByteArray(Mp3OutputConfig.outputBufferSize(samplesPerChannel))
        val encodedBytes = if (channels == 1) {
            lame.encode(samples, samples, samplesPerChannel, output)
        } else {
            lame.encodeInterleaved(samples, samplesPerChannel, output)
        }
        check(encodedBytes >= 0) { "LAME không mã hóa được PCM (mã lỗi $encodedBytes)." }
        if (encodedBytes > 0) stream.write(output, 0, encodedBytes)
    }

    override fun finish() {
        check(!closed) { "MP3 encoder đã đóng." }
        if (finished) return
        val output = ByteArray(lame.getMp3bufferSize())
        while (true) {
            val count = lame.flush(output)
            check(count >= 0) { "LAME không thể flush MP3 (mã lỗi $count)." }
            if (count == 0) break
            stream.write(output, 0, count)
        }
        stream.flush()
        finished = true
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            lame.close()
        } finally {
            stream.close()
        }
    }
}

private object AudioPcmDecoder {
    suspend fun inspect(context: Context, uri: Uri): AudioTrackInfo = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val index = (0 until extractor.trackCount).firstOrNull { track ->
                extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Tệp không chứa luồng âm thanh.")
            val format = extractor.getTrackFormat(index)
            AudioTrackInfo(
                durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000L else 0L,
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                mimeType = format.getString(MediaFormat.KEY_MIME).orEmpty()
            )
        } finally {
            extractor.release()
        }
    }

    suspend fun decode(
        context: Context,
        uri: Uri,
        onPcm: (ShortArray, Int, Int, Long) -> Unit,
        onProgress: (Float) -> Unit
    ): AudioTrackInfo {
        val coroutine = currentCoroutineContext()
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Tệp không chứa luồng âm thanh được hỗ trợ.")
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: error("Không xác định được định dạng âm thanh.")
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            extractor.selectTrack(trackIndex)
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var firstOutputPtsUs: Long? = null
            var lastOutputEndUs: Long? = null
            var timelineOffsetUs = 0L
            var lastProgressAtUs = 0L
            var timestampGapCount = 0
            var timestampGapTotalUs = 0L
            var timestampResetCount = 0

            while (!outputEos) {
                coroutine.ensureActive()
                if (!inputEos) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: error("Không lấy được bộ đệm giải mã.")
                        inputBuffer.clear()
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inputIndex, 0, size, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000L)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = decoder.outputFormat
                        if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED,
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        if (bufferInfo.size > 0) {
                            val outputBuffer = decoder.getOutputBuffer(outputIndex)
                                ?: error("Không lấy được dữ liệu PCM đã giải mã.")
                            val data = outputBuffer.duplicate()
                            data.position(bufferInfo.offset)
                            data.limit(bufferInfo.offset + bufferInfo.size)
                            val bytes = ByteArray(bufferInfo.size)
                            data.get(bytes)
                            val pcm = toPcm16(bytes, pcmEncoding)
                            val safeChannels = channels.coerceAtLeast(1)
                            val pcmFrames = pcm.size / safeChannels
                            val chunkDurationUs = pcmFrames.toLong() * 1_000_000L / sampleRate.coerceAtLeast(1)

                            val rawPtsUs = bufferInfo.presentationTimeUs
                            val relativeCandidateUs = if (rawPtsUs >= 0L) {
                                if (firstOutputPtsUs == null) firstOutputPtsUs = rawPtsUs
                                rawPtsUs - (firstOutputPtsUs ?: rawPtsUs) + timelineOffsetUs
                            } else {
                                lastOutputEndUs ?: 0L
                            }

                            val previousEndUs = lastOutputEndUs
                            val chunkPtsUs = if (previousEndUs == null) {
                                relativeCandidateUs.coerceAtLeast(0L)
                            } else {
                                val deltaUs = relativeCandidateUs - previousEndUs
                                when {
                                    deltaUs > 250_000L -> {
                                        timestampGapCount++
                                        timestampGapTotalUs += deltaUs
                                        relativeCandidateUs
                                    }
                                    deltaUs < -250_000L -> {
                                        timestampResetCount++
                                        timelineOffsetUs += previousEndUs - relativeCandidateUs
                                        previousEndUs
                                    }
                                    deltaUs < 0L -> previousEndUs
                                    else -> relativeCandidateUs
                                }
                            }

                            onPcm(pcm, sampleRate, channels, chunkPtsUs)
                            lastOutputEndUs = max(previousEndUs ?: 0L, chunkPtsUs + chunkDurationUs)

                            if (durationUs > 0L && chunkPtsUs - lastProgressAtUs >= 500_000L) {
                                val fraction = (chunkPtsUs.toFloat() / durationUs.toFloat())
                                    .coerceIn(0f, 0.99f)
                                onProgress(fraction)
                                lastProgressAtUs = chunkPtsUs
                            }
                        }
                        outputEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            onProgress(1f)
            val resolvedDurationUs = durationUs.takeIf { it > 0L } ?: (lastOutputEndUs ?: 0L)
            return AudioTrackInfo(
                durationMs = resolvedDurationUs / 1000L,
                sampleRate = sampleRate,
                channels = channels,
                timestampGapCount = timestampGapCount,
                timestampGapMs = timestampGapTotalUs / 1000L,
                timestampResetCount = timestampResetCount,
                mimeType = mime
            )
        } finally {
            try { decoder?.stop() } catch (_: Exception) { }
            try { decoder?.release() } catch (_: Exception) { }
            extractor.release()
        }
    }

    private fun toPcm16(bytes: ByteArray, encoding: Int): ShortArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> ShortArray(bytes.size / 4) {
                val value = buffer.float.coerceIn(-1f, 1f)
                (value * 32767f).toInt().toShort()
            }
            AudioFormat.ENCODING_PCM_8BIT -> ShortArray(bytes.size) {
                (((buffer.get().toInt() and 0xff) - 128) shl 8).toShort()
            }
            else -> {
                require(bytes.size % 2 == 0) { "Dữ liệu PCM giải mã không phải 16-bit." }
                ShortArray(bytes.size / 2) { buffer.short }
            }
        }
    }
}

private fun queryAudioName(context: Context, uri: Uri): String {
    var name = "Bản ghi âm"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) name = cursor.getString(index) ?: name
        }
    }
    return name
}

private fun formatAudioTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }
}

private fun parseAudioTime(value: String): Long? {
    val parts = value.trim().split(":")
    if (parts.size !in 2..3) return null
    val numbers = parts.map { it.toLongOrNull() ?: return null }
    if (numbers.any { it < 0L }) return null
    val seconds = when (numbers.size) {
        2 -> numbers[0] * 60L + numbers[1]
        else -> numbers[0] * 3600L + numbers[1] * 60L + numbers[2]
    }
    if (numbers.size == 2 && numbers[1] >= 60L) return null
    if (numbers.size == 3 && (numbers[1] >= 60L || numbers[2] >= 60L)) return null
    return seconds * 1000L
}
