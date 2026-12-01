package vn.vovgt.plus

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal data class ManagedAppFile(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val relativePath: String,
    val sizeBytes: Long,
    val modifiedAtSeconds: Long
)

internal data class AppBackupSummary(
    val fileCount: Int,
    val totalBytes: Long,
    val taskCount: Int,
    val journalCount: Int,
    val includedOriginalAudio: Boolean
)

internal data class AppRestoreSummary(
    val filesRestored: Int,
    val bytesRestored: Long,
    val tasksRestored: Int,
    val journalEntriesRestored: Int,
    val warnings: List<String>
)

internal object DataBackupManager {
    private const val FORMAT = "vov-giao-thong-plus-backup"
    private const val VERSION = 1
    private const val MANIFEST = "manifest.json"
    private const val MAX_FILES = 5_000
    private const val MAX_MANIFEST_BYTES = 8L * 1024L * 1024L
    private const val MAX_FILE_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_TOTAL_RESTORE_BYTES = 20L * 1024L * 1024L * 1024L
    private const val DOWNLOAD_CENTER_PREFS = "vov_download_center"
    private const val AUDIO_EXPORT_PREFS = "vov_audio_exports"
    private const val SETTINGS_PREFS = "vov_settings"
    private const val SCAN_PREFS = "audio_cleaner_persistent_state"

    private data class BackupFile(
        val archivePath: String,
        val displayName: String,
        val mimeType: String,
        val relativePath: String,
        val oldUri: String,
        val sizeBytes: Long,
        val open: () -> InputStream?
    )

