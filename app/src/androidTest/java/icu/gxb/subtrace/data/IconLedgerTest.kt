package icu.gxb.subtrace.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.IconBrand
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.platform.newId
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconLedgerTest {
    private fun store() = LedgerStore.openJournal(
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "ledger-tests/${newId()}"), newId())

    @Test
    fun repeatedPhotoIsDeduplicatedAcrossSubscriptionsAndSurvivesBackupAndRestore() = runBlocking {
        val random = Random(71)
        val photo = SubscriptionIcon.Photo.fromPixels(IntArray(128 * 128) { random.nextInt() })
        val members = (1..28).map {
            Subscription(newId(), "图片订阅 $it", startDay = 20_700L, icon = photo, linkedPackage = "example.member")
        }.associateBy(Subscription::id)
        store().use { original ->
            original.update("导入图片订阅") { it.copy(subscriptions = members) }
            val first = original.snapshot.first()
            assertEquals(members, first.state.subscriptions)
            val backup = original.exportBackup()
            assertTrue(backup.toByteArray().size < 256 * 1024)
            assertEquals(1, original.parseBackup(backup).eventBackup!!.compiled.icons.size)
            val id = members.keys.first()
            val ref = RecordRef(RecordKind.SUBSCRIPTION, id)
            store().use { restored ->
                restored.applyImport(restored.previewImport(restored.parseBackup(backup)))
                assertEquals(first, restored.snapshot.first())
                val updated = members.getValue(id).copy(icon = SubscriptionIcon.Brand(IconBrand.NETFLIX, IconTone.TERTIARY))
                restored.update("更换图标") { it.copy(subscriptions = it.subscriptions + (id to updated)) }
                assertEquals(updated, restored.state.first().subscriptions.getValue(id))
                val initialId = requireNotNull(first.newestRevision).id
                restored.restore(restored.previewRestore(initialId, ref))
                val result = restored.snapshot.first()
                assertEquals(members, result.state.subscriptions)
                assertEquals(initialId, result.newestRevision?.restoredFrom)
                assertEquals(4, result.history.size)
            }
        }
    }
}
