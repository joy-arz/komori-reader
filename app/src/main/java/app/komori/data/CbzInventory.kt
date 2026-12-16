package app.komori.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CbzEntry(val method: Int, val size: Long, val compressedSize: Long, val crc: Long) {
    constructor(entry: ZipEntry) : this(entry.method, entry.size, entry.compressedSize, entry.crc)
}

private const val MAX_ENTRIES = 20_000
private const val END_RECORD_SIZE = 22
private const val CENTRAL_HEADER_SIZE = 46
private const val LOCAL_HEADER_SIZE = 30
private const val END_SIGNATURE = 0x06054b50L
private const val CENTRAL_SIGNATURE = 0x02014b50L
private const val LOCAL_SIGNATURE = 0x04034b50L
private const val DESCRIPTOR_SIGNATURE = 0x08074b50L
private const val USES_DESCRIPTOR = 8L
private const val ENCRYPTED = 1L
private const val ZIP64_SIZE = 0xffffffffL

private class InvalidCbzDirectory : ContentFailure(
    "The CBZ directory is incomplete or corrupt. Use a standard single-file ZIP, without ZIP64 or encryption."
)

private fun invalidDirectory(): Nothing = throw InvalidCbzDirectory()

private fun number(bytes: ByteArray, offset: Int, size: Int): Long =
    (0 until size).fold(0L) { value, i -> value or ((bytes[offset + i].toLong() and 255L) shl (8 * i)) }

/**
 * Check the complete end record, scan the central inventory without allocating its
 * extras/comments, and reconcile the physical local layout. The sequential pass
 * still has to consume every entry and validate the actual expanded payload.
 */
internal suspend fun cbzInventory(file: File): MutableMap<String, CbzEntry> = RandomAccessFile(file, "r").use { input ->
    val length = input.length()
    if (length < END_RECORD_SIZE) invalidDirectory()
    val window = ByteArray(minOf(length, END_RECORD_SIZE + 65_535L).toInt())
    val start = length - window.size
    input.seek(start)
    input.readFully(window)
    // A comment can itself contain a plausible end record. Try those candidates
    // in reverse order, but cap the cumulative work even if many almost match.
    var remainingRecords = 2 * MAX_ENTRIES
    for (end in window.size - END_RECORD_SIZE downTo 0) {
        if (number(window, end, 4) != END_SIGNATURE ||
            end + END_RECORD_SIZE + number(window, end + 20, 2) != window.size.toLong()) continue
        val count = number(window, end + 10, 2)
        val size = number(window, end + 12, 4)
        val centralStart = number(window, end + 16, 4)
        val boundary = start + end
        if (count !in 1L..MAX_ENTRIES.toLong() || number(window, end + 4, 4) != 0L ||
            number(window, end + 8, 2) != count || centralStart + size != boundary ||
            size < count * CENTRAL_HEADER_SIZE) continue
        try {
            return@use readDirectory(input, count.toInt(), centralStart, boundary) {
                if (remainingRecords-- <= 0) throw ContentFailure("The CBZ has too many ambiguous directory records.")
            }
        } catch (_: InvalidCbzDirectory) {
            // This candidate might only be part of an earlier end record's comment.
        }
    }
    invalidDirectory()
}

private suspend fun readDirectory(
    input: RandomAccessFile, count: Int, centralStart: Long, boundary: Long, visit: () -> Unit,
): MutableMap<String, CbzEntry> {
    var offset = centralStart
    val header = ByteArray(CENTRAL_HEADER_SIZE)
    val local = ByteArray(LOCAL_HEADER_SIZE)
    val descriptor = ByteArray(16)
    val entries = HashMap<String, CbzEntry>(count)
    val localEnds = HashMap<Long, Long>(count)
    repeat(count) {
        currentCoroutineContext().ensureActive()
        visit()
        if (offset + CENTRAL_HEADER_SIZE > boundary) invalidDirectory()
        input.seek(offset)
        input.readFully(header)
        val encodedNameSize = number(header, 28, 2).toInt()
        if (number(header, 0, 4) != CENTRAL_SIGNATURE || encodedNameSize !in 1..2048 ||
            number(header, 34, 2) != 0L) invalidDirectory()
        val next = offset + CENTRAL_HEADER_SIZE + encodedNameSize + number(header, 30, 2) + number(header, 32, 2)
        val localOffset = number(header, 42, 4)
        if (next > boundary || localOffset + LOCAL_HEADER_SIZE > centralStart) invalidDirectory()
        val flags = number(header, 8, 2)
        val method = number(header, 10, 2).toInt()
        val crc = number(header, 16, 4)
        val compressed = number(header, 20, 4)
        val expanded = number(header, 24, 4)
        if (flags and ENCRYPTED != 0L || (method != ZipEntry.STORED && method != ZipEntry.DEFLATED) ||
            compressed == ZIP64_SIZE || expanded == ZIP64_SIZE ||
            method == ZipEntry.STORED && compressed != expanded) invalidDirectory()
        val centralName = ByteArray(encodedNameSize).also { input.readFully(it) }
        val name = try {
            centralName.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            invalidDirectory()
        }
        if (name.length > 512 || entries.put(name, CbzEntry(method, expanded, compressed, crc)) != null)
            invalidDirectory()
        input.seek(localOffset)
        input.readFully(local)
        val dataEnd = localOffset + LOCAL_HEADER_SIZE + encodedNameSize + number(local, 28, 2) + compressed
        if (number(local, 0, 4) != LOCAL_SIGNATURE || number(local, 26, 2) != encodedNameSize.toLong() ||
            number(local, 6, 2) != flags || number(local, 8, 2) != method.toLong() || dataEnd > centralStart)
            invalidDirectory()
        val localName = ByteArray(encodedNameSize).also { input.readFully(it) }
        if (!centralName.contentEquals(localName)) invalidDirectory()
        val localCrc = number(local, 14, 4)
        val localCompressed = number(local, 18, 4)
        val localExpanded = number(local, 22, 4)
        val recordEnd = if (flags and USES_DESCRIPTOR != 0L) {
            if (dataEnd + 12 > centralStart || (localCrc != 0L && localCrc != crc) ||
                (localCompressed != 0L && localCompressed != compressed) ||
                (localExpanded != 0L && localExpanded != expanded)) invalidDirectory()
            input.seek(dataEnd)
            input.readFully(descriptor, 0, 12)
            val prefix = if (number(descriptor, 0, 4) == DESCRIPTOR_SIGNATURE) {
                if (dataEnd + 16 > centralStart) invalidDirectory()
                input.readFully(descriptor, 12, 4)
                4
            } else 0
            if (number(descriptor, prefix, 4) != crc || number(descriptor, prefix + 4, 4) != compressed ||
                number(descriptor, prefix + 8, 4) != expanded) invalidDirectory()
            dataEnd + prefix + 12
        } else {
            if (localCrc != crc || localCompressed != compressed || localExpanded != expanded) invalidDirectory()
            dataEnd
        }
        if (localEnds.put(localOffset, recordEnd) != null) invalidDirectory()
        offset = next
    }
    if (offset != boundary) invalidDirectory()
    var cursor = 0L
    repeat(count) {
        currentCoroutineContext().ensureActive()
        cursor = localEnds.remove(cursor) ?: invalidDirectory()
    }
    if (cursor != centralStart) invalidDirectory()
    return entries
}
