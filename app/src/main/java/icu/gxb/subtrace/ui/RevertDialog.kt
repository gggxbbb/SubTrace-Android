package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.RevertPreview
import icu.gxb.subtrace.data.UpgradeRevertChoice
import icu.gxb.subtrace.domain.FieldTemplate

@Composable
internal fun RevertDialog(id: String, actions: LedgerActions, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>, dismiss: () -> Unit) {
    var choices by rememberSaveable(id) { mutableStateOf(mapOf<String, String>()) }
    var expectedHead by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var preview by remember(id, choices) { mutableStateOf<RevertPreview?>(null) }
    var error by remember(id, choices) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, choices) {
        try {
            val result = actions.store.previewRevert(id, choices.mapValues { (_, choice) ->
                when (choice) {
                    "keep" -> UpgradeRevertChoice.KeepPayment
                    "remove" -> UpgradeRevertChoice.RemovePayment
                    else -> UpgradeRevertChoice.UseSource(choice.removePrefix("source/").ifEmpty { null })
                }
            })
            if (expectedHead != null && expectedHead != result.expectedHead) error = "账本已更新，请重新打开预览"
            else {
                expectedHead = result.expectedHead
                preview = result
            }
        } catch (invalid: IllegalArgumentException) {
            error = invalid.message ?: "无法预览这次撤销"
        }
    }
    val result = preview
    AlertDialog(onDismissRequest = { if (!actions.busy) dismiss() }, title = { Text("撤销此次操作") }, text = {
        if (result == null) Text(error ?: "正在计算撤销影响…")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(result.description) }
            result.categorySummary?.let { item { Text(it) } }
            items(result.dependencies, key = { "dependency/${it.payment.id}" }) { dependency ->
                val payment = dependency.payment
                val options = buildMap {
                    put("keep", "保留付款与服务期，解除抵扣")
                    for (source in dependency.sources) put("source/${source.paymentId.orEmpty()}",
                        "使用 ${source.planName} 抵扣 · ${dateText(source.startDay)} 至 ${dateText(source.endDay)}")
                    put("remove", "一并撤销这笔服务记录")
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(listOfNotNull(payment.planName, payment.amount?.let { "实付 ${it.currency} ${it.amount}" }).joinToString(" · "))
                    Text(servicePeriodText(payment.startDay, payment.endDay))
                    SelectField("后续升级的抵扣关系", choices[payment.id] ?: "keep", options.keys.toList(),
                        { options[it] ?: "重新选择抵扣来源" }) {
                        choices = choices + (payment.id to it)
                    }
                }
            }
            items(result.preserved) { Text(it) }
            items(result.changes, key = { "change/${it.record.kind}/${it.record.id}" }) { HistoryDifference(it, names, templates) }
            items(result.planEffects, key = { "plan/${it.paymentId}" }) { PlanCostDifference(it) }
            result.blockedReason?.let { item { Text(it) } }
            if (result.changes.isEmpty() && result.categorySummary == null && result.blockedReason == null && result.preserved.isEmpty()) {
                item { Text("这次操作已被后续修改取代") }
            }
        }
    }, confirmButton = {
        if (result?.canApply == true) TextButton(enabled = !actions.busy, onClick = {
            actions.run {
                if (!actions.confirmCredentials(result.credentialLocations, LedgerActions.CredentialAction.HISTORY)) return@run
                actions.store.revert(result, credentialsConfirmed = true)
                dismiss()
                actions.changed()
                actions.tell("已保存撤销记录")
            }
        }) { Text("确认撤销") }
    }, dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("关闭") } })
}
