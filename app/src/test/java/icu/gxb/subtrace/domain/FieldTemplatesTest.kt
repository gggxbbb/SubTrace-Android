package icu.gxb.subtrace.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FieldTemplatesTest {
    @Test
    fun changingTemplatesRetainsValuesAndNewRequirementsAllowOlderRecordsToBeEdited() {
        val host = "host"
        val registrar = "registrar"
        val hostField = FieldDefinition(host, "服务商", FieldType.TEXT)
        val registrarField = FieldDefinition(registrar, "服务商", FieldType.TEXT)
        val domain = domainFieldTemplate.copy(fields = listOf(registrarField))
        val server = FieldTemplate("server", "云服务器", listOf(hostField))
        val ledger = LedgerState(fieldTemplates = listOf(domain, server).associateBy(FieldTemplate::id))
        val original = Subscription("example", "example.com", startDay = 20_000, templateId = domain.id,
            fieldValues = mapOf(domain.id to mapOf(registrar to "注册商甲")))
        val one = ledger.saveSubscription(original, null, null)
        val switched = original.copy(templateId = server.id,
            fieldValues = original.fieldValues + (server.id to mapOf(host to "云服务乙")))
        val two = one.saveSubscription(switched, original, null)
        val updatedDomain = domain.copy(fields = domain.fields + FieldDefinition("link", "管理链接", FieldType.LINK, required = true))
        val stricter = two.saveFieldTemplate(updatedDomain, domain)
        assertThrows(IllegalArgumentException::class.java) {
            stricter.saveSubscription(switched.copy(templateId = domain.id), switched, null)
        }
        val existing = one.saveFieldTemplate(updatedDomain, domain).saveSubscription(original.copy(name = "工作域名"), original, null)
        assertEquals("注册商甲", existing.subscriptions.getValue(original.id).fieldValues.getValue(domain.id).getValue(registrar))
        assertEquals("云服务乙", stricter.subscriptions.getValue(original.id).fieldValues.getValue(server.id).getValue(host))
        assertThrows(IllegalArgumentException::class.java) {
            ledger.saveFieldTemplate(domain.copy(fields = listOf(registrarField.copy(type = FieldType.NUMBER))), domain)
        }
    }
}
