package icu.gxb.subtrace.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import icu.gxb.subtrace.R
import icu.gxb.subtrace.ui.SubTraceTheme
import icu.gxb.subtrace.ui.currentSnoozeChoices
import icu.gxb.subtrace.ui.label
import icu.gxb.subtrace.ui.reminderMomentText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val SHOW_REMINDER_SNOOZE = "icu.gxb.subtrace.action.SNOOZE_REMINDER"
internal const val SHOW_REMINDER_CLOSE = "icu.gxb.subtrace.action.CLOSE_REMINDER"

class ReminderNotificationActivity : ComponentActivity() {
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = requireNotNull(intent.getStringExtra(EXTRA_REMINDER_TOKEN))
        val card = reminderNotificationBinding(applicationContext, token)?.members?.values?.singleOrNull()
        val entry = card?.let { reminder ->
            ReminderDevice.pendingEntries(applicationContext, reminder.proof.ledgerId)
                .singleOrNull { it.card.key == reminder.key && it.card.proof == reminder.proof }
        }
        if (entry == null) {
            Toast.makeText(applicationContext, R.string.reminder_changed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val close = intent.action == SHOW_REMINDER_CLOSE
        val reminderOptions = ReminderDevice.options(applicationContext)
        setContent {
            SubTraceTheme(isSystemInDarkTheme()) {
                AlertDialog(
                    onDismissRequest = { if (!busy) finish() },
                    title = { Text(stringResource(if (close) R.string.reminder_close_period else R.string.reminder_snooze)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(entry.card.name)
                            if (!close) {
                                val choices = currentSnoozeChoices(reminderOptions, entry.until)
                                if (choices.isEmpty()) Text("本期已无可用提醒时间")
                                for (choice in choices) {
                                    TextButton(onClick = { apply(token, choice.action) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                        Column {
                                            Text(stringResource(choice.label))
                                            Text(reminderMomentText(choice.at))
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (close) TextButton(onClick = { apply(token, ReminderAction.CLOSE) }, enabled = !busy) {
                            Text(stringResource(R.string.reminder_confirm_close))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { finish() }, enabled = !busy) { Text(stringResource(R.string.reminder_cancel)) }
                    },
                )
            }
        }
    }

    private fun apply(token: String, action: ReminderAction) {
        busy = true
        lifecycleScope.launch {
            val changed = withContext(Dispatchers.IO) { ReminderDevice.actNotification(applicationContext, token, action) }
            if (!changed) Toast.makeText(applicationContext, R.string.reminder_changed, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}

class ReminderNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(EXTRA_REMINDER_TOKEN) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReminderDevice.actNotification(context.applicationContext, token, ReminderAction.DISMISS)
            } finally {
                pending.finish()
            }
        }
    }
}
