package icu.gxb.subtrace.data.eventlog

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class EventBackup(val file: File, val inspection: JournalInspection, val compiled: CompiledLedger)

/** 新版备份只接受完整且可编译的事件文件。 */
internal object LedgerBackupFiles {
    fun stage(input: InputStream, directory: File): EventBackup {
        require(directory.isDirectory || directory.mkdirs()) { "无法创建备份验证目录" }
        val scratch = Files.createTempFile(directory.toPath(), "backup-", ".jsonl").toFile()
        try {
            FileOutputStream(scratch).use { output ->
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= JournalLimits.FILE_BYTES) { "备份超过支持的文件大小" }
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
            return inspect(scratch)
        } catch (error: Exception) {
            scratch.delete()
            lockFile(scratch).delete()
            throw error
        }
    }

    fun inspect(file: File, validateHistory: Boolean = true): EventBackup {
        val journal = JsonlJournal(file)
        val inspection = journal.inspect()
        require(!inspection.incompleteTail && inspection.head != null) { "备份缺少完整的提交版本" }
        val head = LedgerId(inspection.head)
        val compiled = journal.readRevisions(inspection) { revisions ->
            var selected: CompiledLedger? = null
            val validate: ((CompiledFacts) -> Unit)? = if (validateHistory) { facts ->
                val result = try { LedgerCompiler.compile(facts) } catch (error: IllegalArgumentException) {
                    throw FactCompileException(requireNotNull(facts.head).value, null, error.message ?: "历史版本事实无效")
                }
                if (facts.head == head) selected = result
            } else null
            val facts = FactCompiler.compile(LedgerId(inspection.header.ledgerId), head, inspection.revisions.map { it.header }, revisions, validate)
            selected ?: LedgerCompiler.compile(facts)
        }
        return EventBackup(file, inspection, compiled)
    }

    fun export(journal: JsonlJournal, target: File): EventBackup {
        val directory = requireNotNull(target.absoluteFile.parentFile)
        require(directory.isDirectory || directory.mkdirs()) { "无法创建备份目录" }
        require(!target.exists()) { "备份文件名已存在" }
        val stage = Files.createTempFile(directory.toPath(), ".backup-", ".pending").toFile()
        try {
            val snapshot = FileOutputStream(stage).use { output -> journal.exportTo(output).also { output.fd.sync() } }
            val verified = inspect(stage, validateHistory = false)
            check(verified.inspection.header == snapshot.header && verified.inspection.head == snapshot.head &&
                verified.inspection.lastCommittedHash == snapshot.lastCommittedHash) { "备份读回验证失败" }
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return verified.copy(file = target)
        } finally {
            Files.deleteIfExists(stage.toPath())
            lockFile(stage).delete()
        }
    }

    fun verifyUnchanged(backup: EventBackup): EventBackup {
        val current = JsonlJournal(backup.file).inspect()
        if (current != backup.inspection) throw IOException("备份在预览后已改变")
        return backup
    }

    fun discard(backup: EventBackup) {
        backup.file.delete()
        lockFile(backup.file).delete()
    }

    private fun lockFile(file: File) = File(file.absoluteFile.parentFile, ".${file.name}.lock")
}
