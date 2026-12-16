package com.meuport.afs

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

enum class HeaderMagicType { AFS_00, AFS_20 }
enum class AttributesInfoType { NoAttributes, InfoAtBeginning, InfoAtEnd }

enum class EmbeddedMediaKind(val extension: String, val label: String) {
    PNG(".png", "Imagem PNG"),
    DDS(".dds", "Textura DDS"),
    WAV(".wav", "Áudio WAV"),
    OGG(".ogg", "Áudio OGG"),
    MP3(".mp3", "Áudio MP3"),
    UNKNOWN(".bin", "Binário bruto (.bin)")
}

data class PatchEntryMapping(
    val customName: String,
    val variant: String? = null
)

data class AfsEntryInfo(
    val index: Int,
    val offset: Long,
    val size: Long,
    val name: String,
    val sanitizedName: String,
    val variantTag: String? = null,
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val second: Int,
    val customData: Long
) {
    val isNull: Boolean get() = offset == 0L
}

object AfsUtils {
    fun pad(value: Long, alignment: Long): Long {
        val mod = value % alignment
        return if (mod != 0L) value + (alignment - mod) else value
    }

    fun copyRange(
        raf: RandomAccessFile,
        startOffset: Long,
        byteCount: Long,
        out: FileOutputStream,
        bufferSize: Int = 65536,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        raf.seek(startOffset)
        val buffer = ByteArray(bufferSize)
        var remaining = byteCount
        while (remaining > 0L) {
            if (isCancelled()) return false
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = raf.read(buffer, 0, toRead)
            if (read <= 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        out.flush()
        return true
    }

    fun fillZeros(raf: RandomAccessFile, count: Long, chunkSize: Int = 65536) {
        if (count <= 0L) return
        val zeros = ByteArray(minOf(chunkSize.toLong(), count).toInt())
        var remaining = count
        while (remaining > 0L) {
            val toWrite = minOf(zeros.size.toLong(), remaining).toInt()
            raf.write(zeros, 0, toWrite)
            remaining -= toWrite
        }
    }

    fun sanitizeName(
        rawName: String,
        index: Int,
        usedNames: MutableMap<String, Int>,
        patchMapping: PatchEntryMapping? = null
    ): String {
        val cleanedRaw = rawName.trim().replace(Regex("""[\\/:*?"<>|]"""), "")
        val isMissingOrNumericId = cleanedRaw.isEmpty() || cleanedRaw.matches(Regex("""^0*\d+$"""))

        val base = when {
            patchMapping != null && patchMapping.customName.isNotBlank() -> {
                val cleanPatchName = patchMapping.customName.trim().replace(Regex("""[\\/:*?"<>|]"""), "")
                val variantSuffix = patchMapping.variant
                    ?.trim()
                    ?.replace(Regex("""[\\/:*?"<>|]"""), "")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { "_$it" }
                    ?: ""
                val withVariant = if (cleanPatchName.contains('.')) {
                    val dot = cleanPatchName.lastIndexOf('.')
                    "${cleanPatchName.substring(0, dot)}${variantSuffix}${cleanPatchName.substring(dot)}"
                } else {
                    "$cleanPatchName$variantSuffix.bin"
                }
                withVariant.ifBlank { "unnamed_${index}.bin" }
            }
            isMissingOrNumericId -> "unnamed_${index}.bin"
            !cleanedRaw.contains('.') -> "$cleanedRaw.bin"
            else -> cleanedRaw
        }

        val count = usedNames[base] ?: 0
        usedNames[base] = count + 1
        if (count == 0) return base

        val dotIdx = base.lastIndexOf('.')
        return if (dotIdx > 0) {
            val stem = base.substring(0, dotIdx)
            val ext = base.substring(dotIdx)
            "$stem ($count)$ext"
        } else {
            "$base ($count)"
        }
    }

    fun detectEmbeddedMedia(headerBytes: ByteArray): EmbeddedMediaKind {
        if (headerBytes.size >= 8 &&
            headerBytes[0] == 0x89.toByte() &&
            headerBytes[1] == 0x50.toByte() &&
            headerBytes[2] == 0x4E.toByte() &&
            headerBytes[3] == 0x47.toByte() &&
            headerBytes[4] == 0x0D.toByte() &&
            headerBytes[5] == 0x0A.toByte() &&
            headerBytes[6] == 0x1A.toByte() &&
            headerBytes[7] == 0x0A.toByte()
        ) {
            return EmbeddedMediaKind.PNG
        }

        if (headerBytes.size >= 4 &&
            headerBytes[0] == 'D'.code.toByte() &&
            headerBytes[1] == 'D'.code.toByte() &&
            headerBytes[2] == 'S'.code.toByte() &&
            headerBytes[3] == ' '.code.toByte()
        ) {
            return EmbeddedMediaKind.DDS
        }

        if (headerBytes.size >= 12 &&
            headerBytes[0] == 'R'.code.toByte() &&
            headerBytes[1] == 'I'.code.toByte() &&
            headerBytes[2] == 'F'.code.toByte() &&
            headerBytes[3] == 'F'.code.toByte() &&
            headerBytes[8] == 'W'.code.toByte() &&
            headerBytes[9] == 'A'.code.toByte() &&
            headerBytes[10] == 'V'.code.toByte() &&
            headerBytes[11] == 'E'.code.toByte()
        ) {
            return EmbeddedMediaKind.WAV
        }

        if (headerBytes.size >= 4 &&
            headerBytes[0] == 'O'.code.toByte() &&
            headerBytes[1] == 'g'.code.toByte() &&
            headerBytes[2] == 'g'.code.toByte() &&
            headerBytes[3] == 'S'.code.toByte()
        ) {
            return EmbeddedMediaKind.OGG
        }

        if (headerBytes.size >= 3 &&
            headerBytes[0] == 'I'.code.toByte() &&
            headerBytes[1] == 'D'.code.toByte() &&
            headerBytes[2] == '3'.code.toByte()
        ) {
            return EmbeddedMediaKind.MP3
        }

        if (headerBytes.size >= 2 &&
            headerBytes[0] == 0xFF.toByte() &&
            (headerBytes[1].toInt() and 0xE0) == 0xE0
        ) {
            return EmbeddedMediaKind.MP3
        }

        return EmbeddedMediaKind.UNKNOWN
    }
}

class AfsArchive(
    private val afsFile: File,
    private val patchMap: Map<Int, PatchEntryMapping> = emptyMap()
) {
    companion object {
        const val HEADER_MAGIC_00: Long = 0x00534641L
        const val HEADER_MAGIC_20: Long = 0x20534641L
        const val HEADER_SIZE: Long = 8L
        const val ENTRY_INFO_ELEMENT_SIZE: Long = 8L
        const val ATTRIBUTE_INFO_SIZE: Long = 8L
        const val ATTRIBUTE_ELEMENT_SIZE: Long = 0x30L
        const val MAX_ENTRY_NAME_LENGTH: Int = 0x20
        const val MIN_ENTRY_BLOCK_ALIGNMENT: Long = 0x800L
        const val ALIGNMENT_SIZE: Long = 0x800L
    }

    var headerMagicType: HeaderMagicType = HeaderMagicType.AFS_00
        private set
    var attributesInfoType: AttributesInfoType = AttributesInfoType.NoAttributes
        private set
    var entryBlockAlignment: Long = MIN_ENTRY_BLOCK_ALIGNMENT
        private set
    val entries: MutableList<AfsEntryInfo> = mutableListOf()

    private fun readUInt32LE(raf: RandomAccessFile): Long {
        val b = ByteArray(4)
        raf.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    private fun readUInt16LE(raf: RandomAccessFile): Int {
        val b = ByteArray(2)
        raf.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    }

    private fun writeUInt32LE(raf: RandomAccessFile, value: Long) {
        val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((value and 0xFFFFFFFFL).toInt()).array()
        raf.write(b)
    }

    private fun writeUInt16LE(raf: RandomAccessFile, value: Int) {
        val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((value and 0xFFFF).toShort()).array()
        raf.write(b)
    }

    private fun isAttributeInfoValid(
        attrOffset: Long,
        attrSize: Long,
        fileSize: Long,
        dataBlockEnd: Long,
        entryCount: Long
    ): Boolean {
        if (attrOffset == 0L || attrSize == 0L) return false
        if (attrSize > fileSize - dataBlockEnd) return false
        if (attrSize < entryCount * ATTRIBUTE_ELEMENT_SIZE) return false
        if (attrOffset < dataBlockEnd) return false
        if (attrOffset > fileSize - attrSize) return false
        return true
    }

    fun inspect() {
        entries.clear()
        RandomAccessFile(afsFile, "r").use { raf ->
            val fileSize = raf.length()
            val magic = readUInt32LE(raf)
            headerMagicType = when (magic) {
                HEADER_MAGIC_00 -> HeaderMagicType.AFS_00
                HEADER_MAGIC_20 -> HeaderMagicType.AFS_20
                else -> throw IllegalArgumentException("Ficheiro não contém um cabeçalho AFS válido.")
            }

            val entryCount = readUInt32LE(raf)
            val offsets = LongArray(entryCount.toInt())
            val sizes = LongArray(entryCount.toInt())

            var entryBlockStart = 0L
            var entryBlockEnd = 0L

            for (i in 0 until entryCount.toInt()) {
                val off = readUInt32LE(raf)
                val sz = readUInt32LE(raf)
                offsets[i] = off
                sizes[i] = sz
                if (off != 0L) {
                    if (entryBlockStart == 0L) entryBlockStart = off
                    entryBlockEnd = off + sz
                }
            }

            var alignment = MIN_ENTRY_BLOCK_ALIGNMENT
            val endInfoBlock = raf.filePointer + ATTRIBUTE_INFO_SIZE
            while (entryBlockStart > 0L && endInfoBlock + alignment < entryBlockStart) {
                alignment = alignment shl 1
            }
            entryBlockAlignment = alignment

            attributesInfoType = AttributesInfoType.NoAttributes
            var attrOffset = readUInt32LE(raf)
            var attrSize = readUInt32LE(raf)

            if (isAttributeInfoValid(attrOffset, attrSize, fileSize, entryBlockEnd, entryCount)) {
                attributesInfoType = AttributesInfoType.InfoAtBeginning
            } else if (entryBlockStart >= ATTRIBUTE_INFO_SIZE) {
                raf.seek(entryBlockStart - ATTRIBUTE_INFO_SIZE)
                attrOffset = readUInt32LE(raf)
                attrSize = readUInt32LE(raf)
                if (isAttributeInfoValid(attrOffset, attrSize, fileSize, entryBlockEnd, entryCount)) {
                    attributesInfoType = AttributesInfoType.InfoAtEnd
                }
            }

            val names = Array(entryCount.toInt()) { idx -> "unnamed_$idx.bin" }
            val years = IntArray(entryCount.toInt())
            val months = IntArray(entryCount.toInt())
            val days = IntArray(entryCount.toInt())
            val hours = IntArray(entryCount.toInt())
            val minutes = IntArray(entryCount.toInt())
            val seconds = IntArray(entryCount.toInt())
            val customDatas = LongArray(entryCount.toInt())

            if (attributesInfoType != AttributesInfoType.NoAttributes) {
                raf.seek(attrOffset)
                for (i in 0 until entryCount.toInt()) {
                    if (offsets[i] == 0L) {
                        raf.skipBytes(ATTRIBUTE_ELEMENT_SIZE.toInt())
                    } else {
                        val nameBytes = ByteArray(MAX_ENTRY_NAME_LENGTH)
                        raf.readFully(nameBytes)
                        val cleanName = String(nameBytes, Charset.defaultCharset()).replace("\u0000", "")
                        if (cleanName.isNotEmpty()) names[i] = cleanName

                        years[i] = readUInt16LE(raf)
                        months[i] = readUInt16LE(raf)
                        days[i] = readUInt16LE(raf)
                        hours[i] = readUInt16LE(raf)
                        minutes[i] = readUInt16LE(raf)
                        seconds[i] = readUInt16LE(raf)
                        customDatas[i] = readUInt32LE(raf)
                    }
                }
            }

            val usedNames = mutableMapOf<String, Int>()
            for (i in 0 until entryCount.toInt()) {
                val mapping = patchMap[i]
                val sanitized = if (offsets[i] == 0L) {
                    ""
                } else {
                    AfsUtils.sanitizeName(names[i], i, usedNames, mapping)
                }
                entries.add(
                    AfsEntryInfo(
                        index = i,
                        offset = offsets[i],
                        size = sizes[i],
                        name = names[i],
                        sanitizedName = sanitized,
                        variantTag = mapping?.variant,
                        year = years[i],
                        month = months[i],
                        day = days[i],
                        hour = hours[i],
                        minute = minutes[i],
                        second = seconds[i],
                        customData = customDatas[i]
                    )
                )
            }
        }
    }

    fun detectEntryMedia(entry: AfsEntryInfo): EmbeddedMediaKind {
        if (entry.isNull || entry.size <= 0L) return EmbeddedMediaKind.UNKNOWN
        RandomAccessFile(afsFile, "r").use { raf ->
            raf.seek(entry.offset)
            val sampleLen = minOf(entry.size, 64L).toInt()
            val header = ByteArray(sampleLen)
            val read = raf.read(header, 0, sampleLen)
            if (read <= 0) return EmbeddedMediaKind.UNKNOWN
            return AfsUtils.detectEmbeddedMedia(header.copyOf(read))
        }
    }

    fun extractEmbeddedMedia(entry: AfsEntryInfo, outputDir: File): File? {
        if (entry.isNull || entry.size <= 0L) return null
        val kind = detectEntryMedia(entry)
        if (kind == EmbeddedMediaKind.UNKNOWN) return null
        if (!outputDir.exists()) outputDir.mkdirs()

        val stem = entry.sanitizedName.substringBeforeLast('.')
        val outFile = File(outputDir, "$stem${kind.extension}")
        RandomAccessFile(afsFile, "r").use { raf ->
            FileOutputStream(outFile).use { fos ->
                AfsUtils.copyRange(raf, entry.offset, entry.size, fos)
            }
        }
        return outFile
    }

    fun extractSingleEntry(entry: AfsEntryInfo, outputDir: File): File? {
        if (entry.isNull) return null
        if (!outputDir.exists()) outputDir.mkdirs()
        val outFile = File(outputDir, entry.sanitizedName)
        RandomAccessFile(afsFile, "r").use { raf ->
            FileOutputStream(outFile).use { fos ->
                AfsUtils.copyRange(raf, entry.offset, entry.size, fos)
            }
        }
        return outFile
    }

    fun extractAllTo(
        outputDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Boolean {
        if (entries.isEmpty()) inspect()
        if (!outputDir.exists()) outputDir.mkdirs()

        RandomAccessFile(afsFile, "r").use { raf ->
            val total = entries.size
            for (entry in entries) {
                if (isCancelled()) return false
                onProgress(entry.index + 1, total, entry.sanitizedName)
                if (entry.isNull) continue
                val outFile = File(outputDir, entry.sanitizedName)
                FileOutputStream(outFile).use { fos ->
                    val ok = AfsUtils.copyRange(raf, entry.offset, entry.size, fos, isCancelled = isCancelled)
                    if (!ok) return false
                }
            }
        }
        return true
    }

    fun rebuildFromDirectory(
        inputDir: File,
        outputAfsFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Boolean {
        if (entries.isEmpty()) inspect()
        outputAfsFile.parentFile?.mkdirs()

        val entryCount = entries.size.toLong()
        val sourceFiles = Array<File?>(entries.size) { null }
        val sizes = LongArray(entries.size)

        for (entry in entries) {
            if (isCancelled()) return false
            if (entry.isNull) {
                sizes[entry.index] = 0L
            } else {
                val candidate = File(inputDir, entry.sanitizedName)
                if (!candidate.exists()) {
                    throw IllegalStateException("Ficheiro em falta na pasta de entrada: ${entry.sanitizedName}")
                }
                sourceFiles[entry.index] = candidate
                sizes[entry.index] = candidate.length()
            }
        }

        val firstEntryOffset = AfsUtils.pad(
            HEADER_SIZE + (ENTRY_INFO_ELEMENT_SIZE * entryCount) + ATTRIBUTE_INFO_SIZE,
            entryBlockAlignment
        )

        val newOffsets = LongArray(entries.size)
        var currentOffset = firstEntryOffset
        for (i in entries.indices) {
            if (entries[i].isNull) {
                newOffsets[i] = 0L
            } else {
                newOffsets[i] = currentOffset
                currentOffset += sizes[i]
                currentOffset = AfsUtils.pad(currentOffset, ALIGNMENT_SIZE)
            }
        }

        val hasAttributes = attributesInfoType != AttributesInfoType.NoAttributes
        val attributesInfoOffset = currentOffset

        RandomAccessFile(outputAfsFile, "rw").use { raf ->
            raf.setLength(0L)

            val magicVal = if (headerMagicType == HeaderMagicType.AFS_20) HEADER_MAGIC_20 else HEADER_MAGIC_00
            writeUInt32LE(raf, magicVal)
            writeUInt32LE(raf, entryCount)

            for (i in entries.indices) {
                if (entries[i].isNull) {
                    writeUInt32LE(raf, 0L)
                    writeUInt32LE(raf, 0L)
                } else {
                    writeUInt32LE(raf, newOffsets[i])
                    writeUInt32LE(raf, sizes[i])
                }
            }

            AfsUtils.fillZeros(raf, firstEntryOffset - raf.filePointer)

            if (hasAttributes) {
                when (attributesInfoType) {
                    AttributesInfoType.InfoAtBeginning -> raf.seek(HEADER_SIZE + entryCount * ENTRY_INFO_ELEMENT_SIZE)
                    AttributesInfoType.InfoAtEnd -> raf.seek(firstEntryOffset - ATTRIBUTE_INFO_SIZE)
                    AttributesInfoType.NoAttributes -> Unit
                }
                writeUInt32LE(raf, attributesInfoOffset)
                writeUInt32LE(raf, entryCount * ATTRIBUTE_ELEMENT_SIZE)
            }

            for (i in entries.indices) {
                if (isCancelled()) return false
                onProgress(i + 1, entries.size, entries[i].sanitizedName)
                if (entries[i].isNull) continue
                val src = sourceFiles[i]!!
                raf.seek(newOffsets[i])
                FileInputStream(src).use { fis ->
                    val buf = ByteArray(65536)
                    while (true) {
                        if (isCancelled()) return false
                        val read = fis.read(buf)
                        if (read <= 0) break
                        raf.write(buf, 0, read)
                    }
                }
            }

            if (hasAttributes) {
                raf.seek(attributesInfoOffset)
                for (entry in entries) {
                    if (entry.isNull) {
                        raf.skipBytes(ATTRIBUTE_ELEMENT_SIZE.toInt())
                    } else {
                        val rawBytes = entry.name.toByteArray(Charset.defaultCharset())
                        val nameField = ByteArray(MAX_ENTRY_NAME_LENGTH)
                        rawBytes.copyInto(nameField, endIndex = minOf(rawBytes.size, MAX_ENTRY_NAME_LENGTH))
                        raf.write(nameField)

                        writeUInt16LE(raf, entry.year)
                        writeUInt16LE(raf, entry.month)
                        writeUInt16LE(raf, entry.day)
                        writeUInt16LE(raf, entry.hour)
                        writeUInt16LE(raf, entry.minute)
                        writeUInt16LE(raf, entry.second)
                        writeUInt32LE(raf, entry.customData)
                    }
                }
            }

            val endPos = raf.filePointer
            val alignedEnd = AfsUtils.pad(endPos, ALIGNMENT_SIZE)
            AfsUtils.fillZeros(raf, alignedEnd - endPos)
            raf.setLength(alignedEnd)
        }
        return true
    }
}
