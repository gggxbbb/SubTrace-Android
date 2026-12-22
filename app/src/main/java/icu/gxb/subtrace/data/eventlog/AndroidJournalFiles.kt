package icu.gxb.subtrace.data.eventlog

import android.system.Os
import android.system.OsConstants
import java.io.File

internal fun initializeAndroidJournal(file: File, header: JournalHeader): JsonlJournal {
    val journal = JsonlJournal(file)
    journal.initialize(header)
    // 文件已原子发布，确保父目录中的新文件名亦已持久化。
    val directory = requireNotNull(file.absoluteFile.parentFile)
    check(directory.isDirectory) { "账本父目录不存在" }
    val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(descriptor)
    } finally {
        Os.close(descriptor)
    }
    return journal
}