    fun listFiles(context: Context): List<ManagedAppFile> {
        val files = LinkedHashMap<String, ManagedAppFile>()
        if (Build.VERSION.SDK_INT >= 29) {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            val selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                arrayOf("Download/VOV/%", "Download/VOV Giao Thong+/%"),
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                    val name = cursor.getString(nameCol).orEmpty()
                    val item = ManagedAppFile(
                        uri = uri,
                        displayName = name,
                        mimeType = cursor.getString(mimeCol).orEmpty().ifBlank { mimeForName(name) },
                        relativePath = normalizeRelativePath(cursor.getString(pathCol).orEmpty()),
                        sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L),
                        modifiedAtSeconds = cursor.getLong(dateCol).coerceAtLeast(0L)
                    )
                    if (name.isNotBlank() && isAllowedRelativePath(item.relativePath)) files[uri.toString()] = item
                }
            }
        } else {
            val roots = listOfNotNull(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "")
            ).distinctBy { it.absolutePath }
            roots.forEach { base ->
                listOf(
                    File(base, "VOV") to "Download/VOV/",
                    File(base, "VOV Giao Thong+") to "Download/VOV Giao Thong+/"
                ).forEach { (dir, logicalRoot) ->
                    if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.forEach { file ->
                        val sub = file.parentFile?.relativeTo(dir)?.path?.takeIf { it != "." }
                            ?.replace(File.separatorChar, '/')?.let { "$it/" }.orEmpty()
                        val item = ManagedAppFile(
                            uri = Uri.fromFile(file),
                            displayName = file.name,
                            mimeType = mimeForName(file.name),
                            relativePath = logicalRoot + sub,
                            sizeBytes = file.length(),
                            modifiedAtSeconds = file.lastModified() / 1000L
                        )
                        files[item.uri.toString()] = item
                    }
                }
            }
        }
        return files.values.sortedByDescending { it.modifiedAtSeconds }
    }

    fun deleteFile(context: Context, file: ManagedAppFile): Boolean = try {
        when (file.uri.scheme) {
            "content" -> context.contentResolver.delete(file.uri, null, null) > 0
            "file" -> file.uri.path?.let { File(it).delete() } == true
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    fun exportBackup(context: Context, destination: Uri): AppBackupSummary {
        val managedFiles = listFiles(context)
        require(managedFiles.size <= MAX_FILES) { "Có quá nhiều tệp để sao lưu trong một lần." }

        val backupFiles = mutableListOf<BackupFile>()
        managedFiles.forEachIndexed { index, file ->
            backupFiles += BackupFile(
                archivePath = "files/" + index.toString().padStart(5, '0') + "-" + safeName(file.displayName),
                displayName = file.displayName,
                mimeType = file.mimeType,
                relativePath = file.relativePath,
                oldUri = file.uri.toString(),
                sizeBytes = file.sizeBytes,
                open = { openUri(context, file.uri) }
            )
        }

        val scanPrefs = context.getSharedPreferences(SCAN_PREFS, Context.MODE_PRIVATE)
        val sourceUriText = scanPrefs.getString("source_uri", null).orEmpty()
        var includedOriginalAudio = sourceUriText.isNotBlank() &&
            backupFiles.any { it.oldUri == sourceUriText }

        // Audio Cleaner may use an original file selected from another folder.
        // Include that source in the backup if its persisted SAF permission still works.
        if (sourceUriText.isNotBlank() && !includedOriginalAudio) {
            val sourceUri = runCatching { Uri.parse(sourceUriText) }.getOrNull()
            if (sourceUri != null) {
                val probe = runCatching { openUri(context, sourceUri) }.getOrNull()
                if (probe != null) {
                    val sourceName = scanPrefs.getString("source_name", null)
                        ?.takeIf { it.isNotBlank() }
                        ?: queryDisplayName(context, sourceUri)
                        ?: "audio-source"
                    backupFiles += BackupFile(
                        archivePath = "files/" + backupFiles.size.toString().padStart(5, '0') +
                            "-source-" + safeName(sourceName),
                        displayName = sourceName,
                        mimeType = context.contentResolver.getType(sourceUri) ?: mimeForName(sourceName),
                        relativePath = "Download/VOV Giao Thong+/Audio Sources/",
                        oldUri = sourceUriText,
                        sizeBytes = 0L,
                        open = { openUri(context, sourceUri) }
                    )
                    probe.close()
                    includedOriginalAudio = true
                }
            }
        }

        val preferences = JSONObject()
            .put(
                SETTINGS_PREFS,
                encodePrefs(context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE), setOf("dark"))
            )
            .put(
                DOWNLOAD_CENTER_PREFS,
                encodePrefs(context.getSharedPreferences(DOWNLOAD_CENTER_PREFS, Context.MODE_PRIVATE))
            )
            .put(
                AUDIO_EXPORT_PREFS,
                encodePrefs(context.getSharedPreferences(AUDIO_EXPORT_PREFS, Context.MODE_PRIVATE))
            )
            .put(
                SCAN_PREFS,
                encodePrefs(scanPrefs, setOf("source_uri", "source_name"))
            )

        val fileArray = JSONArray()
        backupFiles.forEach { file ->
            fileArray.put(
                JSONObject()
                    .put("archivePath", file.archivePath)
                    .put("displayName", file.displayName)
                    .put("mimeType", file.mimeType)
                    .put("relativePath", normalizeRelativePath(file.relativePath))
                    .put("oldUri", file.oldUri)
                    .put("sizeBytes", file.sizeBytes)
            )
        }

        val center = context.getSharedPreferences(DOWNLOAD_CENTER_PREFS, Context.MODE_PRIVATE)
        val taskCount = runCatching {
            JSONArray(center.getString("public_queue_v1", "[]") ?: "[]").length()
        }.getOrDefault(0)
        val journalCount = runCatching {
            JSONArray(center.getString("journal_v1", "[]") ?: "[]").length()
        }.getOrDefault(0)

        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("createdAt", System.currentTimeMillis())
            .put("files", fileArray)
            .put("preferences", preferences)

        var totalBytes = 0L
        context.contentResolver.openOutputStream(destination, "w")?.use { raw ->
            ZipOutputStream(BufferedOutputStream(raw)).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                backupFiles.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.archivePath))
                    val input = file.open()
                        ?: error("Không đọc được file " + file.displayName + ". Hãy kiểm tra file rồi sao lưu lại.")
                    input.use { totalBytes += it.copyTo(zip, 64 * 1024) }
                    zip.closeEntry()
                }
                zip.finish()
            }
        } ?: error("Không thể tạo bản sao lưu tại vị trí đã chọn.")

        return AppBackupSummary(
            fileCount = backupFiles.size,
            totalBytes = totalBytes,
            taskCount = taskCount,
            journalCount = journalCount,
            includedOriginalAudio = includedOriginalAudio
        )
    }

    fun restoreBackup(context: Context, source: Uri): AppRestoreSummary {
        val input = context.contentResolver.openInputStream(source) ?: error("Không thể mở tệp sao lưu.")
        val warnings = mutableListOf<String>()
        val uriMap = mutableMapOf<String, String>()
        var fileCount = 0
        var totalBytes = 0L
        var taskCount = 0
        var journalCount = 0

        ZipInputStream(BufferedInputStream(input)).use { zip ->
            val first = zip.nextEntry ?: error("Tệp ZIP rỗng.")
            require(first.name == MANIFEST) { "Không tìm thấy manifest.json. Đây không phải backup VOV hợp lệ." }
            val manifestBytes = readLimited(zip, MAX_MANIFEST_BYTES)
            zip.closeEntry()
            val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
            require(manifest.optString("format") == FORMAT) {
                "Tệp này không phải backup của VOV Giao thông+."
            }
            require(manifest.optInt("version", -1) in 1..VERSION) {
                "Phiên bản backup không được hỗ trợ."
            }

            val fileArray = manifest.optJSONArray("files") ?: JSONArray()
            require(fileArray.length() <= MAX_FILES) { "Backup có quá nhiều tệp." }
            val specs = LinkedHashMap<String, JSONObject>()
            for (i in 0 until fileArray.length()) {
                val spec = fileArray.getJSONObject(i)
                val entryName = spec.optString("archivePath")
                val relative = normalizeRelativePath(spec.optString("relativePath"))
                require(isSafeArchivePath(entryName) && entryName.startsWith("files/")) {
                    "Đường dẫn trong backup không hợp lệ."
                }
                require(isAllowedRelativePath(relative)) {
                    "Backup chứa thư mục không được phép khôi phục."
                }
                require(spec.optString("displayName").isNotBlank()) { "Backup có tên file rỗng." }
                require(specs.put(entryName, spec) == null) { "Backup có đường dẫn trùng lặp." }
            }

            val seen = mutableSetOf<String>()
            while (true) {
                val entry = zip.nextEntry ?: break
                val spec = specs[entry.name]
                if (spec != null) {
                    require(seen.add(entry.name)) { "Backup chứa mục file bị lặp." }
                    val restored = writeRestoredFile(
                        context = context,
                        relativePath = normalizeRelativePath(spec.optString("relativePath")),
                        displayName = spec.optString("displayName"),
                        mimeType = spec.optString("mimeType").ifBlank { "application/octet-stream" },
                        input = zip
                    )
                    val oldUri = spec.optString("oldUri")
                    if (oldUri.isNotBlank()) uriMap[oldUri] = restored.first
                    fileCount++
                    totalBytes += restored.second
                    require(totalBytes <= MAX_TOTAL_RESTORE_BYTES) {
                        "Backup vượt giới hạn khôi phục 20 GB."
                    }
                } else {
                    drainEntry(zip, MAX_FILE_BYTES)
                }
                zip.closeEntry()
            }
            require(seen.size == specs.size) {
                "Bản sao lưu thiếu một hoặc nhiều file. Không thể khôi phục đầy đủ."
            }

            val snapshot = manifest.optJSONObject("preferences") ?: JSONObject()
            val center = snapshot.optJSONObject(DOWNLOAD_CENTER_PREFS)
            taskCount = restoreDownloadCenter(context, center, uriMap)
            journalCount = countJournal(center)
            restoreAudioExportPrefs(context, snapshot.optJSONObject(AUDIO_EXPORT_PREFS), uriMap)
            restoreSettings(context, snapshot.optJSONObject(SETTINGS_PREFS))
            restoreScanPreferences(context, snapshot.optJSONObject(SCAN_PREFS), uriMap)
        }

        if (uriMap.isEmpty()) warnings += "Không có file nào được ánh xạ sang vị trí mới."
        return AppRestoreSummary(fileCount, totalBytes, taskCount, journalCount, warnings)
    }

    internal fun isAllowedRelativePath(path: String): Boolean {
        val normalized = normalizeRelativePath(path)
        return normalized.startsWith("Download/VOV/") ||
            normalized.startsWith("Download/VOV Giao Thong+/")
    }

    internal fun isSafeArchivePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith('/') || path.startsWith('\\')) return false
        if (path.contains('\\') || path.contains('\u0000')) return false
        return path.split('/').none { it == ".." || it == "." || it.isBlank() }
    }

    private fun normalizeRelativePath(path: String): String {
        val value = path.replace('\\', '/').trimStart('/')
        return if (value.isBlank()) "" else if (value.endsWith('/')) value else "$value/"
    }

    private fun safeName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
        .map { if (it.isLetterOrDigit() || it in "._- ()") it else '_' }
        .joinToString("").trim().take(140).ifBlank { "file.bin" }

    private fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ts" -> "video/mp2t"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun openUri(context: Context, uri: Uri): InputStream? = when (uri.scheme) {
        "content" -> context.contentResolver.openInputStream(uri)
        "file" -> uri.path?.let { FileInputStream(File(it)) }
        else -> null
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    private fun encodePrefs(
        prefs: android.content.SharedPreferences,
        allowed: Set<String>? = null
    ): JSONObject {
        val out = JSONObject()
        prefs.all.forEach { (key, value) ->
            if (allowed != null && key !in allowed) return@forEach
            val item = when (value) {
                is String -> JSONObject().put("type", "string").put("value", value)
                is Boolean -> JSONObject().put("type", "boolean").put("value", value)
                is Int -> JSONObject().put("type", "int").put("value", value)
                is Long -> JSONObject().put("type", "long").put("value", value)
                is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
                else -> null
            }
            if (item != null) out.put(key, item)
        }
        return out
    }

    private fun decodePref(value: JSONObject): Any? = when (value.optString("type")) {
        "string" -> value.optString("value")
        "boolean" -> value.optBoolean("value")
        "int" -> value.optInt("value")
        "long" -> value.optLong("value")
        "float" -> value.optDouble("value").toFloat()
        else -> null
    }

    private fun restoreSettings(context: Context, encoded: JSONObject?) {
        if (encoded == null) return
        val editor = context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE).edit()
        encoded.keys().forEach { key ->
            when (val value = decodePref(encoded.optJSONObject(key) ?: return@forEach)) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
            }
        }
        // Login cookies/session are deliberately not exported; require login again after restore.
        editor.putBoolean("session_confirmed", false).apply()
    }

    private fun restoreDownloadCenter(
        context: Context,
        encoded: JSONObject?,
        uriMap: Map<String, String>
    ): Int {
        if (encoded == null) return 0
        val prefs = context.getSharedPreferences(DOWNLOAD_CENTER_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val queueValue = decodePref(encoded.optJSONObject("public_queue_v1") ?: JSONObject())
        var restoredCount = 0
        if (queueValue is String) {
            val imported = runCatching { JSONArray(queueValue) }.getOrElse { JSONArray() }
            val existing = runCatching {
                JSONArray(prefs.getString("public_queue_v1", "[]") ?: "[]")
            }.getOrElse { JSONArray() }
            val merged = LinkedHashMap<String, JSONObject>()
            for (i in 0 until existing.length()) {
                val item = existing.optJSONObject(i) ?: continue
                merged[item.optString("id", "existing-$i")] = item
            }
            for (i in 0 until imported.length()) {
                val item = imported.optJSONObject(i)?.let { JSONObject(it.toString()) } ?: continue
                val id = item.optString("id", "restored-$i")
                val oldUri = item.optString("mediaUri")
                if (oldUri.isNotBlank()) {
                    val newUri = uriMap[oldUri]
                    if (newUri != null) item.put("mediaUri", newUri)
                    else {
                        item.put("mediaUri", "")
                        if (item.optString("status") == "completed") {
                            item.put("status", "failed")
                            item.put("detail", "File không có trong backup; vui lòng tải lại.")
                        }
                    }
                }
                if (item.optString("status") == "running" || item.optString("status") == "paused") {
                    item.put("status", "queued").put("detail", "Đã khôi phục; chờ tải lại.")
                    item.put("progress", 0.0)
                }
                item.put("updatedAt", System.currentTimeMillis())
                merged[id] = item
                restoredCount++
            }
            val out = JSONArray()
            merged.values.sortedBy { it.optLong("createdAt") }.forEach { out.put(it) }
            editor.putString("public_queue_v1", out.toString())
        }

        val journalValue = decodePref(encoded.optJSONObject("journal_v1") ?: JSONObject())
        if (journalValue is String) {
            val imported = runCatching { JSONArray(journalValue) }.getOrElse { JSONArray() }
            val existing = runCatching {
                JSONArray(prefs.getString("journal_v1", "[]") ?: "[]")
            }.getOrElse { JSONArray() }
            val merged = LinkedHashMap<String, JSONObject>()
            for (i in 0 until existing.length()) {
                val item = existing.optJSONObject(i) ?: continue
                merged[item.optString("id", "existing-$i")] = item
            }
            for (i in 0 until imported.length()) {
                val item = imported.optJSONObject(i) ?: continue
                merged[item.optString("id", "restored-$i")] = item
            }
            val out = JSONArray()
            merged.values.sortedBy { it.optLong("timestamp") }.takeLast(1_000).forEach { out.put(it) }
            editor.putString("journal_v1", out.toString())
        }
        editor.apply()
        return restoredCount
    }

    private fun countJournal(encoded: JSONObject?): Int {
        val value = decodePref(encoded?.optJSONObject("journal_v1") ?: return 0)
        return if (value is String) runCatching { JSONArray(value).length() }.getOrDefault(0) else 0
    }

    private fun restoreAudioExportPrefs(
        context: Context,
        encoded: JSONObject?,
        uriMap: Map<String, String>
    ) {
        if (encoded == null) return
        val editor = context.getSharedPreferences(AUDIO_EXPORT_PREFS, Context.MODE_PRIVATE).edit()
        val missing = mutableSetOf<String>()
        encoded.keys().forEach { key ->
            val value = decodePref(encoded.optJSONObject(key) ?: return@forEach)
            if (key.startsWith("uri_") && value is String) {
                val mapped = uriMap[value]
                if (mapped != null) editor.putString(key, mapped)
                else missing += key.removePrefix("uri_")
            } else when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
            }
        }
        missing.forEach { id ->
            editor.putString("status_$id", "failed")
            editor.putString("error_$id", "File M4A không có trong backup; hãy xuất lại từ bản tải offline.")
        }
        editor.apply()
    }

    private fun restoreScanPreferences(
        context: Context,
        encoded: JSONObject?,
        uriMap: Map<String, String>
    ) {
        if (encoded == null) return
        val oldUri = decodePref(encoded.optJSONObject("source_uri") ?: JSONObject()) as? String
        val newUri = oldUri?.let { uriMap[it] }
        val sourceName = decodePref(encoded.optJSONObject("source_name") ?: JSONObject()) as? String
        val editor = context.getSharedPreferences(SCAN_PREFS, Context.MODE_PRIVATE).edit()
            .remove("work_id")
            .remove("result_file")
            .remove("error_message")
            .remove("progress")
            .remove("progress_label")
        if (!newUri.isNullOrBlank()) {
            editor.putString("source_uri", newUri)
            if (!sourceName.isNullOrBlank()) editor.putString("source_name", sourceName)
        } else {
            editor.remove("source_uri")
            if (!sourceName.isNullOrBlank()) editor.putString("source_name", sourceName)
        }
        editor.apply()
    }

    private fun writeRestoredFile(
        context: Context,
        relativePath: String,
        displayName: String,
        mimeType: String,
        input: InputStream
    ): Pair<String, Long> {
        val path = normalizeRelativePath(relativePath)
        require(isAllowedRelativePath(path)) { "Không cho phép khôi phục vào thư mục này." }
        val name = safeName(displayName)
        val unique = uniqueName(context, path, name)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, unique)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Không tạo được file " + unique + ".")
            try {
                val bytes = context.contentResolver.openOutputStream(uri, "w")?.use {
                    copyLimited(input, it, MAX_FILE_BYTES)
                } ?: error("Không mở được file đích.")
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
                return uri.toString() to bytes
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val directory = File(base, path.removePrefix("Download/"))
        if (!directory.exists() && !directory.mkdirs()) error("Không tạo được thư mục khôi phục.")
        val file = File(directory, unique)
        try {
            val bytes = FileOutputStream(file).use { copyLimited(input, it, MAX_FILE_BYTES) }
            return Uri.fromFile(file).toString() to bytes
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private fun uniqueName(context: Context, path: String, name: String): String {
        val existing = listFiles(context)
        if (existing.none { it.relativePath == path && it.displayName.equals(name, true) }) return name
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
        var index = 1
        while (true) {
            val candidate = "$base (khôi phục $index)$extension"
            if (existing.none { it.relativePath == path && it.displayName.equals(candidate, true) }) return candidate
            index++
        }
    }

    private fun copyLimited(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Một file trong backup vượt giới hạn an toàn." }
            output.write(buffer, 0, count)
        }
        return total
    }

    private fun readLimited(input: InputStream, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        copyLimited(input, output, maxBytes)
        return output.toByteArray()
    }

    private fun drainEntry(input: InputStream, maxBytes: Long) {
        var total = 0L
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Một mục ZIP vượt giới hạn an toàn." }
        }
    }
}
