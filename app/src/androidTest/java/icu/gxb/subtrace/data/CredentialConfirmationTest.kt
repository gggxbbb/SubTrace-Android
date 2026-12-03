package icu.gxb.subtrace.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.domain.saveSubscription
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialConfirmationTest {
    @Test
    fun confirmsAnEditAndTheHistoricalValueInAnImportedBackupSeparately() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val field = FieldDefinition("api", "API 密钥", FieldType.TEXT)
        val template = FieldTemplate("server", "服务器", listOf(field))
        val subscription = Subscription("app", "服务", startDay = 20_000, templateId = template.id)
        val entitlement = Payment("lifetime", subscription.id, null, subscription.startDay, null, lifetime = true)
        val withCredential = subscription.copy(fieldValues = mapOf(template.id to mapOf(field.id to "sample-local-value")))
        val original = LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId())
        original.use { store ->
            store.update("登记模板和权益") { it.saveFieldTemplate(template, null).saveSubscription(subscription, null, entitlement) }
            val cancelled = runCatching {
                store.updateWithReceipt("编辑字段", reviewCredentials = { fields ->
                    assertEquals(setOf("自定义字段 · API 密钥"), fields)
                    false
                }) { it.saveSubscription(withCredential, subscription, null) }
            }.exceptionOrNull()
            assertTrue(cancelled is CancellationException)
            assertEquals(subscription, store.state.first().subscriptions.getValue(subscription.id))
            store.updateWithReceipt("确认保存字段 Authorization: Bearer opaque-test-value", reviewCredentials = { true }) {
                it.saveSubscription(withCredential, subscription, null)
            }
            val accepted = store.history.first().first()
            assertEquals("更新账本", accepted.description)
            store.update("更正字段") { it.saveSubscription(subscription, withCredential, null) }
            val restore = store.previewRestore(accepted.id)
            val revert = store.previewRevert(store.history.first().first().id)
            assertEquals(setOf("自定义字段 · API 密钥"), restore.credentialLocations)
            assertEquals(restore.credentialLocations, revert.credentialLocations)
            assertTrue(runCatching { store.restore(restore) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { store.revert(revert) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(subscription, store.state.first().subscriptions.getValue(subscription.id))
            val recipient = LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId())
            recipient.use { restored ->
                val preview = restored.previewImport(restored.parseBackup(store.exportBackup()))
                assertEquals(setOf("自定义字段 · API 密钥"), preview.credentialLocations)
                assertTrue(runCatching { restored.applyImport(preview) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(restored.state.first().subscriptions.isEmpty())
                restored.applyImport(preview, credentialsConfirmed = true)
                assertEquals(store.state.first(), restored.state.first())
                assertEquals(store.history.first().map(Revision::id), restored.history.first().map(Revision::id))
            }
            store.restore(restore, credentialsConfirmed = true)
            assertEquals(withCredential, store.state.first().subscriptions.getValue(subscription.id))
        }
    }

    @Test
    fun restoringAFieldValueChecksItsHistoricalNameAfterTheFieldIsRenamed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val field = FieldDefinition("api", "API 密钥", FieldType.TEXT)
        val original = FieldTemplate("server", "服务器", listOf(field))
        val renamed = original.copy(fields = listOf(field.copy(name = "备注")))
        val subscription = Subscription("service", "服务", startDay = 20_000, templateId = original.id)
        val withCredential = subscription.copy(fieldValues = mapOf(original.id to mapOf(field.id to "sample-local-value")))
        val record = RecordRef(RecordKind.SUBSCRIPTION, subscription.id)
        LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId()).use { store ->
            store.updateWithReceipt("登记服务", reviewCredentials = { true }) {
                it.saveFieldTemplate(original, null).saveSubscription(withCredential, null, null)
            }
            val saved = store.history.first().first()
            store.update("清除字段值") { it.saveSubscription(subscription, withCredential, null) }
            val cleared = store.history.first().first()
            store.update("更改字段名称") { it.saveFieldTemplate(renamed, original) }

            val restore = store.previewRestore(saved.id, record)
            val revert = store.previewRevert(cleared.id)
            assertEquals(setOf("自定义字段 · API 密钥"), restore.credentialLocations)
            assertEquals(restore.credentialLocations, revert.credentialLocations)
            assertTrue(runCatching { store.restore(restore) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { store.revert(revert) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(subscription, store.state.first().subscriptions.getValue(subscription.id))

            store.revert(revert, credentialsConfirmed = true)
            assertEquals(withCredential, store.state.first().subscriptions.getValue(subscription.id))
            assertEquals(renamed, store.state.first().fieldTemplates.getValue(renamed.id))
        }
    }

    @Test
    fun importChecksExistingValuesWheneverAnEarlierTemplateNameChanges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val field = FieldDefinition("remark", "备注", FieldType.TEXT)
        val original = FieldTemplate("cloud", "云服务", listOf(field))
        val labeled = original.copy(fields = listOf(field.copy(name = "API 密钥")))
        val subscription = Subscription("service", "服务", startDay = 20_000, templateId = original.id,
            fieldValues = mapOf(original.id to mapOf(field.id to "sample-local-value")))
        LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId()).use { store ->
            store.update("登记服务") { it.saveFieldTemplate(original, null).saveSubscription(subscription, null, null) }
            store.update("标记字段") { it.saveFieldTemplate(labeled, original) }
            store.update("恢复字段名称") { it.saveFieldTemplate(original, labeled) }
            val backup = store.parseBackup(store.exportBackup())
            assertEquals(setOf("自定义字段 · API 密钥"), backup.credentialLocations)
        }
    }
}
