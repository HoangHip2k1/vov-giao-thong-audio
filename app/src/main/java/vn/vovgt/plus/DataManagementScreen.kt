package vn.vovgt.plus

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun DataManagementScreen(
    onListen: (String, String) -> Unit,
    report: (String) -> Unit,
    active: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<ManagedAppFile>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var pendingRestore by remember { mutableStateOf<Uri?>(null) }
    var pendingDelete by remember { mutableStateOf<ManagedAppFile?>(null) }

    fun refresh() {
        scope.launch {
            files = runCatching {
                withContext(Dispatchers.IO) { DataBackupManager.listFiles(context) }
            }.getOrDefault(emptyList())
        }
    }

    val createBackup = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) scope.launch {
            busy = true
            busyLabel = "Đang đóng gói file và dữ liệu…"
            try {
                val summary = withContext(Dispatchers.IO) {
                    DataBackupManager.exportBackup(context, uri)
                }
                val sourceNote = if (summary.includedOriginalAudio) {
                    "Có kèm file âm thanh gốc đã chọn trong Audio Cleaner."
                } else {
                    "Không có file gốc Audio Cleaner đủ quyền truy cập để đưa vào backup."
                }
                report(
                    "Đã tạo backup: " + summary.fileCount + " mục, " +
                        formatManagedBytes(summary.totalBytes) + "; " +
                        summary.taskCount + " tác vụ, " + summary.journalCount + " nhật ký. " + sourceNote
                )
            } catch (error: Exception) {
                report("Sao lưu thất bại: " + (error.message ?: "Lỗi không xác định"))
            } finally {
                busy = false
                busyLabel = ""
                refresh()
            }
        }
    }

    val openBackup = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> pendingRestore = uri }

    LaunchedEffect(active) {
        if (active) refresh()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Kho tệp & Sao lưu", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Quản lý file tải xuống, file Audio Cleaner và bản sao lưu để chuyển sang điện thoại khác.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Icon(
                            Icons.Default.Backup,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.size(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Sao lưu & khôi phục", fontWeight = FontWeight.Bold)
                            Text(
                                "Đóng gói file thật, lịch sử tải và cấu hình thành một ZIP.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = {
                                val date = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                                createBackup.launch("VOV-Giao-Thong-Backup-" + date + ".zip")
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        ) {
                            androidx.compose.material3.Icon(Icons.Default.Backup, null, Modifier.size(17.dp))
                            Spacer(Modifier.size(5.dp))
                            Text("Xuất backup")
                        }
                        OutlinedButton(
                            onClick = { openBackup.launch(arrayOf("application/zip", "application/octet-stream")) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        ) {
                            androidx.compose.material3.Icon(Icons.Default.Restore, null, Modifier.size(17.dp))
                            Spacer(Modifier.size(5.dp))
                            Text("Khôi phục")
                        }
                    }
                    if (busy) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(busyLabel, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Divider()
                    Text(
                        "Quan trọng: hãy lưu ZIP lên Google Drive, máy tính hoặc thẻ nhớ. Nếu chỉ để trong bộ nhớ điện thoại rồi khôi phục cài đặt gốc, bản backup cũng sẽ bị xóa.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Không sao lưu cookie đăng nhập VOV Media. Sau khi khôi phục, bạn cần đăng nhập lại. Các tác vụ đang tải sẽ được đưa về hàng đợi.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "File gốc Audio Cleaner được đưa vào backup nếu ứng dụng còn quyền đọc. Kết quả nhận diện AI cần quét lại sau khi khôi phục.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("File đã lưu trong ứng dụng", fontWeight = FontWeight.Bold)
                    Text(
                        files.size.toString() + " tệp · " +
                            formatManagedBytes(files.sumOf { it.sizeBytes }),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = { refresh() }, enabled = !busy) {
                    androidx.compose.material3.Icon(Icons.Default.Refresh, null, Modifier.size(17.dp))
                    Text("Làm mới")
                }
            }
        }

        if (files.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        androidx.compose.material3.Icon(
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(38.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("Chưa có file trong kho VOV", fontWeight = FontWeight.SemiBold)
                        Text(
                            "File tải VOV và file MP3 đã xử lý sẽ xuất hiện ở đây.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(files, key = { it.uri.toString() }) { file ->
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Icon(
                            if (file.mimeType.startsWith("audio/") || file.mimeType.startsWith("video/"))
                                Icons.Default.PlayArrow else Icons.Default.InsertDriveFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.size(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.displayName,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                file.relativePath + " · " + formatManagedBytes(file.sizeBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (file.mimeType.startsWith("audio/") || file.mimeType.startsWith("video/")) {
                                onListen(file.uri.toString(), file.displayName)
                            } else {
                                openManagedFile(context, file, report)
                            }
                        }) {
                            androidx.compose.material3.Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                            Text(if (file.mimeType.startsWith("audio/") || file.mimeType.startsWith("video/")) "Phát" else "Mở")
                        }
                        TextButton(onClick = { shareManagedFile(context, file, report) }) {
                            androidx.compose.material3.Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                            Text("Chia sẻ")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { pendingDelete = file }) {
                            androidx.compose.material3.Icon(Icons.Default.DeleteOutline, null, Modifier.size(16.dp))
                            Text("Xóa")
                        }
                    }
                }
            }
        }
    }

    if (pendingRestore != null) {
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("Khôi phục dữ liệu VOV?") },
            text = {
                Text(
                    "File trong backup sẽ được chép vào kho VOV. Nhật ký và danh sách tải được gộp với dữ liệu hiện có; file trùng tên sẽ tự đổi tên, không ghi đè file cũ. Bạn có muốn tiếp tục?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val uri = pendingRestore
                    pendingRestore = null
                    if (uri != null) scope.launch {
                        busy = true
                        busyLabel = "Đang khôi phục file và dữ liệu…"
                        try {
                            val summary = withContext(Dispatchers.IO) {
                                DataBackupManager.restoreBackup(context, uri)
                            }
                            val warning = if (summary.warnings.isEmpty()) "" else " Lưu ý: " + summary.warnings.joinToString(" ")
                            report(
                                "Khôi phục xong: " + summary.filesRestored + " tệp, " +
                                    formatManagedBytes(summary.bytesRestored) + ", " +
                                    summary.tasksRestored + " tác vụ, " +
                                    summary.journalEntriesRestored + " mục nhật ký." + warning
                            )
                        } catch (error: Exception) {
                            report("Khôi phục thất bại: " + (error.message ?: "Tệp sao lưu không hợp lệ"))
                        } finally {
                            busy = false
                            busyLabel = ""
                            refresh()
                        }
                    }
                }) { Text("Khôi phục") }
            },
            dismissButton = { TextButton(onClick = { pendingRestore = null }) { Text("Hủy") } }
        )
    }

    if (pendingDelete != null) {
        val file = pendingDelete
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Xóa file này?") },
            text = { Text("Xóa " + (file?.displayName ?: "") + " khỏi kho VOV? Thao tác này không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = {
                    if (file != null) scope.launch {
                        val deleted = withContext(Dispatchers.IO) { DataBackupManager.deleteFile(context, file) }
                        report(if (deleted) "Đã xóa " + file.displayName else "Không xóa được file.")
                        refresh()
                    }
                    pendingDelete = null
                }) { Text("Xóa file") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Hủy") } }
        )
    }
}

private fun formatManagedBytes(bytes: Long): String = when {
    bytes < 1024L -> bytes.toString() + " B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

private fun openManagedFile(context: Context, file: ManagedAppFile, report: (String) -> Unit) {
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.uri, file.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Mở " + file.displayName))
    } catch (_: Exception) {
        report("Không tìm thấy ứng dụng để mở " + file.displayName)
    }
}

private fun shareManagedFile(context: Context, file: ManagedAppFile, report: (String) -> Unit) {
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = file.mimeType
            putExtra(Intent.EXTRA_STREAM, file.uri)
            putExtra(Intent.EXTRA_SUBJECT, file.displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Chia sẻ " + file.displayName))
    } catch (_: Exception) {
        report("Không thể chia sẻ " + file.displayName)
    }
}
