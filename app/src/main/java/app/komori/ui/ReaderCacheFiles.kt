package app.komori.ui

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Coordinates cache publication, visible/decoder leases and temporary-file ownership. */
internal object ReaderCacheFiles {
    private data class Pin(val files: Set<String>, val group: Any?)
    private val pins = mutableMapOf<Any, Pin>()
    private val writers = mutableSetOf<String>()
    private val budgets = mutableMapOf<File, Long>()
    private val overBudget = mutableSetOf<File>()
    private val scheduled = mutableSetOf<File>()
    private val maintenance = CoroutineScope(Dispatchers.IO)

    @Synchronized fun pin(owner: Any, files: Collection<File>, group: Any? = null) {
        val paths = files.map { it.absolutePath }.toSet()
        val old = pins.put(owner, Pin(paths, group))
        old?.files?.minus(paths)?.forEach(::released)
    }
    @Synchronized fun release(owner: Any) { pins.remove(owner)?.files?.forEach(::released) }
    @Synchronized fun releaseGroup(group: Any) {
        val removed = pins.values.filter { it.group === group }
        pins.entries.removeAll { it.value.group === group }
        removed.forEach { it.files.forEach(::released) }
    }
    @Synchronized private fun protected(path: String) = path in writers || pins.values.any { path in it.files }

    private fun released(path: String) {
        val directory = File(path).parentFile ?: return
        if (directory !in overBudget || protected(path) || !scheduled.add(directory)) return
        maintenance.launch {
            synchronized(this@ReaderCacheFiles) {
                scheduled.remove(directory)
                if (directory in overBudget) trimLocked(directory, budgets.getValue(directory))
            }
        }
    }

    suspend fun <T> leased(file: File, block: suspend () -> T): T {
        val owner = Any()
        pin(owner, listOf(file))
        try { return block() } finally { release(owner) }
    }

    @Synchronized fun temporary(directory: File): File = File.createTempFile("page-", ".part", directory).also { writers += it.absolutePath }
    @Synchronized fun discard(file: File) {
        if (writers.remove(file.absolutePath)) {
            file.delete()
            released(file.absolutePath)
        }
    }

    @Synchronized fun publish(temporary: File, target: File, budget: Long) {
        if (!temporary.renameTo(target)) throw IOException("Could not cache page")
        writers -= temporary.absolutePath
        ReaderCacheAccess.touch(target)
        trimLocked(target.absoluteFile.parentFile!!, budget, keep = target.absoluteFile)
    }

    @Synchronized fun trim(directory: File, budget: Long) = trimLocked(directory.absoluteFile, budget)

    private fun trimLocked(directory: File, budget: Long, keep: File? = null) {
        val files = directory.listFiles().orEmpty()
        var total = files.sumOf { it.length() }
        if (total > budget) files.asSequence()
            .filter { it != keep && it.extension == "img" && !protected(it.absolutePath) }
            .sortedBy { ReaderCacheAccess.lastAccess(it) }
            .takeWhile { total > budget }
            .forEach { file -> val bytes = file.length(); if (file.delete()) total -= bytes }
        if (total > budget) {
            overBudget += directory
            budgets[directory] = budget
        } else {
            overBudget -= directory
            budgets.remove(directory)
        }
    }

    /** After process death none of the previous process's transfers have a live owner. */
    @Synchronized fun clean(directory: File, images: Boolean = false): Long {
        var removed = 0L
        directory.listFiles().orEmpty().filter {
            (it.extension == "part" || images && it.extension == "img") && !protected(it.absolutePath)
        }.forEach { file -> val bytes = file.length(); if (file.delete()) removed += bytes }
        return removed
    }
}
