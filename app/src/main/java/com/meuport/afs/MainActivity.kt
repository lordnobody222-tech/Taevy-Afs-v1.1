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
