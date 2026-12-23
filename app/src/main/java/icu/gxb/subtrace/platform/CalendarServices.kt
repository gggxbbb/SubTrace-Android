package icu.gxb.subtrace.platform

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.provider.CalendarContract
import kotlinx.coroutines.runBlocking

/** 账户只标识本机日历的所有者。用户在应用内明确授权后创建账户。 */
class CalendarAccountService : Service() {
    private val authenticator by lazy {
        object : AbstractAccountAuthenticator(this) {
            private fun unsupported() = Bundle().apply {
                putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
                putString(AccountManager.KEY_ERROR_MESSAGE, "请在 SubTrace 的「设置 → 通知 → 系统日历」中管理账户")
            }

            override fun addAccount(r: AccountAuthenticatorResponse, type: String, token: String?,
                features: Array<out String>?, options: Bundle?) = unsupported()
            override fun editProperties(r: AccountAuthenticatorResponse, type: String) = unsupported()
            override fun confirmCredentials(r: AccountAuthenticatorResponse, account: Account, options: Bundle?) = unsupported()
            override fun getAuthToken(r: AccountAuthenticatorResponse, account: Account, token: String, options: Bundle?) = unsupported()
            override fun getAuthTokenLabel(token: String) = token
            override fun updateCredentials(r: AccountAuthenticatorResponse, account: Account, token: String?, options: Bundle?) = unsupported()
            override fun hasFeatures(r: AccountAuthenticatorResponse, account: Account, features: Array<out String>) =
                Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, features.isEmpty()) }
        }
    }

    override fun onBind(intent: Intent) = authenticator.iBinder
}

class CalendarSyncService : Service() {
    private val adapter by lazy {
        object : AbstractThreadedSyncAdapter(this, true) {
            override fun onPerformSync(account: Account, extras: Bundle, authority: String,
                provider: ContentProviderClient, result: SyncResult) {
                if (account != SubscriptionCalendar.account(context) || authority != CalendarContract.AUTHORITY) {
                    result.stats.numAuthExceptions++
                    return
                }
                try {
                    runBlocking { SubscriptionCalendar.refresh(context) }
                } catch (_: SecurityException) {
                    result.stats.numAuthExceptions++
                } catch (_: java.io.IOException) {
                    result.stats.numIoExceptions++
                } catch (_: Exception) {
                    result.databaseError = true
                }
            }
        }
    }

    override fun onBind(intent: Intent) = adapter.syncAdapterBinder
}
