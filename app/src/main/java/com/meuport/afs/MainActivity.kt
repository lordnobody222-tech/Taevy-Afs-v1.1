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
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            val rawId = resources.getIdentifier("fundo_taevy", "raw", packageName)
            if (rawId != 0) {
                setVideoURI(Uri.parse("android.resource://$packageName/$rawId"))
                setOnPreparedListener { mp: MediaPlayer ->
                    mp.isLooping = true
                    mp.setVolume(0f, 0f)
                    start()
                }
            }
        }
        bgVideoView = videoView

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#88000000"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 32, 32, 20)
            setBackgroundColor(Color.parseColor("#CC000000"))
        }

        val badgeTy = TextView(this).apply {
            text = "TY"
            setTextColor(greenBright)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(greenDark)
                cornerRadius = 18f
                setStroke(2, greenBright)
            }
            layoutParams = LinearLayout.LayoutParams(104, 104).apply {
                rightMargin = 24
            }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvAppName = TextView(this).apply {
            text = "Taevy AFS"
            setTextColor(Color.WHITE)
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
        }

        val tvVersion = TextView(this).apply {
            text = "v1.1"
            setTextColor(greenBright)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setPadding(16, 4, 16, 4)
            background = GradientDrawable().apply {
                setColor(greenDark)
                cornerRadius = 12f
                setStroke(1, greenBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = 14
            }
        }

        titleRow.addView(tvAppName)
        titleRow.addView(tvVersion)

        val tvSubtitle = TextView(this).apply {
            text = "Gerenciador & Editor AFS"
            setTextColor(Color.parseColor("#86A38F"))
            textSize = 12f
        }

        titleCol.addView(titleRow)
        titleCol.addView(tvSubtitle)

        val btnSettings = TextView(this).apply {
            text = "⚙"
            setTextColor(greenBright)
            textSize = 22f
            setPadding(20, 12, 12, 12)
            setOnClickListener { showAppSettingsMenu() }
        }

        header.addView(badgeTy)
        header.addView(titleCol)
        header.addView(btnSettings)

        val pathBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 24, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D906110A"))
                setStroke(2, greenBorder)
            }
        }

        val btnUp = TextView(this).apply {
            text = "◀"
            setTextColor(greenBright)
            textSize = 16f
            setPadding(16, 8, 24, 8)
            setOnClickListener { navigateUp() }
        }

        tvPathHeader = TextView(this).apply {
            setTextColor(Color.parseColor("#D1FAE5"))
            textSize = 13f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        pathBar.addView(btnUp)
        pathBar.addView(tvPathHeader)

        listView = ListView(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            dividerHeight = 1
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        miniProgressBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 24, 32, 24)
            visibility = View.GONE
            background = makeGreenGradientDrawable()
            setOnClickListener {
                progressDialog?.show()
                visibility = View.GONE
            }
        }

        tvMiniProgress = TextView(this).apply {
            text = "Tarefa em segundo plano... (Toque para abrir)"
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        }
        miniProgressBar.addView(tvMiniProgress)

        mainColumn.addView(header)
        mainColumn.addView(pathBar)
        mainColumn.addView(listView)
        mainColumn.addView(miniProgressBar)

        val fabContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(28, 28, 36, 48)
            }
        }

        fabMenuPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 20
            }
        }

        val row7z = createFabActionRow("Criar Arquivo 7z", "7z") {
            setFabExpanded(false)
            showCreateArchiveDialog()
        }
        val rowFolder = createFabActionRow("Criar Pasta", "📁") {
            setFabExpanded(false)
            showCreateFolderDialog()
        }
        val rowFile = createFabActionRow("Criar Arquivo", "📄") {
            setFabExpanded(false)
            showCreateFileDialog()
        }

        fabMenuPanel.addView(row7z)
        fabMenuPanel.addView(rowFolder)
        fabMenuPanel.addView(rowFile)

        btnFabToggle = Button(this).apply {
            text = "+"
            setTextColor(Color.WHITE)
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(greenPrimary)
                setStroke(3, greenBright)
            }
            layoutParams = LinearLayout.LayoutParams(148, 148)
            setOnClickListener {
                setFabExpanded(!isFabExpanded)
            }
        }

        fabContainer.addView(fabMenuPanel)
        fabContainer.addView(btnFabToggle)

        rootFrame.addView(videoView)
        rootFrame.addView(mainColumn)
        rootFrame.addView(fabContainer)

        setContentView(rootFrame)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFabExpanded) {
                    setFabExpanded(false)
                } else {
                    navigateUp()
                }
            }
        })

        refreshListing()
    }

    override fun onResume() {
        super.onResume()
        bgVideoView?.start()
        refreshListing()
    }

    override fun onPause() {
        super.onPause()
        bgVideoView?.pause()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun requestStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }
    }

    private fun makeGreenGradientDrawable(): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(greenDark, greenPrimary)
        ).apply {
            cornerRadius = 16f
            setStroke(2, greenBright)
        }
    }

    private fun createFabActionRow(label: String, badge: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 14
            }
            setOnClickListener { onClick() }

            val tvLabel = TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(20, 10, 20, 10)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E606110A"))
                    cornerRadius = 14f
                    setStroke(1, greenBorder)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    rightMargin = 12
                }
            }

            val tvBadge = TextView(this@MainActivity).apply {
                text = badge
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(greenDark)
                    setStroke(2, greenBright)
                }
                layoutParams = LinearLayout.LayoutParams(104, 104)
            }

            addView(tvLabel)
            addView(tvBadge)
        }
    }

    private fun setFabExpanded(expanded: Boolean) {
        isFabExpanded = expanded
        fabMenuPanel.visibility = if (expanded) View.VISIBLE else View.GONE
        btnFabToggle.text = if (expanded) "×" else "+"
    }

    private fun navigateUp() {
        val archive = viewingArchive
        if (archive != null) {
            viewingArchive = null
            viewingAfsFile = null
            refreshListing()
            return
        }
        val parent = currentDir.parentFile
        if (parent != null && parent.canRead()) {
            currentDir = parent
            refreshListing()
        } else {
            finish()
        }
    }

    private fun refreshListing() {
        val archive = viewingArchive
        if (archive != null) {
            tvPathHeader.text = archive.file.absolutePath
            val items = archive.entries.map { entry ->
                "${entry.name}  (${formatSize(entry.size)})"
            }
            listView.adapter = createDarkAdapter(items)
            listView.setOnItemClickListener { _, _, position, _ ->
                val entry = archive.entries.getOrNull(position) ?: return@setOnItemClickListener
                val outFile = File(currentDir, entry.name)
                startExtractSingleEntryTask(archive, entry, outFile)
            }
            listView.setOnItemLongClickListener { _, _, position, _ ->
                val entry = archive.entries.getOrNull(position) ?: return@setOnItemLongClickListener true
                showEntryOptionsDialog(archive, entry)
                true
            }
            return
        }

        tvPathHeader.text = currentDir.absolutePath
        val files = currentDir.listFiles()?.sortedWith(
            compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.getDefault()) }
        ) ?: emptyList()

        val displayNames = files.map { f ->
            if (f.isDirectory) "📁 ${f.name}" else "📄 ${f.name} (${formatSize(f.length())})"
        }

        listView.adapter = createDarkAdapter(displayNames)
        listView.setOnItemClickListener { _, _, position, _ ->
            val target = files.getOrNull(position) ?: return@setOnItemClickListener
            if (target.isDirectory) {
                currentDir = target
                refreshListing()
            } else if (target.name.lowercase(Locale.getDefault()).endsWith(".afs") ||
                target.name.lowercase(Locale.getDefault()).endsWith(".img")
            ) {
                openAfsArchive(target)
            } else {
                toast("Selecionado: ${target.name}")
            }
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val target = files.getOrNull(position) ?: return@setOnItemLongClickListener true
            showFileOptionsDialog(target)
            true
        }
    }

    private fun createDarkAdapter(items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                if (view is TextView) {
                    view.setTextColor(Color.parseColor("#E5E7EB"))
                    view.textSize = 14f
                    view.setBackgroundColor(Color.parseColor("#99050A07"))
                }
                return view
            }
        }
    }

    private fun openAfsArchive(file: File) {
        val archive = AfsArchive.open(file)
        if (archive.entries.isEmpty()) {
            toast("Nenhum cabeçalho AFS válido detetado em ${file.name}.")
            return
        }
        viewingArchive = archive
        viewingAfsFile = file
        refreshListing()
        toast("${archive.entries.size} entradas encontradas.")
    }

    private fun showFileOptionsDialog(file: File) {
        val options = mutableListOf("Renomear", "Apagar", "Copiar", "Mover")
        if (file.isDirectory) {
            options.add("Reconstruir AFS a partir desta pasta")
        } else {
            options.add("Extrair para esta pasta")
            options.add("Extrair e escolher pasta")
        }
        if (clipboardItem != null && file.isDirectory) {
            options.add("Colar aqui")
        }

        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Renomear" -> showRenameDialog(file)
                    "Apagar" -> {
                        if (file.deleteRecursively()) {
                            toast("Apagado com sucesso.")
                            refreshListing()
                        } else {
                            toast("Falha ao apagar.")
                        }
                    }
                    "Copiar" -> {
                        clipboardItem = ClipboardItem(file, ClipboardMode.COPY)
                        toast("Copiado para área de transferência.")
                    }
                    "Mover" -> {
                        clipboardItem = ClipboardItem(file, ClipboardMode.MOVE)
                        toast("Marcado para mover.")
                    }
                    "Colar aqui" -> pasteInto(file)
                    "Extrair para esta pasta" -> startExtractTask(file, currentDir)
                    "Extrair e escolher pasta" -> {
                        pendingExtractAfs = file
                        folderPickerLauncher.launch(null)
                    }
                    "Reconstruir AFS a partir desta pasta" -> {
                        pendingRebuildDir = file
                        refAfsPickerLauncher.launch(arrayOf("*/*"))
                    }
                }
            }
            .show()
    }

    private fun showEntryOptionsDialog(archive: AfsArchive, entry: AfsEntry) {
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setItems(arrayOf("Extrair para pasta atual (${currentDir.name})")) { _, _ ->
                startExtractSingleEntryTask(archive, entry, File(currentDir, entry.name))
            }
            .show()
    }

    private fun pasteInto(destDir: File) {
        val clip = clipboardItem ?: return
        val target = File(destDir, clip.sourceFile.name)
        if (clip.sourceFile.absolutePath == target.absolutePath) return

        val ok = try {
            if (clip.mode == ClipboardMode.COPY) {
                clip.sourceFile.copyRecursively(target, overwrite = true)
            } else {
                val moved = clip.sourceFile.renameTo(target)
                if (!moved) {
                    clip.sourceFile.copyRecursively(target, overwrite = true) && clip.sourceFile.deleteRecursively()
                } else {
                    true
                }
            }
        } catch (_: Exception) {
            false
        }

        if (ok) {
            if (clip.mode == ClipboardMode.MOVE) clipboardItem = null
            toast("Concluído.")
            refreshListing()
        } else {
            toast("Erro na operação.")
        }
    }

    private fun showCreateFolderDialog() {
        val input = EditText(this).apply { hint = "Nome da pasta" }
        AlertDialog.Builder(this)
            .setTitle("Criar Pasta")
            .setView(input)
            .setPositiveButton("Criar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val dir = File(currentDir, name)
                    if (dir.mkdirs() || dir.exists()) {
                        refreshListing()
                        toast("Pasta criada.")
                    } else {
                        toast("Não foi possível criar a pasta.")
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showCreateFileDialog() {
        val input = EditText(this).apply { hint = "Nome do ficheiro (ex: nota.txt)" }
        AlertDialog.Builder(this)
            .setTitle("Criar Arquivo")
            .setView(input)
            .setPositiveButton("Criar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val f = File(currentDir, name)
                    if (f.createNewFile() || f.exists()) {
                        refreshListing()
                        toast("Ficheiro criado.")
                    } else {
                        toast("Não foi possível criar o ficheiro.")
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showCreateArchiveDialog() {
        val input = EditText(this).apply { hint = "Nome do arquivo (ex: pacote.7z)" }
        AlertDialog.Builder(this)
            .setTitle("Criar Arquivo 7z")
            .setView(input)
            .setPositiveButton("Criar") { _, _ ->
                val rawName = input.text.toString().trim()
                if (rawName.isNotEmpty()) {
                    val fileName = if (rawName.endsWith(".7z")) rawName else "$rawName.7z"
                    val outFile = File(currentDir, fileName)
                    outFile.writeBytes(ByteArray(0))
                    refreshListing()
                    toast("Criado ${outFile.name}")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showRenameDialog(target: File) {
        val input = EditText(this).apply { setText(target.name) }
        AlertDialog.Builder(this)
            .setTitle("Renomear")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != target.name) {
                    val dest = File(target.parentFile, newName)
                    if (target.renameTo(dest)) {
                        refreshListing()
                        toast("Renomeado.")
                    } else {
                        toast("Falha ao renomear.")
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showAppSettingsMenu() {
        AlertDialog.Builder(this)
            .setTitle("Taevy AFS v1.1")
            .setItems(arrayOf("Ir para armazenamento interno", "Permissão de ficheiros")) { _, which ->
                when (which) {
                    0 -> {
                        viewingArchive = null
                        viewingAfsFile = null
                        currentDir = Environment.getExternalStorageDirectory()
                        refreshListing()
                    }
                    1 -> requestStoragePermissionIfNeeded()
                }
            }
            .show()
    }

    private fun resolveFolderPath(treeUri: Uri): String? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val split = docId.split(":")
            val type = split.firstOrNull() ?: return null
            val relPath = if (split.size > 1) split[1] else ""
            val baseDir = if (type.equals("primary", ignoreCase = true)) {
                Environment.getExternalStorageDirectory()
            } else {
                File("/storage/$type")
            }
            val full = if (relPath.isBlank()) baseDir else File(baseDir, relPath)
            full.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun copyUriToTemp(uri: Uri): File? {
        return try {
            val tempFile = File(cacheDir, "ref_${System.currentTimeMillis()}.afs")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            tempFile
        } catch (_: Exception) {
            null
        }
    }

    private fun startExtractSingleEntryTask(archive: AfsArchive, entry: AfsEntry, outFile: File) {
        if (isTaskRunning) {
            toast("Já existe uma tarefa em execução.")
            return
        }
        showProgressDialog("A extrair ${entry.name}", archive.file.name)
        thread(start = true) {
            try {
                archive.extractEntry(entry, outFile, cancelFlag)
                runOnUiThread {
                    hideProgressDialog()
                    refreshListing()
                    toast("Extraído: ${outFile.name}")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgressDialog()
                    toast("Erro: ${e.message}")
                }
            }
        }
    }

    private fun startExtractTask(afsFile: File, destDir: File) {
        if (isTaskRunning) {
            toast("Já existe uma tarefa em execução.")
            return
        }
        val archive = AfsArchive.open(afsFile)
        if (archive.entries.isEmpty()) {
            toast("Sem entradas AFS válidas.")
            return
        }
        val outFolder = File(destDir, "${afsFile.nameWithoutExtension}_extraido")
        outFolder.mkdirs()

        showProgressDialog("A extrair ${afsFile.name}", outFolder.absolutePath)
        thread(start = true) {
            val total = archive.entries.size
            for ((idx, entry) in archive.entries.withIndex()) {
                if (cancelFlag.get()) break
                archive.extractEntry(entry, File(outFolder, entry.name), cancelFlag)
                val pct = (((idx + 1) * 100f) / total).toInt()
                runOnUiThread {
                    updateProgress(pct, entry.name)
                }
            }
            runOnUiThread {
                hideProgressDialog()
                refreshListing()
                toast(if (cancelFlag.get()) "Extração cancelada." else "Extração concluída.")
            }
        }
    }

    private fun startRebuildTask(refAfs: File, sourceDir: File) {
        if (isTaskRunning) {
            toast("Já existe uma tarefa em execução.")
            return
        }
        val archive = AfsArchive.open(refAfs)
        if (archive.entries.isEmpty()) {
            toast("AFS de referência inválido.")
            return
        }
        val outFile = File(currentDir, "${sourceDir.name}_reconstruido.afs")
        showProgressDialog("A reconstruir AFS", outFile.name)

        thread(start = true) {
            try {
                val total = archive.entries.size
                val headerSize = 8L + total.toLong() * 8L
                val offsets = LongArray(total)
                val sizes = LongArray(total)
                var cursor = headerSize

                for (i in 0 until total) {
                    if (cancelFlag.get()) break
                    val expectedName = archive.entries[i].name
                    val candidate = File(sourceDir, expectedName)
                    val dataSize = if (candidate.exists() && candidate.isFile) {
                        candidate.length()
                    } else {
                        archive.entries[i].size
                    }
                    offsets[i] = cursor
                    sizes[i] = dataSize
                    cursor += dataSize
                }

                FileOutputStream(outFile).use { fos ->
                    fos.write("AFS\u0000".toByteArray(StandardCharsets.US_ASCII))
                    fos.write(intToLE(total))
                    for (i in 0 until total) {
                        fos.write(intToLE(offsets[i].toInt()))
                        fos.write(intToLE(sizes[i].toInt()))
                    }

                    val buffer = ByteArray(64 * 1024)
                    for (i in 0 until total) {
                        if (cancelFlag.get()) break
                        val expectedName = archive.entries[i].name
                        val candidate = File(sourceDir, expectedName)
                        if (candidate.exists() && candidate.isFile) {
                            FileInputStream(candidate).use { fis ->
                                while (true) {
                                    val r = fis.read(buffer)
                                    if (r <= 0) break
                                    fos.write(buffer, 0, r)
                                }
                            }
                        } else {
                            val tempEntryFile = File(cacheDir, "fallback_$i.bin")
                            archive.extractEntry(archive.entries[i], tempEntryFile, cancelFlag)
                            FileInputStream(tempEntryFile).use { fis ->
                                while (true) {
                                    val r = fis.read(buffer)
                                    if (r <= 0) break
                                    fos.write(buffer, 0, r)
                                }
                            }
                            tempEntryFile.delete()
                        }
                        val pct = (((i + 1) * 100f) / total).toInt()
                        runOnUiThread {
                            updateProgress(pct, expectedName)
                        }
                    }
                }

                runOnUiThread {
                    hideProgressDialog()
                    refreshListing()
                    toast(if (cancelFlag.get()) "Reconstrução cancelada." else "AFS criado: ${outFile.name}")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgressDialog()
                    toast("Erro ao reconstruir: ${e.message}")
                }
            }
        }
    }

    private fun intToLE(value: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }

    private fun showProgressDialog(title: String, subtitle: String) {
        cancelFlag.set(false)
        isTaskRunning = true
        miniProgressBar.visibility = View.GONE

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 20)
            setBackgroundColor(Color.parseColor("#0A120D"))
        }

        val tView = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
        }
        val sView = TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 12f
        }
        val pBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val pctView = TextView(this).apply {
            text = "0%"
            setTextColor(greenBright)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        }

        container.addView(tView)
        container.addView(sView)
        container.addView(pBar)
        container.addView(pctView)

        tvDialogTitle = tView
        tvDialogSub = sView
        progressBarWidget = pBar
        tvPercent = pctView

        progressDialog = AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("Ocultar") { _, _ ->
                progressDialog?.dismiss()
                if (isTaskRunning) {
                    miniProgressBar.visibility = View.VISIBLE
                }
            }
            .setNegativeButton("Cancelar") { _, _ ->
                cancelFlag.set(true)
            }
            .create().apply {
                show()
            }
    }

    private fun updateProgress(percent: Int, currentName: String) {
        progressBarWidget?.progress = percent
        tvPercent?.text = "$percent%"
        tvDialogSub?.text = currentName
        tvMiniProgress.text = "${titleOrDefault()} — $percent% (Toque para abrir)"
    }

    private fun titleOrDefault(): String = tvDialogTitle?.text?.toString() ?: "A processar"

    private fun hideProgressDialog() {
        isTaskRunning = false
        miniProgressBar.visibility = View.GONE
        progressDialog?.dismiss()
        progressDialog = null
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}