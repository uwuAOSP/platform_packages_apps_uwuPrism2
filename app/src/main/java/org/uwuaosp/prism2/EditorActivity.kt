/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.*
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.uwuaosp.prism2.EditorCanvas.Tool

class EditorActivity : ComponentActivity() {
    private val ioWorker = Executors.newSingleThreadExecutor()
    private val ocrWorker = Executors.newSingleThreadExecutor()
    private val ocr = PaddleOcr()
    private var ocrTask: Future<*>? = null
    private val picker = registerForActivityResult(PickVisualMedia()) { it?.let(::load) }
    private lateinit var canvas: EditorCanvas
    private lateinit var sheetBackdrop: SheetBackdrop
    private var state by mutableStateOf(EditorState())
    private var sheetStyle by mutableStateOf(LauncherSheetStyle(null, null))
    private var generation = 0
    private var sourceUri: Uri? = null
    private var launchedForEdit = false
    private var alreadySaved = false
    private var finishOnDiscard = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        window.isNavigationBarContrastEnforced = false
        sheetBackdrop = SheetBackdrop(this)
        sheetStyle = LauncherSheetStyle.read(this)
        canvas = EditorCanvas(this).apply {
            changed = Runnable(::edited)
            stickerSelectionChanged = Runnable {
                state = state.copy(textSelectionRevision = state.textSelectionRevision + 1)
            }
            cropChanged = java.util.function.BiConsumer(::updateCropTint)
            copyOcrText = java.util.function.Consumer(::copy)
            textRequested = java.util.function.Consumer { state = state.copy(textInput = it) }
        }
        launchedForEdit = intent.action == Intent.ACTION_EDIT
        setContent {
            PrismTheme {
                EditorScreen(
                    state = state,
                    canvas = canvas,
                    sheetStyle = sheetStyle,
                    launchedForEdit = launchedForEdit,
                    sheetBoundsChanged = sheetBackdrop::update,
                    dismissHome = ::finish,
                    confirmEditorDismiss = ::confirmEditorDismiss,
                    pick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    setWorkspace = ::setWorkspace,
                    undo = canvas::undo,
                    redo = canvas::redo,
                    save = { save(shareAfter = false) },
                    saveAndShare = ::saveAndShare,
                    close = ::close,
                    dismissClose = { state = state.copy(confirmClose = false) },
                    discard = {
                        if (finishOnDiscard) state = state.copy(confirmClose = false, closing = true)
                        else closeImage()
                    },
                    recognize = ::recognize,
                    copyAllOcr = {
                        val all = state.lines.joinToString("\n") { it.text() }
                        if (all.isNotEmpty()) copy(all)
                    },
                    changeText = ::changeText,
                    finishText = canvas::finishStickerText,
                )
            }
        }
        if (launchedForEdit) {
            val data = intent.data
            if (data != null) load(data) else finish()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        sheetStyle = LauncherSheetStyle.read(this)
    }

    override fun onStart() {
        super.onStart()
        sheetBackdrop.start()
    }

    override fun onStop() {
        sheetBackdrop.stop()
        super.onStop()
    }

    private fun updateCropTint(bitmap: Bitmap, bounds: Rect) {
        val ticket = generation
        val copy = Rect(bounds)
        ioWorker.execute {
            val tint = ImageTint.pick(bitmap, copy)
            runOnUiThread {
                if (!isDestroyed && ticket == generation) {
                    state = state.copy(imageTint = tint)
                }
            }
        }
    }

    private fun load(uri: Uri) {
        if (state.loading) return
        if (uri.scheme != "content") {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            if (launchedForEdit && !state.hasImage) finish()
            return
        }
        ocrTask?.cancel(true)
        state = state.copy(loading = true)
        ioWorker.execute {
            val result = runCatching {
                val image = ImageFiles.read(contentResolver, uri)
                image to ImageTint.pick(image, null)
            }
            runOnUiThread {
                if (isDestroyed) {
                    result.getOrNull()?.first?.recycle()
                    return@runOnUiThread
                }
                result.onSuccess { (image, tint) ->
                    sourceUri = uri
                    alreadySaved = false
                    generation++
                    canvas.setImage(image)
                    canvas.setTool(Tool.IDLE)
                    state = EditorState(hasImage = true, imageTint = tint)
                }.onFailure {
                    state = state.copy(loading = false)
                    Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
                    if (launchedForEdit && !state.hasImage) finish()
                }
            }
        }
    }

