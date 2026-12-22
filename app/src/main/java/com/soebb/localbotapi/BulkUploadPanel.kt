package com.soebb.localbotapi

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.*
import com.soebb.localbotapi.PythonBulkEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Generic URL-to-channel panel. Python/SQLite owns the queue and yt-dlp downloads;
 * the official Local Bot API server receives media through its localhost HTTP endpoint.
 */
internal class BulkUploadPanel(
    private val activity: Activity,
    private val tokenProvider: () -> String,
    private val chatProvider: () -> String,
    private val baseUrlProvider: () -> String,
    private val onYtDlpUpdateState: (String, Boolean) -> Unit
) : LinearLayout(activity) {

    companion object { const val REQUEST_LINKS_FILE = 4107 }

    private val io = Executors.newSingleThreadExecutor()
    private var engine: PythonBulkEngine? = null
    private lateinit var linksInput: EditText
    private lateinit var captionInput: EditText
    private lateinit var batchSpinner: Spinner
    private lateinit var summaryText: TextView
    private lateinit var logText: TextView
    private lateinit var progressText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var deleteButton: Button
    private lateinit var deleteCompletedButton: Button
    private lateinit var reviewButton: Button
    private val batches = mutableListOf<Batch>()
    private var selectedPath = ""
    @Volatile private var running = false
    @Volatile private var stopRequested = false
    private val logs = StringBuilder()

    private data class Batch(
        val path: String,
        val filename: String,
        val name: String,
        val total: Int,
        val done: Int,
        val failed: Int,
        val pending: Int,
        val processing: Int,
        val review: Int,
        val uploading: Int,
        val processed: Boolean,
        val complete: Boolean
    ) {
        fun label() = "$name\nTotal: $total  •  Done: $done  •  Failed: $failed  •  Pending: $pending  •  Uploading: $uploading  •  Review: $review"
    }

    private class ApiFailure(message: String, val uncertain: Boolean = false) : Exception(message)

    init {
        orientation = VERTICAL
        setPadding(dp(0), dp(18), dp(0), dp(12))
        buildPanel()
        io.execute {
            try {
                engine = PythonBulkEngine(activity.applicationContext)
                log("Python/Chaquopy initialized. SQLite databases are created only after importing links.")
                refreshBatches("")
                checkYtDlpUpdate()
            } catch (error: Throwable) {
                log("Python engine initialization failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun buildPanel() {
        addView(TextView(context).apply {
            text = "Media Download & Upload"
            textSize = 21f
            setTextColor(0xFF17212B.toInt())
            setPadding(0, dp(8), 0, dp(4))
        })
        addView(TextView(context).apply {
            text = "Paste media URLs from any yt-dlp-supported site (one per line) or import a TXT file. Each import creates a separate SQLite queue."
            textSize = 12f
            setTextColor(0xFF64748B.toInt())
        })
        linksInput = EditText(context).apply {
            hint = "https://example.com/media/..."
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.LEFT
            textDirection = View.TEXT_DIRECTION_LTR
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        addView(linksInput, LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        captionInput = EditText(context).apply {
            hint = "Caption override (optional)"
            minLines = 1
            maxLines = 3
            textDirection = View.TEXT_DIRECTION_LTR
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        addView(captionInput, LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        val importRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        importRow.addView(Button(context).apply {
            text = "Import pasted links"
            setOnClickListener { importPastedLinks() }
        }, LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        importRow.addView(Button(context).apply {
            text = "Import TXT"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                }
                activity.startActivityForResult(intent, REQUEST_LINKS_FILE)
            }
        }, LayoutParams(0, dp(48), 1f))
        addView(importRow, LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        batchSpinner = Spinner(context)
        addView(batchSpinner, LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        batchSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in batches.indices && !running) {
                    selectedPath = batches[position].path
                    renderBatch(batches[position])
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        summaryText = TextView(context).apply {
            text = "No link databases yet."
            textSize = 12f
            setTextColor(0xFF475569.toInt())
            setPadding(0, dp(4), 0, dp(8))
        }
        addView(summaryText)

        deleteButton = Button(context).apply {
            text = "Delete selected processed database"
            isEnabled = false
            setOnClickListener { deleteSelectedBatch() }
        }
        addView(deleteButton, LayoutParams(-1, dp(46)))
        deleteCompletedButton = Button(context).apply {
            text = "Delete completed databases (0)"
            isEnabled = false
            setOnClickListener { deleteCompletedBatches() }
        }
        addView(deleteCompletedButton, LayoutParams(-1, dp(46)))
        reviewButton = Button(context).apply {
            text = "Review uncertain uploads (0)"
            isEnabled = false
            setOnClickListener { showReviewDialog() }
        }
        addView(reviewButton, LayoutParams(-1, dp(46)))

        startButton = Button(context).apply {
            text = "Start uploading"
            isEnabled = false
            setOnClickListener { startUpload() }
        }
        addView(startButton, LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        stopButton = Button(context).apply {
            text = "Stop"
            isEnabled = false
            setOnClickListener { requestStop() }
        }
        addView(stopButton, LayoutParams(-1, dp(48)))

        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        addView(progress, LayoutParams(-1, dp(8)).apply { topMargin = dp(8) })
        progressText = TextView(context).apply {
            text = "Upload idle"
            textSize = 12f
            setTextColor(0xFF475569.toInt())
        }
        addView(progressText)

        addView(TextView(context).apply {
            text = "Upload log"
            textSize = 13f
            setTextColor(0xFF475569.toInt())
            setPadding(0, dp(12), 0, dp(4))
        })
        logText = TextView(context).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE2E8F0.toInt())
            setBackgroundColor(0xFF17212B.toInt())
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minHeight = dp(120)
            text = "Waiting for links…"
            setTextIsSelectable(true)
        }
        addView(logText, LayoutParams(-1, LayoutParams.WRAP_CONTENT))
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_LINKS_FILE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        io.execute {
            try {
                val text = activity.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("Could not read the selected TXT file")
                activity.runOnUiThread { linksInput.setText(text) }
                createBatch(text, "Imported TXT")
            } catch (error: Throwable) {
                log("TXT import failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun importPastedLinks() {
        val text = linksInput.text.toString()
        if (text.isBlank()) {
            log("Paste at least one HTTP(S) media URL or import a TXT file.")
            return
        }
        io.execute { createBatch(text, "Pasted links") }
    }

    private fun createBatch(text: String, name: String) {
        try {
            val result = JSONObject(requireEngine().createBatch(text, name))
            if (!result.optBoolean("created")) {
                log("No valid HTTP(S) URLs were found.")
                return
            }
            val path = result.optString("database")
            log("Created ${result.optInt("inserted")} unique link(s) in a new SQLite batch.")
            refreshBatches(path)
            activity.runOnUiThread { linksInput.text.clear() }
        } catch (error: Throwable) {
            log("Could not create SQLite batch: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun refreshBatches(preferred: String) {
        try {
            val array = JSONArray(requireEngine().listBatches())
            val loaded = ArrayList<Batch>()
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                loaded.add(Batch(
                    item.optString("path"), item.optString("filename"), item.optString("name"),
                    item.optInt("total"), item.optInt("done"), item.optInt("failed"),
                    item.optInt("pending"), item.optInt("processing"), item.optInt("review"), item.optInt("uploading"),
                    item.optBoolean("processed"), item.optBoolean("complete")
                ))
            }
            activity.runOnUiThread {
                batches.clear()
                batches.addAll(loaded)
                val completedCount = loaded.count { it.complete }
                deleteCompletedButton.text = "Delete completed databases ($completedCount)"
                deleteCompletedButton.isEnabled = !running && completedCount > 0
                val labels = loaded.map { it.label() }
                batchSpinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                val index = loaded.indexOfFirst { it.path == preferred || it.path == selectedPath }.let {
                    if (it >= 0) it else 0
                }
                if (loaded.isNotEmpty()) {
                    batchSpinner.setSelection(index)
                    selectedPath = loaded[index].path
                    renderBatch(loaded[index])
                } else {
                    selectedPath = ""
                    summaryText.text = "No link databases yet. Import links to create a queue."
                    startButton.isEnabled = false
                    deleteButton.isEnabled = false
                    deleteCompletedButton.text = "Delete completed databases (0)"
                    deleteCompletedButton.isEnabled = false
                    reviewButton.isEnabled = false
                }
            }
        } catch (error: Throwable) {
            log("Could not refresh batch list: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun renderBatch(batch: Batch) {
        summaryText.text = batch.label() + "\nProcessed: ${batch.processed}  •  Successful: ${batch.complete}"
        deleteButton.isEnabled = !running && batch.processed
        reviewButton.text = "Review uncertain uploads (${batch.review})"
        reviewButton.isEnabled = !running && batch.review > 0
        startButton.isEnabled = !running && batch.pending + batch.failed + batch.processing + batch.uploading > 0
    }

    private fun deleteSelectedBatch() {
        val path = selectedPath
        if (path.isBlank()) return
        io.execute {
            try {
                if (requireEngine().deleteBatch(path)) {
                    log("Deleted processed SQLite database.")
                    selectedPath = ""
                    refreshBatches("")
                } else log("This database cannot be deleted until it is processed.")
            } catch (error: Throwable) {
                log("Database deletion failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun deleteCompletedBatches() {
        val completed = batches.filter { it.complete }
        io.execute {
            try {
                var deleted = 0
                completed.forEach { if (requireEngine().deleteBatch(it.path)) deleted++ }
                log("Deleted $deleted successful database(s).")
                selectedPath = ""
                refreshBatches("")
            } catch (error: Throwable) {
                log("Could not delete completed databases: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun showReviewDialog() {
        val path = selectedPath
        if (path.isBlank()) return
        io.execute {
            try {
                val items = JSONArray(requireEngine().reviewPosts(path))
                if (items.length() == 0) {
                    log("There are no uncertain uploads in this database.")
                    refreshBatches(path)
                    return@execute
                }
                val labels = Array(items.length()) { index ->
                    val item = items.getJSONObject(index)
                    item.optString("url") + "\n" + item.optString("error")
                }
                activity.runOnUiThread {
                    AlertDialog.Builder(activity)
                        .setTitle("Review uncertain uploads")
                        .setItems(labels) { _, index ->
                            val item = items.getJSONObject(index)
                            val url = item.optString("url")
                            AlertDialog.Builder(activity)
                                .setTitle("Check this media item")
                                .setMessage(url + "\n\n" + item.optString("error"))
                                .setPositiveButton("Mark entire post uploaded") { _, _ ->
                                    resolveReview(path, url, true)
                                }
                                .setNegativeButton("Retry unsent media") { _, _ ->
                                    resolveReview(path, url, false)
                                }
                                .setNeutralButton("Cancel", null)
                                .show()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            } catch (error: Throwable) {
                log("Could not load uncertain uploads: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun resolveReview(path: String, url: String, uploaded: Boolean) {
        io.execute {
            try {
                requireEngine().resolveReview(path, url, uploaded)
                log(if (uploaded) "Marked post as already uploaded." else "Returned uncertain media to the retry queue.")
                refreshBatches(path)
            } catch (error: Throwable) {
                log("Could not resolve review item: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun startUpload() {
        val path = selectedPath
        val token = tokenProvider().trim()
        val chat = chatProvider().trim()
        if (path.isBlank()) { log("Select a link database first."); return }
        if (token.isBlank()) { log("Enter the Bot Token above first."); return }
        if (chat.isBlank()) { log("Enter the destination channel in the field above first."); return }
        if (!activity.getSharedPreferences("runtime", Activity.MODE_PRIVATE)
                .getString("status", "Stopped").equals("Running", ignoreCase = true)) {
            log("Start the Local Bot API server before uploading.")
            return
        }
        stopRequested = false
        running = true
        val captionOverride = captionInput.text.toString().trim()
        setRunningUi(true)
        runCatching {
            val serviceIntent = Intent(activity, BulkUploadForegroundService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) activity.startForegroundService(serviceIntent)
            else activity.startService(serviceIntent)
        }.onFailure { log("Could not start upload foreground service: ${it.message}") }
        io.execute { uploadLoop(path, token, chat, captionOverride) }
    }

    private fun uploadLoop(path: String, token: String, chat: String, captionOverride: String) {
        try {
            verifyBotCanPost(token, chat)
            log("Bot verified and has channel posting permission.")
            requireEngine().initialize(path)
            while (!stopRequested) {
                val url = requireEngine().nextPending(path) ?: break
                requireEngine().markProcessing(path, url)
                try {
                    log("Downloading: $url")
                    BulkUploadForegroundService.updateProgress(activity, "Downloading", 0, 0)
                    val downloaded = JSONObject(requireEngine().downloadPost(url, object : PythonBulkEngine.DownloadProgressListener {
                        override fun onProgress(fileName: String?, percent: Int) {
                            BulkUploadForegroundService.updateProgress(activity, "Downloading", percent, 0)
                            activity.runOnUiThread {
                                progressText.text = "Downloading ${fileName ?: "media"} · $percent%"
                                progress.progress = percent
                            }
                        }
                    }))
                    if (stopRequested) {
                        requireEngine().releaseProcessing(path, url)
                        log("Stop requested. Current link returned to pending.")
                        break
                    }

                    val files = downloaded.getJSONArray("files")
                    val media = downloaded.getJSONArray("media")
                    val mediaTypes = (0 until media.length()).map { media.getJSONObject(it).optString("type", "photo") }
                    val hasVideo = mediaTypes.any { it == "video" }
                    val hasAudio = mediaTypes.any { it == "audio" }
                    when {
                        hasVideo -> log("Video download completed; uploading to Telegram now.")
                        hasAudio -> log("Audio download completed; uploading to Telegram now.")
                        else -> log("Media download completed; uploading to Telegram now.")
                    }
                    BulkUploadForegroundService.updateProgress(activity, "Uploading", 100, 0)
                    activity.runOnUiThread {
                        progressText.text = "Download complete · Uploading · 0%"
                        progress.progress = 0
                    }
                    val description = downloaded.optString("caption")
                    val caption = url + if (captionOverride.isNotBlank()) "\n$captionOverride"
                        else if (description.isNotBlank()) "\n$description" else ""
                    val sent = requireEngine().sentChunks(path, url)
                    val plan = JSONArray(requireEngine().planChunks(media.toString(), sent))
                    for (i in 0 until plan.length()) {
                        if (stopRequested) break
                        val chunk = plan.getJSONObject(i)
                        val chunkNo = chunk.getInt("number")
                        val chunkMedia = chunk.getJSONArray("media")
                        val startIndex = chunkNo * 10
                        val selectedFiles = ArrayList<File>()
                        for (j in 0 until chunkMedia.length()) {
                            val index = startIndex + j
                            if (index >= files.length()) throw IllegalStateException("Media/file count mismatch")
                            selectedFiles.add(File(files.getString(index)))
                        }
                        val chunkCaption = if (chunkNo == 0) caption else ""
                        requireEngine().markUploading(path, url)
                        val albumCompatible = (0 until chunkMedia.length()).all {
                            val type = chunkMedia.getJSONObject(it).optString("type", "photo")
                            type == "photo" || type == "video"
                        }
                        if (selectedFiles.size == 1 || !albumCompatible) {
                            selectedFiles.forEachIndexed { index, file ->
                                val type = chunkMedia.getJSONObject(index).optString("type", "photo")
                                sendSingle(token, chat, file, type, if (index == 0) chunkCaption else "")
                            }
                        } else {
                            sendAlbum(token, chat, selectedFiles, chunkMedia, chunkCaption)
                        }
                        try {
                        requireEngine().markChunkSent(path, url, chunkNo, chunk.getString("signature"))
                    } catch (checkpointError: Throwable) {
                        requireEngine().markReview(path, url, "Telegram accepted the media batch, but the local SQLite checkpoint failed: ${checkpointError.message}")
                        throw ApiFailure("Telegram accepted the batch but SQLite could not record it; moved to Review.", true)
                    }
                        log("Telegram media batch ${chunkNo + 1} sent (${selectedFiles.size} item(s)).")
                    }

                    if (stopRequested) {
                        requireEngine().releaseProcessing(path, url)
                        log("Stopped at a safe checkpoint; link returned to pending.")
                        break
                    }
                    requireEngine().markDone(path, url)
                    log("Completed: $url")
                } catch (error: ApiFailure) {
                    if (error.uncertain) {
                        requireEngine().markReview(path, url, error.message ?: "Uncertain Telegram response")
                        log("Upload result is uncertain; moved to Review to avoid duplicate posts.")
                    } else if (stopRequested) {
                        requireEngine().releaseProcessing(path, url)
                        log("Stopped. Failed in-progress link returned to pending.")
                        break
                    } else {
                        handleRetry(path, url, error.message ?: "Telegram API error")
                    }
                } catch (error: Throwable) {
                    if (stopRequested) {
                        requireEngine().releaseProcessing(path, url)
                        log("Stopped. In-progress link returned to pending.")
                        break
                    }
                    handleRetry(path, url, error.message ?: error.javaClass.simpleName)
                }
                refreshBatches(path)
            }
            if (stopRequested) log("Upload stopped. The same database can be resumed.")
            else log("Queue finished.")
        } catch (error: Throwable) {
            log("Bulk upload could not start: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            running = false
            activity.runOnUiThread {
                setRunningUi(false)
                activity.stopService(Intent(activity, BulkUploadForegroundService::class.java))
                stopButton.text = "Stop"
                progress.progress = 0
                progressText.text = if (stopRequested) "Stopped — resumable" else "Upload idle"
            }
            refreshBatches(path)
        }
    }

    private fun handleRetry(path: String, url: String, reason: String) {
        val result = JSONObject(requireEngine().retryOrFail(path, url, reason))
        val attempts = result.optInt("attempts", 4)
        val state = result.optString("status", "failed")
        if (state == "pending") {
            val delay = when (attempts) {
                1 -> 5_000L
                2 -> 15_000L
                else -> 30_000L
            }
            log("Link failed (attempt $attempts/4). Retry in ${delay / 1000}s: $url")
            if (!stopRequested) Thread.sleep(delay)
        } else {
            log("Link marked failed after 4 attempts: $url")
        }
    }

    private fun verifyBotCanPost(token: String, chat: String) {
        val me = apiGet(token, "getMe")
        val userId = me.getJSONObject("result").getLong("id")
        val member = apiGet(token, "getChatMember", mapOf("chat_id" to chat, "user_id" to userId.toString()))
            .getJSONObject("result")
        val status = member.optString("status")
        if (status != "administrator" && status != "creator") {
            throw ApiFailure("The bot must be an administrator of the destination channel.")
        }
        if (status == "administrator" && member.has("can_post_messages") && !member.optBoolean("can_post_messages")) {
            throw ApiFailure("The bot is an administrator but does not have permission to post messages.")
        }
    }

    private fun apiGet(token: String, method: String, params: Map<String, String> = emptyMap()): JSONObject {
        val query = params.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        val url = baseUrlProvider() + "/bot" + token + "/" + method + if (query.isBlank()) "" else "?$query"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 30000
            useCaches = false
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(body)
            if (code !in 200..299 || !json.optBoolean("ok")) {
                throw ApiFailure(json.optString("description", "Telegram API returned HTTP $code"))
            }
            return json
        } catch (error: ApiFailure) {
            throw error
        } catch (error: Throwable) {
            throw ApiFailure("Could not reach Local Bot API: ${error.message ?: error.javaClass.simpleName}", true)
        } finally {
            connection.disconnect()
        }
    }

    private data class FilePart(val field: String, val file: File, val mime: String)

    private fun sendSingle(token: String, chat: String, file: File, mediaType: String, caption: String) {
        val (method, field, mime) = when (mediaType) {
            "video" -> Triple("sendVideo", "video", mediaMime(file, "video"))
            "audio" -> Triple("sendAudio", "audio", mediaMime(file, "audio"))
            "photo" -> Triple("sendPhoto", "photo", imageMime(file))
            else -> Triple("sendDocument", "document", mediaMime(file, "document"))
        }
        multipart(token, method, listOf("chat_id" to chat, "caption" to caption),
            listOf(FilePart(field, file, mime)))
    }

    private fun sendAlbum(token: String, chat: String, files: List<File>, media: JSONArray, caption: String) {
        val boundary = "----LocalBotApi${System.nanoTime()}"
        val mediaJson = JSONArray()
        for (i in files.indices) {
            val item = media.getJSONObject(i)
            val video = item.optString("type", if (item.optBoolean("is_video")) "video" else "photo") == "video"
            val entry = JSONObject()
                .put("type", if (video) "video" else "photo")
                .put("media", "attach://file$i")
            if (i == 0 && caption.isNotBlank()) entry.put("caption", caption)
            mediaJson.put(entry)
        }
        multipart(token, "sendMediaGroup",
            listOf("chat_id" to chat, "media" to mediaJson.toString()),
            files.mapIndexed { index, file ->
                val video = media.getJSONObject(index).optBoolean("is_video")
                FilePart("file$index", file, if (video) mediaMime(file, "video") else imageMime(file))
            }, boundary)
    }

    private fun multipart(
        token: String,
        method: String,
        fields: List<Pair<String, String>>,
        files: List<FilePart>,
        boundary: String = "----LocalBotApi${System.nanoTime()}"
    ) {
        val connection = (URL(baseUrlProvider() + "/bot" + token + "/" + method).openConnection() as HttpURLConnection)
        val crlf = "\r\n"
        val fieldParts = fields.map { (name, value) ->
            ("--$boundary$crlf" +
                "Content-Disposition: form-data; name=\"$name\"$crlf$crlf" +
                value + crlf).toByteArray(Charsets.UTF_8)
        }
        val fileHeaders = files.map { part ->
            ("--$boundary$crlf" +
                "Content-Disposition: form-data; name=\"${part.field}\"; filename=\"${part.file.name.replace("\"", "_")}\"$crlf" +
                "Content-Type: ${part.mime}$crlf$crlf").toByteArray(Charsets.UTF_8)
        }
        val ending = "--$boundary--$crlf".toByteArray(Charsets.UTF_8)
        val totalLength = fieldParts.sumOf { it.size.toLong() } +
            files.indices.sumOf { fileHeaders[it].size.toLong() + files[it].file.length() + crlf.toByteArray().size } +
            ending.size
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 20000
        connection.readTimeout = 120000
        connection.useCaches = false
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        connection.setFixedLengthStreamingMode(totalLength)
        try {
            connection.outputStream.use { raw ->
                val out = BufferedOutputStream(raw)
                var sent = 0L
                var nextStep = 1
                fun wrote(count: Int) {
                    sent += count
                    val percent = (sent * 100 / totalLength).toInt().coerceIn(0, 100)
                    if (percent >= nextStep) {
                        BulkUploadForegroundService.updateProgress(activity, "Uploading", 100, percent)
                        activity.runOnUiThread {
                            progress.progress = percent
                            progressText.text = "Uploading media · $percent%"
                        }
                        nextStep = percent + 1
                    }
                }
                fieldParts.forEach { out.write(it); wrote(it.size) }
                val buffer = ByteArray(64 * 1024)
                for (index in files.indices) {
                    out.write(fileHeaders[index]); wrote(fileHeaders[index].size)
                    BufferedInputStream(files[index].file.inputStream()).use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            wrote(count)
                        }
                    }
                    out.write(crlf.toByteArray())
                    wrote(crlf.toByteArray().size)
                }
                out.write(ending); wrote(ending.size)
                out.flush()
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(body)
            if (code !in 200..299 || !json.optBoolean("ok")) {
                throw ApiFailure(json.optString("description", "Telegram API rejected $method (HTTP $code)"))
            }
        } catch (error: ApiFailure) {
            throw error
        } catch (error: Throwable) {
            throw ApiFailure("Upload connection ended without a confirmed Telegram response: ${error.message ?: error.javaClass.simpleName}", true)
        } finally {
            connection.disconnect()
        }
    }

    private fun imageMime(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "heic", "heif" -> "image/heic"
        "gif" -> "image/gif"
        else -> "image/jpeg"
    }

    private fun mediaMime(file: File, type: String): String = when (type) {
        "video" -> when (file.extension.lowercase()) {
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }
        "audio" -> when (file.extension.lowercase()) {
            "m4a", "m4b" -> "audio/mp4"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "aac" -> "audio/aac"
            else -> "audio/mpeg"
        }
        else -> "application/octet-stream"
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun setRunningUi(active: Boolean) {
        activity.runOnUiThread {
            startButton.isEnabled = !active && selectedPath.isNotBlank()
            stopButton.isEnabled = active
            batchSpinner.isEnabled = !active
            deleteButton.isEnabled = !active && batches.firstOrNull { it.path == selectedPath }?.processed == true
            deleteCompletedButton.isEnabled = !active && batches.any { it.complete }
            reviewButton.isEnabled = !active && (batches.firstOrNull { it.path == selectedPath }?.review ?: 0) > 0
        }
    }

    private fun requestStop() {
        if (!running || stopRequested) return
        stopRequested = true
        stopButton.isEnabled = false
        stopButton.text = "Stopping…"
        log("Stop requested. The current network operation will finish at a safe checkpoint.")
    }

    private data class YtDlpRelease(
        val version: String,
        val wheelUrl: String,
        val sha256: String
    )

    private fun checkYtDlpUpdate() {
        io.execute {
            try {
                val installed = requireEngine().ytDlpVersion()
                val latest = fetchLatestYtDlpRelease()
                if (isNewerYtDlpVersion(latest.version, installed)) {
                    publishYtDlpUpdate("yt-dlp ${latest.version} is available (installed: ${installed})", true)
                } else {
                    publishYtDlpUpdate("", false)
                }
            } catch (_: Exception) {
                publishYtDlpUpdate("", false)
            }
        }
    }

    fun installYtDlpUpdate() {
        if (running) {
            publishYtDlpUpdate("Stop the active upload before updating yt-dlp.", false)
            return
        }
        io.execute {
            try {
                if (running) {
                    publishYtDlpUpdate("Stop the active upload before updating yt-dlp.", false)
                    return@execute
                }
                val activeEngine = requireEngine()
                val installed = activeEngine.ytDlpVersion()
                val release = fetchLatestYtDlpRelease()
                if (!isNewerYtDlpVersion(release.version, installed)) {
                    publishYtDlpUpdate("yt-dlp is already up to date (${installed}).", false)
                    return@execute
                }

                publishYtDlpUpdate("Downloading yt-dlp ${release.version}…", false)
                val updateRoot = File(activity.filesDir, "bulk-downloader/yt-dlp-updates")
                if (!updateRoot.exists() && !updateRoot.mkdirs()) {
                    throw IllegalStateException("Cannot create the private update directory")
                }
                val archive = File(updateRoot, "yt-dlp-${release.version}.whl.tmp")
                downloadAndVerifyWheel(release, archive)
                val temporaryDirectory = File(updateRoot, "${release.version}.tmp")
                val targetDirectory = File(updateRoot, release.version)
                temporaryDirectory.deleteRecursively()
                if (!temporaryDirectory.mkdirs()) throw IllegalStateException("Cannot prepare package directory")
                try {
                    extractWheelSafely(archive, temporaryDirectory)
                    if (!File(temporaryDirectory, "yt_dlp/__init__.py").isFile) {
                        throw IllegalStateException("Downloaded wheel does not contain yt-dlp")
                    }
                    targetDirectory.deleteRecursively()
                    if (!temporaryDirectory.renameTo(targetDirectory)) {
                        throw IllegalStateException("Could not finalize downloaded package")
                    }
                    val activated = activeEngine.installYtDlpPackage(targetDirectory.absolutePath, release.version)
                    archive.delete()
                    updateRoot.listFiles()?.filter {
                        it.isDirectory && it.name != release.version && !it.name.endsWith(".tmp")
                    }?.forEach { it.deleteRecursively() }
                    publishYtDlpUpdate("yt-dlp updated successfully to ${activated}.", false)
                    log("yt-dlp updated: ${installed} → ${activated}")
                } catch (error: Exception) {
                    temporaryDirectory.deleteRecursively()
                    throw error
                }
            } catch (error: Exception) {
                publishYtDlpUpdate("yt-dlp update failed: ${error.message ?: error.javaClass.simpleName}", false)
            }
        }
    }

    private fun publishYtDlpUpdate(message: String, canInstall: Boolean) {
        activity.runOnUiThread { onYtDlpUpdateState(message, canInstall) }
    }

    private fun fetchLatestYtDlpRelease(): YtDlpRelease {
        val connection = (URL("https://pypi.org/pypi/yt-dlp/json").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "LocalBotApiAndroid/yt-dlp-updater")
            useCaches = false
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("PyPI returned HTTP ${code}")
            val json = connection.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(json)
            val version = root.getJSONObject("info").getString("version")
            if (!version.matches(Regex("[0-9]+(\\.[0-9]+)*"))) {
                throw IllegalStateException("PyPI did not report a stable yt-dlp release")
            }
            val files = root.getJSONArray("urls")
            for (index in 0 until files.length()) {
                val item = files.getJSONObject(index)
                val filename = item.optString("filename")
                if (filename.endsWith("-py3-none-any.whl")) {
                    val digest = item.getJSONObject("digests").getString("sha256")
                    return YtDlpRelease(version, item.getString("url"), digest)
                }
            }
            throw IllegalStateException("PyPI did not publish a universal Python wheel")
        } finally {
            connection.disconnect()
        }
    }

    private fun isNewerYtDlpVersion(candidate: String, installed: String): Boolean {
        val candidateParts = candidate.split(".")
        val installedParts = installed.split(".")
        val count = maxOf(candidateParts.size, installedParts.size)
        for (index in 0 until count) {
            val left = candidateParts.getOrNull(index)?.toLongOrNull() ?: 0L
            val right = installedParts.getOrNull(index)?.toLongOrNull() ?: 0L
            if (left != right) return left > right
        }
        return false
    }

    private fun downloadAndVerifyWheel(release: YtDlpRelease, destination: File) {
        val connection = (URL(release.wheelUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "LocalBotApiAndroid/yt-dlp-updater")
            useCaches = false
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Wheel download returned HTTP ${code}")
            val length = connection.contentLengthLong
            if (length > 30L * 1024L * 1024L) throw IllegalStateException("Unexpectedly large yt-dlp wheel")
            connection.inputStream.use { input ->
                destination.outputStream().buffered().use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(destination.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (!digest.equals(release.sha256, ignoreCase = true)) {
            destination.delete()
            throw IllegalStateException("Downloaded wheel failed SHA-256 verification")
        }
    }

    private fun extractWheelSafely(archive: File, destination: File) {
        val root = destination.canonicalFile
        java.util.zip.ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = File(destination, entry.name)
                val canonical = output.canonicalFile
                if (canonical != root && !canonical.path.startsWith(root.path + File.separator)) {
                    throw IllegalStateException("Invalid path inside yt-dlp wheel")
                }
                if (entry.isDirectory) {
                    if (!output.exists() && !output.mkdirs()) throw IllegalStateException("Could not create package folder")
                } else {
                    output.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IllegalStateException("Could not create package folder") }
                    output.outputStream().buffered().use { zip.copyTo(it) }
                }
                zip.closeEntry()
            }
        }
    }

    private fun requireEngine(): PythonBulkEngine =
        engine ?: throw IllegalStateException("Python engine is not ready yet.")

    private fun log(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        activity.runOnUiThread {
            logs.append("$stamp $message\n")
            val lines = logs.toString().split("\n")
            if (lines.size > 160) {
                logs.setLength(0)
                logs.append(lines.takeLast(150).joinToString("\n"))
            }
            logText.text = logs.toString()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
