package com.meuport.afs

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class AfsEntry(
    val index: Int,
    val name: String,
    val offset: Long,
    val size: Long
)

class AfsArchive(val file: File, val entries: List<AfsEntry>) {
    companion object {
        fun open(file: File): AfsArchive {
            if (!file.exists() || file.length() < 8L) {
                return AfsArchive(file, emptyList())
            }
            RandomAccessFileCompat(file).use { raf ->
                val magicBytes = ByteArray(4)
                raf.readFully(magicBytes)
                val magic = String(magicBytes, StandardCharsets.US_ASCII)
                val count = raf.readIntLE()
                if (magic != "AFS\u0000" || count <= 0 || count > 200000) {
                    return AfsArchive(file, emptyList())
                }
                val tableSize = count.toLong() * 8L
                if (file.length() < 8L + tableSize) {
                    return AfsArchive(file, emptyList())
                }
                val list = ArrayList<AfsEntry>(count)
                for (i in 0 until count) {
                    val offset = raf.readIntLE().toLong() and 0xFFFFFFFFL
                    val size = raf.readIntLE().toLong() and 0xFFFFFFFFL
                    val safeSize = if (offset + size <= file.length()) size else 0L
                    list.add(
                        AfsEntry(
                            index = i,
                            name = "unnamed_$i.bin",
                            offset = offset,
                            size = safeSize
                        )
                    )
                }
                return AfsArchive(file, list)
            }
        }
    }

    private class RandomAccessFileCompat(val file: File) : AutoCloseable {
        private val raf = java.io.RandomAccessFile(file, "r")
        fun readFully(b: ByteArray) = raf.readFully(b)
        fun readIntLE(): Int {
            val buf = ByteArray(4)
            raf.readFully(buf)
            return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int
        }
        fun seek(pos: Long) = raf.seek(pos)
        fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
        override fun close() = raf.close()
    }

    fun extractEntry(entry: AfsEntry, outFile: File, cancelFlag: AtomicBoolean? = null) {
        if (entry.size <= 0L) {
            outFile.parentFile?.mkdirs()
            outFile.writeBytes(ByteArray(0))
            return
        }
        outFile.parentFile?.mkdirs()
        RandomAccessFileCompat(file).use { raf ->
            raf.seek(entry.offset)
            FileOutputStream(outFile).use { out ->
                val buffer = ByteArray(64 * 1024)
                var remaining = entry.size
                while (remaining > 0L) {
                    if (cancelFlag?.get() == true) break
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    remaining -= read.toLong()
                }
            }
        }
    }
}

class MainActivity : AppCompatActivity() {

    private enum class ClipboardMode { COPY, MOVE }

    private data class ClipboardItem(
        val sourceFile: File,
        val mode: ClipboardMode
    )

    private var currentDir: File = Environment.getExternalStorageDirectory()
    private var viewingArchive: AfsArchive? = null
    private var viewingAfsFile: File? = null
    private var clipboardItem: ClipboardItem? = null

    private var bgVideoView: VideoView? = null
    private lateinit var tvPathHeader: TextView
    private lateinit var listView: ListView
    private lateinit var miniProgressBar: LinearLayout
    private lateinit var tvMiniProgress: TextView
    private lateinit var fabMenuPanel: LinearLayout
    private lateinit var btnFabToggle: Button

    private var isFabExpanded = false

    private var progressDialog: AlertDialog? = null
    private var tvDialogTitle: TextView? = null
    private var tvDialogSub: TextView? = null
    private var progressBarWidget: ProgressBar? = null
    private var tvPercent: TextView? = null
    private var cancelFlag = AtomicBoolean(false)
    private var isTaskRunning = false

    private var pendingExtractAfs: File? = null
    private var pendingRebuildDir: File? = null

    private val greenPrimary = Color.parseColor("#16A34A")
    private val greenBright = Color.parseColor("#22C55E")
    private val greenDark = Color.parseColor("#071A0E")
    private val greenBorder = Color.parseColor("#15803D")

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri == null) return@registerForActivityResult
        val destPath: String? = resolveFolderPath(treeUri)
        val afs = pendingExtractAfs
        pendingExtractAfs = null
        if (!destPath.isNullOrBlank() && afs != null) {
            startExtractTask(afs, File(destPath))
        } else {
            toast("Não foi possível aceder à pasta escolhida.")
        }
    }

    private val refAfsPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val srcDir = pendingRebuildDir
        pendingRebuildDir = null
        if (srcDir != null) {
            val refFile = copyUriToTemp(uri)
            if (refFile != null) {
                startRebuildTask(refFile, srcDir)
            } else {
                toast("Não foi possível copiar o ficheiro AFS de referência.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestStoragePermissionIfNeeded()

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val videoView = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