    private fun close() {
        finishOnDiscard = false
        if (state.canUndo && !alreadySaved) state = state.copy(confirmClose = true)
        else closeImage()
    }

    private fun confirmEditorDismiss(): Boolean {
        if (state.canUndo && !alreadySaved) {
            finishOnDiscard = true
            state = state.copy(confirmClose = true)
            return false
        }
        return true
    }

    private fun closeImage() {
        generation++
        ocrTask?.cancel(true)
        if (launchedForEdit) {
            state = state.copy(confirmClose = false, closing = true)
            return
        }
        sourceUri = null
        canvas.clearImage()
        state = EditorState()
    }

    private fun edited() {
        generation++
        ocrTask?.cancel(true)
        alreadySaved = false
        canvas.setLines(emptyList())
        state = state.copy(
            canUndo = canvas.canUndo(), canRedo = canvas.canRedo(), lines = emptyList(),
            recognition = Recognition.IDLE,
        )
    }

    private fun setWorkspace(tool: Tool?) {
        if (state.workspace == tool) return
        if (state.workspace == Tool.TEXT) canvas.finishStickerText()
        state = state.copy(workspace = tool)
        canvas.setTool(tool ?: Tool.IDLE)
        if (tool == Tool.TEXT) canvas.openTextWorkspace()
        if (tool == Tool.OCR && state.recognition == Recognition.IDLE) recognize()
    }

    private fun recognize() {
        if (!state.hasImage || state.recognition == Recognition.RUNNING) return
        val ticket = generation
        val snapshot = canvas.render()
        state = state.copy(recognition = Recognition.RUNNING)
        ocrTask?.cancel(true)
        ocrTask = ocrWorker.submit {
            val result = try {
                runCatching { ocr.recognize(assets, snapshot) }
            } finally {
                snapshot.recycle()
            }
            runOnUiThread {
                if (isDestroyed || ticket != generation) return@runOnUiThread
                result.onSuccess { output ->
                    val lines = canvas.toImageCoordinates(output)
                    canvas.setLines(lines)
                    state = state.copy(lines = lines, recognition = Recognition.DONE)
                }.onFailure {
                    if (it !is InterruptedException) {
                        Log.e("Prism2", "OCR failed", it)
                        state = state.copy(recognition = Recognition.FAILED)
                    }
                }
            }
        }
    }

    private fun changeText(text: String) {
        state = state.copy(textInput = text)
        canvas.previewStickerText(text)
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
    }

    private fun saveAndShare() {
        val existing = sourceUri
        if ((!state.canUndo || alreadySaved) && existing != null) {
            share(existing)
            return
        }
        save(shareAfter = true)
    }

    private fun save(shareAfter: Boolean = false) {
        if (state.saving || !state.hasImage) return
        if (!shareAfter && (!state.canUndo || alreadySaved)) {
            sourceUri?.let { setResult(RESULT_OK, Intent().setData(it)) }
            state = state.copy(closing = true)
            return
        }
        val ticket = generation
        val target = sourceUri
        val snapshot = canvas.render()
        state = state.copy(saving = true)
        ioWorker.execute {
            val result = try {
                runCatching { ImageFiles.overwriteOrWrite(contentResolver, target, snapshot) }
            } finally {
                snapshot.recycle()
            }
            runOnUiThread {
                if (isDestroyed || !state.hasImage) return@runOnUiThread
                val uri = result.getOrNull()
                if (uri == null) {
                    state = state.copy(saving = false)
                    Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                sourceUri = uri
                if (ticket == generation) alreadySaved = true
                setResult(RESULT_OK, Intent().setData(uri))
                if (shareAfter) {
                    state = state.copy(saving = false)
                    share(uri)
                } else {
                    state = state.copy(saving = false, closing = true)
                }
            }
        }
    }

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    override fun onDestroy() {
        ocrTask?.cancel(true)
        ocrWorker.execute(ocr::close)
        ocrWorker.shutdown()
        ioWorker.shutdown()
        super.onDestroy()
    }
}

internal enum class Recognition { IDLE, RUNNING, DONE, FAILED }

internal data class EditorState(
    val hasImage: Boolean = false,
    val imageTint: Int? = null,
    val loading: Boolean = false,
    val closing: Boolean = false,
    val workspace: Tool? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val saving: Boolean = false,
    val confirmClose: Boolean = false,
    val recognition: Recognition = Recognition.IDLE,
    val lines: List<PaddleOcr.Line> = emptyList(),
    val textInput: String? = null,
    val textSelectionRevision: Int = 0,
)
