package icu.gxb.subtrace

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** 桌面静态快捷方式会清空其目标任务，使用独立入口保护主界面的编辑草稿。 */
class PaymentShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java)
            .setAction(RECORD_PAYMENT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    companion object {
        const val RECORD_PAYMENT = "icu.gxb.subtrace.action.RECORD_PAYMENT"
    }
}
