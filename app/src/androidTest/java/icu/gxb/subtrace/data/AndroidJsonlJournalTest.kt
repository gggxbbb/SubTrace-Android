package icu.gxb.subtrace.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.JournalAction
import icu.gxb.subtrace.data.eventlog.JournalHeader
import icu.gxb.subtrace.data.eventlog.JournalRevision
import icu.gxb.subtrace.data.eventlog.JournalTransaction
import icu.gxb.subtrace.data.eventlog.JsonlJournal
import icu.gxb.subtrace.data.eventlog.LedgerEventCodec
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.RevisionHeader
import icu.gxb.subtrace.data.eventlog.initializeAndroidJournal
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.domain.StartupPage
import icu.gxb.subtrace.platform.newId
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidJsonlJournalTest {
    @Test fun atomicallyPublishesAndReopensJournalInAndroidPrivateStorage() {
        val (file, root) = createJournalWithoutStartupPage()
        val reopened = JsonlJournal(file)
        val result = reopened.inspect()
        assertEquals(root, reopened.readRevision(result.revisions.single()))
    }

    @Test fun legacyStartupPageChangesAreEditsToTheExistingPreference() = runBlocking {
        val (file, _) = createJournalWithoutStartupPage()
        val path = requireNotNull(file.parentFile)
        val writer = newId()
        val saved = LedgerStore.openJournal(path, writer).use { ledger ->
            val original = ledger.awaitState().presentation
            assertEquals(StartupPage.SUBSCRIPTIONS.name, original.defaultPage)
            assertTrue(ledger.history.first().single().changes.isEmpty())
            val recent = original.copy(defaultPage = StartupPage.RECENT.name)
            for ((before, after) in listOf(original to recent, recent to original)) {
                ledger.update("修改启动页面") { it.copy(presentation = after) }
                val change = ledger.history.first().first().changes.single()
                assertEquals(RecordKind.PRESENTATION_SETTINGS, change.record.kind)
                assertEquals(ChangeKind.UPDATED, change.kind)
                assertEquals(before, ledgerJson.decodeFromString<PresentationPreferences>(requireNotNull(change.before)))
                assertEquals(after, ledgerJson.decodeFromString<PresentationPreferences>(requireNotNull(change.after)))
            }
            ledger.snapshot.first()
        }
        LedgerStore.openJournal(path, writer).use { ledger ->
            assertEquals(saved, ledger.snapshot.first())
        }
    }

    private fun createJournalWithoutStartupPage(): Pair<File, JournalRevision> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "journal-validation-${newId()}").apply { mkdirs() }
        val file = File(directory, "ledger.jsonl")
        val journal = initializeAndroidJournal(file, JournalHeader(newId()))
        val event = LedgerEventCodec.encode(LedgerId(newId()), LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai"))
        val root = JournalRevision(RevisionHeader(newId(), emptyList(), newId(), 1, "2026-12-22T09:00:00+08:00",
            "2026-12-22", JournalAction.UPDATE, "创建账本"), listOf(event))
        val result = journal.append(JournalTransaction(newId(), null, root.header.id, listOf(root)))
        val reopened = JsonlJournal(file)
        assertEquals(result, reopened.inspect())
        return file to root
    }
}
