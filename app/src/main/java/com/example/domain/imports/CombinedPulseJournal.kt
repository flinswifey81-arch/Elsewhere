package com.example.domain.imports

import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.phonelab.PulseImportStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/** One in-flight snapshot promotion, under AppDataMaintenanceCoordinator. */
internal class CombinedPulseJournal(private val root: File) {
    data class Record(val id: String, val filename: String, val existed: Boolean)

    private val live = File(root, "phone-pulse")
    private val work = File(root, "combined-pulse-import")
    private val ready = File(work, "ready")
    private val previous = File(work, "previous.json")

    fun stage(worldId: String, update: (File) -> Unit): Record? {
        check(!ready.exists()) { "Recover the previous resource import first." }
        check(!work.exists() || work.deleteRecursively()) { "Cannot clear incomplete import staging." }
        val filename = PulseImportStore.snapshotFilename(worldId)
        val original = File(live, filename)
        val candidate = File(work, "candidate").also { check(it.mkdirs()) }
        try {
            if (original.exists()) {
                require(original.isFile && original.length() <= PulseImportStore.MAX_WORLD_BYTES) {
                    "The selected World has an unreadable Pulse snapshot."
                }
                copySynced(original, previous)
                copySynced(previous, File(candidate, filename))
            }
            update(candidate)
            val next = File(candidate, filename)
            if (!next.exists() || (previous.exists() && next.readBytes().contentEquals(previous.readBytes()))) {
                work.deleteRecursively()
                return null
            }
            val record = Record(UUID.randomUUID().toString(), filename, previous.exists())
            val pending = File(work, "writing")
            FileOutputStream(pending).use {
                it.write("${record.id}\n${record.filename}\n${record.existed}\n".toByteArray())
                it.fd.sync()
            }
            Files.move(pending.toPath(), ready.toPath(), ATOMIC_MOVE)
            return record
        } catch (failure: Throwable) {
            if (!ready.exists()) work.deleteRecursively()
            throw failure
        }
    }

    fun promote(record: Record) {
        check(live.isDirectory || live.mkdirs()) { "Cannot write the World Pulse directory." }
        Files.move(File(work, "candidate/${record.filename}").toPath(), File(live, record.filename).toPath(),
            ATOMIC_MOVE, REPLACE_EXISTING)
    }

    fun pending(): Record? {
        if (!ready.exists()) return null
        require(ready.isFile && ready.length() in 1..160) { "Invalid resource-import recovery record." }
        val lines = ready.readLines()
        require(lines.size == 3 && UUID.fromString(lines[0]).toString() == lines[0] &&
            lines[1].matches(Regex("[a-f0-9]{64}\\.json")) && lines[2] in setOf("true", "false")) {
            "Invalid resource-import recovery record."
        }
        return Record(lines[0], lines[1], lines[2].toBoolean())
    }

    fun finish(record: Record, committed: Boolean) {
        if (!committed) {
            val destination = File(live, record.filename)
            if (record.existed) {
                check(live.isDirectory || live.mkdirs()) { "Cannot restore the World Pulse directory." }
                // Retain the original until the journal is removed so recovery can be retried.
                val recovery = File(work, "recovery.json")
                copySynced(previous, recovery)
                Files.move(recovery.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } else {
                Files.deleteIfExists(destination.toPath())
            }
        }
        check(ready.delete()) { "Cannot finalize the combined-import recovery record." }
        work.deleteRecursively()
    }

    fun roomCallback() = object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            val record = pending() ?: return
            val committed = db.query(SimpleSQLiteQuery(
                "SELECT 1 FROM combined_import_receipts WHERE id = ?", arrayOf(record.id)
            )).use { it.moveToFirst() }
            finish(record, committed)
            db.execSQL("DELETE FROM combined_import_receipts WHERE id = ?", arrayOf(record.id))
        }
    }

    private fun copySynced(source: File, output: File) = source.inputStream().use { input ->
        FileOutputStream(output).use {
            input.copyTo(it)
            it.fd.sync()
        }
    }
}
