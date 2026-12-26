package icu.gxb.subtrace.ui

import android.content.Context
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarDefaults
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.runtime.NavEntry
import androidx.navigationevent.NavigationEvent
import icu.gxb.subtrace.R
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.RevisionReceipt
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.backupPolicy
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.platform.ReminderDestination
import icu.gxb.subtrace.platform.ReminderProof
import icu.gxb.subtrace.platform.rememberReminderPermission
import icu.gxb.subtrace.platform.matchesReminder
import icu.gxb.subtrace.platform.matchesNotice
import icu.gxb.subtrace.platform.ReminderDevice
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import icu.gxb.subtrace.platform.ExchangeUpdates
import icu.gxb.subtrace.platform.ExchangeAuthorization
import icu.gxb.subtrace.platform.exchangeSourceIdentity
import icu.gxb.subtrace.platform.AutomaticBackups
import icu.gxb.subtrace.platform.rememberBusinessDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
internal enum class Page(val title: String) {
    RECENT("近期"),
    SUBSCRIPTIONS("订阅"), SUBSCRIPTION("订阅详情"), EDIT_SUBSCRIPTION("编辑订阅"),
    ENTITLEMENTS("权益管理"),
    FUNDS("资金明细"),
    TRANSFER_SUBSCRIPTION("合并或拆分订阅"),
    PAYMENT("付费详情"), EDIT_PAYMENT("编辑付费"), BUNDLES("联合会员"),
    BUNDLE("联合会员详情"), EDIT_BUNDLE("编辑联合会员"), REPORTS("报表"),
    SETTINGS("设置"), HISTORY("修改历史"), HISTORICAL_LEDGER("历史账本"), CATEGORIES("分类管理"),
    FIELD_TEMPLATES("字段模板"), EDIT_FIELD_TEMPLATE("编辑字段模板"),
    SERVICE_TEMPLATES("服务模板"), EDIT_SERVICE_TEMPLATE("编辑服务模板"),
    BUDGETS("预算"), EDIT_BUDGET("编辑预算"), YEAR_REVIEW("年度回顾"),
    REMINDER_CHECK("检查提醒"),
}

@Serializable
internal data class Screen(val page: Page, val id: String = "", val related: String = "", val renewalDay: Long? = null,
                           val renewalProof: ReminderProof? = null, val visit: String = "", val period: SpendingPeriod? = null) : NavKey

internal val LocalLedgerBottomInset = compositionLocalOf { 0.dp }

internal class LedgerActions(
    val store: LedgerStore,
    private val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
) {
    var busy by mutableStateOf(false)
        private set
    var credentialReview by mutableStateOf<CredentialReview?>(null)
        private set
    var backRequest by mutableStateOf<BackRequest?>(null)
        private set
    var reminderPermissionRequested by mutableStateOf(false)
        private set
    val formReviews = mutableStateMapOf<String, Pair<PreparedScreenChange, String>>()
    private var feedback: Job? = null

    class BackRequest(val tab: Page, val screen: Screen)

    fun requestBack(tab: Page, screen: Screen) { backRequest = BackRequest(tab, screen) }

    fun consumeBack(request: BackRequest) {
        if (backRequest === request) backRequest = null
    }

    fun requestReminderPermission() { reminderPermissionRequested = true }

    fun consumeReminderPermission() { reminderPermissionRequested = false }

    enum class CredentialAction(val confirm: String, val cancel: String) {
        SAVE("仍然保存", "返回修改"), IMPORT("仍然导入", "取消导入"), HISTORY("继续写入", "取消"),
    }

    class CredentialReview(val fields: Set<String>, val action: CredentialAction) {
        val decision = CompletableDeferred<Boolean>()
    }

    suspend fun confirmCredentials(fields: Set<String>, action: CredentialAction = CredentialAction.SAVE): Boolean {
        if (fields.isEmpty()) return true
        val pending = CredentialReview(fields, action)
        credentialReview = pending
        return try {
            pending.decision.await()
        } finally {
            credentialReview = null
        }
    }

    suspend fun commit(description: String, transform: (LedgerState) -> LedgerState) {
        store.updateWithReceipt(description, { confirmCredentials(it) }, transform)
    }

    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                tell(error.message ?: "请检查输入")
            } catch (error: IllegalStateException) {
                tell(error.message ?: "操作失败")
            } catch (error: IOException) {
                tell(error.message ?: "文件读写失败")
            } catch (_: SecurityException) {
                tell("系统未授予文件访问权限，请重新选择文件")
            } finally {
                busy = false
            }
        }
    }

    fun update(description: String, done: () -> Unit = {}, transform: (LedgerState) -> LedgerState) = run {
        commit(description, transform)
        done()
    }

    fun updatePresentation(description: String, transform: (PresentationPreferences) -> PresentationPreferences) {
        scope.launch {
            try {
                store.update(description) { it.copy(presentation = transform(it.presentation)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                tell(error.message ?: "无法保存界面偏好")
            } catch (error: IllegalArgumentException) {
                tell(error.message ?: "界面偏好无效")
            } catch (error: IllegalStateException) {
                tell(error.message ?: "无法保存界面偏好")
            }
        }
    }

    fun updateWithUndo(
        description: String,
        message: String,
        done: () -> Unit = {},
        transform: (LedgerState) -> LedgerState,
    ) = run {
        val receipt = store.updateWithReceipt(description, { confirmCredentials(it) }, transform) ?: return@run
        finishWithUndo(receipt, message, done)
    }

    suspend fun savePreparedWithUndo(prepared: PreparedScreenChange, message: String, done: () -> Unit, warningsConfirmed: Boolean = false) {
        val receipt = store.commitPrepared(prepared, warningsConfirmed) { confirmCredentials(it) }
        finishWithUndo(receipt, message, done)
    }

    suspend fun savePrepared(prepared: PreparedScreenChange, warningsConfirmed: Boolean = false, done: () -> Unit) {
        store.commitPrepared(prepared, warningsConfirmed) { confirmCredentials(it) }
        done()
    }

    private fun finishWithUndo(receipt: RevisionReceipt, message: String, done: () -> Unit) {
        done()
        showFeedback {
            if (snackbar.showSnackbar(
                    message, actionLabel = "撤销", withDismissAction = true, duration = SnackbarDuration.Long,
                ) == SnackbarResult.ActionPerformed
            ) {
                scope.launch {
                    snapshotFlow { busy }.first { !it }
                    run {
                        if (store.undoRevision(receipt) { confirmCredentials(it, CredentialAction.HISTORY) }) {
                            tell("已撤销")
                        } else tell("账本已有新变更，请在修改历史中撤销此次操作")
                    }
                }
            }
        }
    }

    fun tell(message: String) {
        showFeedback { snackbar.showSnackbar(message) }
    }

    private fun showFeedback(show: suspend () -> Unit) {
        feedback?.cancel()
        snackbar.currentSnackbarData?.dismiss()
        feedback = scope.launch { show() }
    }
}

private val destinations = listOf(Page.RECENT, Page.SUBSCRIPTIONS, Page.REPORTS)

private val Page.navigationPage get() = if (this == Page.BUNDLES) Page.SUBSCRIPTIONS else this

@Composable
private fun LedgerLoadProblem(problem: RepositoryState, actions: LedgerActions) {
    val resolver = LocalContext.current.contentResolver
    var rawSaved by remember(problem) { mutableStateOf(false) }
    val message = when (problem) {
        is RepositoryState.RecoveryRequired -> problem.message
        is RepositoryState.Unsupported -> problem.message
        is RepositoryState.Error -> problem.message
        else -> return
    }
    val recoverable = problem is RepositoryState.RecoveryRequired && problem.inspection?.incompleteTail == true
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) actions.run {
            actions.store.exportRaw(resolver, uri)
            rawSaved = true
            actions.tell("原始账本已导出并校验")
        }
    }
    ScrollPage {
        Text("账本无法打开", style = MaterialTheme.typography.headlineSmall)
        Text(message, style = MaterialTheme.typography.bodyLarge)
        if (recoverable) {
            Text("导出原始账本后，可以恢复至最后一个完整提交版本。")
        }
        Button(onClick = { export.launch("SubTrace-原始账本-${System.currentTimeMillis()}.jsonl") }, enabled = !actions.busy) {
            Text("导出原始账本")
        }
        if (recoverable) OutlinedButton(onClick = {
            actions.run { actions.store.recoverTail() }
        }, enabled = !actions.busy && rawSaved) { Text("恢复完整版本") }
        TextButton(onClick = { actions.run { actions.store.retryLoad() } }, enabled = !actions.busy) { Text("重新读取") }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun SubTraceApp(
    actions: LedgerActions,
    ledgerState: StateFlow<LedgerState?>,
    requestedSubscription: ReminderDestination?,
    pages: LedgerPageCache,
    pendingImport: PendingImport,
    requestHandled: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val store = actions.store
    val reminderPermission = rememberReminderPermission()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val state by ledgerState.collectAsStateWithLifecycle()
    val today = rememberBusinessDay((state?.businessSettings ?: BusinessSettings()).zone)
    val subscriptions = rememberNavBackStack(Screen(Page.SUBSCRIPTIONS))
    val recent = rememberNavBackStack(Screen(Page.RECENT))
    val bundles = rememberNavBackStack(Screen(Page.BUNDLES))
    val reports = rememberNavBackStack(Screen(Page.REPORTS))
    var home by rememberSaveable { mutableStateOf(Page.RECENT) }
    var homeInitialized by rememberSaveable { mutableStateOf(false) }
    var recentRequest by rememberSaveable { mutableStateOf(0) }
    var library by rememberSaveable { mutableStateOf(Page.SUBSCRIPTIONS) }
    var session by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(state?.presentation?.defaultPage, homeInitialized) {
        if (!homeInitialized && state != null) {
            home = Page.valueOf(requireNotNull(state).presentation.defaultPage)
            homeInitialized = true
        }
    }
    fun stackFor(tab: Page) = when (tab) {
        Page.RECENT -> recent
        Page.BUNDLES -> bundles
        Page.REPORTS -> reports
        else -> subscriptions
    }
    val stack = stackFor(home)
    val tabStates = key(session) { rememberSaveableStateHolder() }
    val editorDrafts = remember(session) { mutableMapOf<Pair<Page, Screen>, EditorDraft>() }
    SideEffect { editorDrafts.keys.removeAll { (tab, route) -> route !in stackFor(tab) } }
    val screen = stack.last() as Screen
    val backupDirectory by AutomaticBackups.state(context).collectAsStateWithLifecycle()
    val snackbar = actions.snackbar
    val scope = rememberCoroutineScope()
    val liveRepositoryState = store.repositoryStatus.collectAsStateWithLifecycle()
    val repositoryState = liveRepositoryState.value
    if (repositoryState !is RepositoryState.Ready) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (repositoryState == RepositoryState.Loading) LoadingLedger()
                else LedgerLoadProblem(repositoryState, actions)
            }
        }
        return
    }
    val backupLedgerId = repositoryState.ledger.facts.ledgerId.value
    val launchImport = rememberBackupImport(actions, pendingImport)
    LaunchedEffect(pendingImport.restoredPage) {
        val destination = pendingImport.restoredPage ?: return@LaunchedEffect
        for (target in listOf(subscriptions, recent, bundles, reports)) {
            while (target.size > 1) target.removeAt(target.lastIndex)
        }
        actions.formReviews.clear()
        session++
        recentRequest = 0
        library = if (destination == Page.BUNDLES) Page.BUNDLES else Page.SUBSCRIPTIONS
        home = destination
        homeInitialized = true
        pendingImport.restoredPage = null
    }
    val pendingCount by remember(context, backupLedgerId) {
        ReminderDevice.changes(context).map { ReminderDevice.pending(context, backupLedgerId).size }
            .distinctUntilChanged().flowOn(kotlinx.coroutines.Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = 0)
    val exchangeGrant by ExchangeAuthorization.state(context).collectAsStateWithLifecycle()
    val exchangeSource = state?.fx?.apiTemplate?.let(repositoryState.ledger::exchangeSourceIdentity)
    LaunchedEffect(exchangeSource, state?.fx, state?.rates, exchangeGrant) {
        if (exchangeSource != null) ExchangeUpdates.schedule(context, store.currencyRequest())
    }
    val currentBackupPolicy = remember(repositoryState.ledger.settings) { backupPolicy(repositoryState.ledger.settings) }
    val backupPermission = remember(backupDirectory.directory, lifecycleState, backupLedgerId, backupDirectory.failure) {
        AutomaticBackups.hasPermission(context, backupDirectory.directory, backupLedgerId)
    }
    LaunchedEffect(currentBackupPolicy, backupDirectory.directory, backupDirectory.passphrase?.id, backupPermission, backupLedgerId) {
        AutomaticBackups.schedule(context, currentBackupPolicy, backupLedgerId)
    }
    val privacyPreferences = remember(context) { context.getSharedPreferences("privacy_notices", 0) }
    val credentialNotice = remember(actions, privacyPreferences) {
        {
            if (!privacyPreferences.getBoolean("credential_notice_seen", false)) {
                privacyPreferences.edit().putBoolean("credential_notice_seen", true).apply()
                actions.tell(CREDENTIAL_NOTICE)
            }
        }
    }
    actions.credentialReview?.let { review ->
        val location = review.fields.sorted().joinToString("、")
        val history = if (review.action == LedgerActions.CredentialAction.SAVE) "" else "\n历史版本也可能保留这些内容。"
        ConfirmDialog("发现疑似敏感信息", "$location\n$CREDENTIAL_NOTICE$history", review.action.confirm,
            dismiss = { review.decision.complete(false) }, destructive = true,
            dismissLabel = review.action.cancel) {
            review.decision.complete(true)
        }
    }
    fun push(tab: Page, destination: Screen) {
        val path = stackFor(tab)
        if ((path.last() as Screen).copy(visit = "") == destination) return
        path.add(if (destination in path) destination.copy(visit = icu.gxb.subtrace.platform.newId()) else destination)
    }
    val navigate: (Screen) -> Unit = { destination -> push(home, destination) }
    val activeTab = home
    val back: () -> Unit = { actions.requestBack(activeTab, screen) }
    val backRequest = actions.backRequest
    LaunchedEffect(backRequest, lifecycleState) {
        if (backRequest != null && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            val target = stackFor(backRequest.tab)
            if (target.size > 1 && target.last() == backRequest.screen) target.removeAt(target.lastIndex)
            actions.consumeBack(backRequest)
        }
    }
    LaunchedEffect(actions.reminderPermissionRequested, lifecycleState) {
        if (actions.reminderPermissionRequested && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            reminderPermission.requestFirst()
            actions.consumeReminderPermission()
        }
    }
    val formBack = remember(home, screen) { FormActions() }
    val activeForm by rememberUpdatedState(Triple(home, screen, formBack))
    val requestBack: () -> Unit = { if (formBack.intercept?.invoke() != true) back() }
    val showHistory: (RecordKind, String) -> Unit = { kind, id ->
        navigate(Screen(Page.HISTORY, id, kind.name))
    }
    var pickingPayment by rememberSaveable(backupLedgerId) { mutableStateOf(false) }
    fun openPayment(ledger: LedgerState, id: String) {
        val subscription = ledger.subscriptions.getValue(id)
        val presentation = SubscriptionDetailQueries(repositoryState.ledger).prepare(subscription,
            ledger.payments.values.filter { it.subscriptionId == id }, today, ledger.fx.baseCurrency)
        navigate(Screen(Page.EDIT_PAYMENT, presentation.editableLifetimeId.orEmpty(), related = id))
    }
    if (pickingPayment) state?.let { ledger ->
        val choices = remember(ledger.subscriptions) { ledger.subscriptions.values.filter {
            it.status != icu.gxb.subtrace.domain.SubscriptionStatus.ARCHIVED
        }.sortedBy { it.name } }
        SubscriptionPicker("记一笔", choices, { pickingPayment = false }) {
            pickingPayment = false
            openPayment(ledger, it.id)
        }
    }
    LaunchedEffect(requestedSubscription, homeInitialized, actions.busy) {
        if (!homeInitialized || actions.busy) return@LaunchedEffect
        if (requestedSubscription != null) {
            if (requestedSubscription.choosePayment) {
                val current = store.awaitState()
                val choices = current.subscriptions.values.filter { it.status != icu.gxb.subtrace.domain.SubscriptionStatus.ARCHIVED }
                when (choices.size) {
                    0 -> navigate(Screen(Page.EDIT_SUBSCRIPTION))
                    1 -> openPayment(current, choices.single().id)
                    else -> pickingPayment = true
                }
                requestHandled()
                return@LaunchedEffect
            }
            val compiled = store.awaitCompiled()
            if (requestedSubscription.ledgerId != null && requestedSubscription.ledgerId != compiled.facts.ledgerId.value) {
                actions.tell("提醒所属账本已更换")
                requestHandled()
                return@LaunchedEffect
            }
            // 在当前编辑页上打开提醒，返回时由原导航项恢复草稿。其他标签的编辑页保持原位。
            val allAtRoot = listOf(recent, subscriptions, bundles, reports).all { it.size == 1 }
            if (requestedSubscription.recent) {
                if (allAtRoot || home == Page.RECENT && recent.size == 1) home = Page.RECENT
                else push(home, Screen(Page.RECENT, related = "reminders"))
                recentRequest++
                requestHandled()
                return@LaunchedEffect
            }
            val proof = requestedSubscription.renewalProof
            val ledger = store.state.first()
            val id = requestedSubscription.subscriptionId
            val validProof = proof != null && compiled.matchesNotice(id, proof)
            if (requestedSubscription.widget && !validProof) {
                actions.tell("事项已更新")
                icu.gxb.subtrace.platform.AgendaWidgets.request(context)
                requestHandled()
                return@LaunchedEffect
            }
            if (proof != null && !validProof) actions.tell("提醒对应的权益或日期已更新")
            val subscription = ledger.subscriptions[id]
            val detail = Screen(Page.SUBSCRIPTION, id)
            val day = requestedSubscription.registerFor
            val register = day != null && compiled.matchesReminder(id, day, proof)
            val target = when {
                requestedSubscription.widget -> detail
                register -> Screen(Page.EDIT_PAYMENT, related = id, renewalDay = day, renewalProof = proof)
                validProof && proof?.kind == icu.gxb.subtrace.data.eventlog.LedgerNoticeKind.CASH_PENDING -> Screen(Page.FUNDS, id, proof.fact)
                else -> detail
            }
            if (subscription != null) {
                if (allAtRoot) {
                    home = Page.SUBSCRIPTIONS
                    push(home, detail)
                }
                push(home, target)
            }
            requestHandled()
        }
    }
    if (home.navigationPage == Page.SUBSCRIPTIONS) SideEffect { library = home }
    val tab = { destination: Page ->
        val page = if (destination == Page.SUBSCRIPTIONS) library else destination
        if (page == home) {
            if (stack.size > 1) requestBack()
            else if (page == Page.RECENT) recentRequest++
        } else home = page
    }
    val size = LocalWindowInfo.current.containerSize
    val window = with(LocalDensity.current) { androidx.compose.ui.unit.DpSize(size.width.toDp(), size.height.toDp()) }
    val wide = window.width >= 600.dp
    val bottomNavigation by rememberUpdatedState(!wide)
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val directive = remember(adaptiveInfo) { calculatePaneScaffoldDirective(adaptiveInfo) }
    val scene = rememberListDetailSceneStrategy<NavKey>(directive = directive)
    val multiPane by rememberUpdatedState(directive.maxHorizontalPartitions > 1)
    val dual = stack.size == 2 && directive.maxHorizontalPartitions > 1 && when (home) {
        Page.SUBSCRIPTIONS -> screen.page == Page.SUBSCRIPTION
        Page.BUNDLES -> screen.page == Page.BUNDLE
        else -> false
    }
    val selectDetail: (Page, String) -> Unit = { page, id ->
        val detail = Screen(page, id)
        if (dual && screen.page == page) stack[stack.lastIndex] = detail else navigate(detail)
    }
    val selectedId by rememberUpdatedState(screen.id.takeIf { dual })
    val openDetail by rememberUpdatedState(selectDetail)
    val businessDay by rememberUpdatedState(today)
    val overview = stack.size == 1 || dual
    val canCreate = state != null && overview && home != Page.REPORTS
    val showCreate = canCreate && if (home == Page.BUNDLES) state?.bundles?.isNotEmpty() == true
        else state?.subscriptions?.isNotEmpty() == true
    var lastCreationTab by rememberSaveable { mutableStateOf(Page.SUBSCRIPTIONS) }
    if (canCreate) SideEffect { lastCreationTab = home }
    val creationTab = if (canCreate) home else lastCreationTab
    val createLabel = if (creationTab == Page.BUNDLES) "新建联合会员" else "新建订阅"
    val create: () -> Unit = {
        if (canCreate) navigate(Screen(if (creationTab == Page.BUNDLES) Page.EDIT_BUNDLE else Page.EDIT_SUBSCRIPTION))
    }
    val welcome: @Composable () -> Unit = {
        WelcomeScreen(create, chooseApp = { navigate(Screen(Page.EDIT_SUBSCRIPTION, related = "chooseApp")) },
            restore = launchImport)
    }
    val activity = LocalActivity.current as? MainActivity
    val shortcut: (KeyEvent) -> Boolean = { event ->
        when {
            event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 -> false
            event.keyCode == KeyEvent.KEYCODE_N && event.hasModifiers(KeyEvent.META_CTRL_ON) && canCreate -> {
                create()
                true
            }
            event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers() && stack.size > 1 -> {
                requestBack()
                true
            }
            else -> false
        }
    }
    SideEffect { activity?.ledgerShortcut = shortcut }
    DisposableEffect(activity) { onDispose { activity?.ledgerShortcut = null } }
    val subFabExpanded = rememberSaveable { mutableStateOf(true) }
    val bundleFabExpanded = rememberSaveable { mutableStateOf(true) }
    val fabExpanded = if (home == Page.BUNDLES) bundleFabExpanded else subFabExpanded
    val listScroll = remember(fabExpanded) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) fabExpanded.value = available.y > 0
                return Offset.Zero
            }
        }
    }
    val motion = MaterialTheme.motionScheme
    val paneAnimation = remember(motion) {
        ListDetailSceneStrategy.paneAnimation(
            enterTransition = fadeIn(motion.fastEffectsSpec()), exitTransition = fadeOut(motion.fastEffectsSpec()),
            boundsAnimationSpec = motion.defaultSpatialSpec(),
        )
    }
    val railPreferences = remember(context) { context.getSharedPreferences("navigation-rail", Context.MODE_PRIVATE) }
    val initialRailValue = remember(railPreferences) {
        if (railPreferences.getBoolean("expanded", false)) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed
    }
    val railState = rememberWideNavigationRailState(initialValue = initialRailValue)
    val railExpanded = railState.currentValue == WideNavigationRailValue.Expanded
    val shortWindow = window.height < 520.dp
    val railMenuInTopBar = wide && window.height < 380.dp
    val railMenu: @Composable () -> Unit = {
        val toggleLabel = if (railExpanded) "收起导航栏" else "展开导航栏"
        ActionHint(toggleLabel) {
            IconButton(onClick = {
                railPreferences.edit().putBoolean("expanded", !railExpanded).apply()
                scope.launch { railState.toggle() }
            }) { Icon(Icons.Rounded.Menu, toggleLabel) }
        }
    }
    val compactOverview = shortWindow || LocalDensity.current.fontScale >= 1.4f
    val createInTopBar = shortWindow || (!wide && (compactOverview || home == Page.RECENT))
    val pinnedScroll = key(home, screen) { TopAppBarDefaults.pinnedScrollBehavior() }
    val title: @Composable () -> Unit = {
        val pageTitle = when {
            overview -> home.navigationPage.title
            screen.page == Page.PAYMENT && state?.payments?.get(screen.id)?.let { it.paidDay == null } == true -> "服务记录详情"
            screen.page == Page.CATEGORIES && screen.id.isNotEmpty() -> state?.categories?.get(screen.id)?.displayName
                ?: if (screen.id == UNCATEGORIZED) "未分类" else screen.page.title
            else -> screenTitle(screen)
        }
        Text(pageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val topActions: @Composable () -> Unit = {
        formBack.save?.let { SaveButton(actions.busy, it) }
        if (showCreate && createInTopBar) ActionHint(createLabel) {
            IconButton(onClick = create) { Icon(Icons.Rounded.Add, createLabel) }
        }
        if (stack.size == 1 && !shortWindow && LocalDensity.current.fontScale < 1.6f) ActionHint("修改历史") {
            IconButton(onClick = { navigate(Screen(Page.HISTORY)) }) {
                Icon(painterResource(R.drawable.ic_history), "修改历史")
            }
        }
        if (overview) ActionHint("设置") {
            IconButton(onClick = { navigate(Screen(Page.SETTINGS)) }) { Icon(Icons.Rounded.Settings, "设置") }
        }
    }
    Row(Modifier.fillMaxSize().onPreInterceptKeyBeforeSoftKeyboard {
        it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ESCAPE && shortcut(it.nativeKeyEvent)
    }.onPreviewKeyEvent { shortcut(it.nativeKeyEvent) }) {
        if (wide) {
            WideNavigationRail(state = railState, colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                arrangement = if (shortWindow) Arrangement.Top else WideNavigationRailDefaults.arrangement,
                header = if (railMenuInTopBar) null else ({
                    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        railMenu()
                        CreationFab(showCreate && !createInTopBar, railExpanded, createLabel, create)
                    }
                })) {
                destinations.forEach { destination ->
                    WideNavigationRailItem(
                        railExpanded = railExpanded,
                        selected = home.navigationPage == destination,
                        onClick = { tab(destination) },
                        icon = { DestinationIcon(destination, home.navigationPage, pendingCount) },
                        label = { Text(destination.title) },
                    )
                }
            }
        }
        Scaffold(
            modifier = Modifier.weight(1f).nestedScroll(pinnedScroll.nestedScrollConnection),
            topBar = {
                TopAppBar(
                    title = title,
                    navigationIcon = {
                        if (stack.size > 1 && !dual) ActionHint("返回") {
                            IconButton(onClick = requestBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
                        } else if (railMenuInTopBar) railMenu()
                    },
                    actions = { topActions() },
                    scrollBehavior = pinnedScroll,
                )
            },
            bottomBar = {
                if (!wide) CompactBottomBar(stack.size == 1, home.navigationPage, pendingCount, tab)
            },
            floatingActionButton = {
                CreationFab(!wide && showCreate && !createInTopBar, fabExpanded.value, createLabel, create)
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            if (state == null || !homeInitialized) {
                Box(Modifier.fillMaxSize().padding(padding)) { LoadingLedger() }
                return@Scaffold
            }
            val direction = LocalLayoutDirection.current
            val forward = if (direction == LayoutDirection.Ltr) 1 else -1
            val shellPadding = PaddingValues(
                start = padding.calculateStartPadding(direction), top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction),
            )
            AnimatedContent(home, modifier = Modifier.fillMaxSize().padding(shellPadding).consumeWindowInsets(shellPadding),
                transitionSpec = {
                    ((fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = .98f))
                        togetherWith fadeOut(motion.fastEffectsSpec())).using(null)
                }, label = "账本导航",
            ) { tabHome ->
                val tabStack = stackFor(tabHome)
                tabStates.SaveableStateProvider(tabHome.name) {
                    NavDisplay(
                        modifier = Modifier.fillMaxSize(),
                        backStack = tabStack,
                        onBack = { if (tabHome == home) requestBack() },
                        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
                        sceneStrategies = listOf(scene),
                        transitionSpec = { axisTransition(motion, forward) },
                        popTransitionSpec = { axisTransition(motion, -forward) },
                        predictivePopTransitionSpec = { edge ->
                            axisTransition(motion, if (edge == NavigationEvent.EDGE_RIGHT) 1 else -1)
                        },
                        entryProvider = { navKey ->
                            val route = navKey as Screen
                            val tabDetail = route.page == Page.SUBSCRIPTION && tabHome == Page.SUBSCRIPTIONS ||
                                route.page == Page.BUNDLE && tabHome == Page.BUNDLES
                            val primaryDetail = tabDetail && tabStack.getOrNull(1) == route
                            val metadata = when {
                                route.page == Page.SUBSCRIPTIONS -> ListDetailSceneStrategy.listPane(tabHome.name) {
                                    EmptyPage("选择订阅以查看详情", ImageVector.vectorResource(R.drawable.ic_subscriptions))
                                }
                                route.page == Page.BUNDLES -> ListDetailSceneStrategy.listPane(tabHome.name) {
                                    EmptyPage("选择联合会员以查看详情", ImageVector.vectorResource(R.drawable.ic_layers))
                                }
                                primaryDetail -> ListDetailSceneStrategy.detailPane(tabHome.name)
                                else -> emptyMap()
                            }
                            val contentKey = if (primaryDetail) "${tabHome.name}-detail" else route.toString()
                            NavEntry(navKey, contentKey = contentKey, metadata = metadata + paneAnimation) {
                                val ledger = state ?: return@NavEntry
                                val currentCompiled = (liveRepositoryState.value as? RepositoryState.Ready)?.ledger ?: return@NavEntry
                                val rootPage = route == tabStack.first()
                                val bottom = padding.calculateBottomPadding()
                                val listInset = if (rootPage && !bottomNavigation) bottom else 0.dp
                                val routePadding = PaddingValues(bottom = bottom - listInset)
                                val observeScroll = if (rootPage && tabHome.navigationPage == Page.SUBSCRIPTIONS) Modifier.nestedScroll(listScroll) else Modifier
                                val (activeTab, activeRoute, activeGuard) = activeForm
                                val isActiveRoute = tabHome == activeTab && route == activeRoute
                                val closeDetail = back.takeIf { primaryDetail && multiPane && isActiveRoute }
                                val draft = remember(editorDrafts, tabHome, route) {
                                    when (route.page) {
                                        Page.EDIT_SUBSCRIPTION, Page.EDIT_PAYMENT, Page.EDIT_BUNDLE, Page.EDIT_SERVICE_TEMPLATE ->
                                            editorDrafts.getOrPut(tabHome to route) { EditorDraft() }
                                        else -> null
                                    }
                                }
                                Box(Modifier.fillMaxSize().padding(routePadding)
                                    .consumeWindowInsets(PaddingValues(bottom = bottom))
                                    .windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom)).then(observeScroll)) {
                                    CompositionLocalProvider(
                                        LocalLedger provides ledger,
                                        LocalLedgerBottomInset provides listInset,
                                        LocalFormActions provides activeGuard.takeIf { isActiveRoute },
                                        LocalEditorDraft provides draft,
                                        LocalCredentialNotice provides credentialNotice,
                                    ) {
                                        val changeLibrary: (Page) -> Unit = { target ->
                                            if (tabHome == home && target != home) home = target
                                        }
                                        when (route.page) {
                                            Page.RECENT -> RecentScreen(currentCompiled, businessDay, welcome,
                                                request = if (isActiveRoute) recentRequest else 0,
                                                requestHandled = { recentRequest = 0 },
                                                openReport = { navigate(Screen(Page.REPORTS, related = "month")) },
                                                feedback = actions::tell, navigate = navigate)
                                            Page.SUBSCRIPTIONS -> LibraryPane(tabHome, changeLibrary) {
                                                SubscriptionList(currentCompiled, businessDay, selectedId, pages = pages, compactOverview = compactOverview,
                                                    welcome = welcome,
                                                    onPreferencesChanged = { preferences -> actions.updatePresentation("修改订阅列表偏好") { it.copy(directory = preferences) } }) {
                                                    openDetail(Page.SUBSCRIPTION, it)
                                                }
                                            }
                                            Page.SUBSCRIPTION -> LedgerDetailContent(route.id, primaryDetail && multiPane) { id ->
                                                SubscriptionDetail(ledger, id, businessDay, actions, navigate, back, showHistory, closeDetail)
                                            }
                                            Page.EDIT_SUBSCRIPTION -> SubscriptionForm(ledger, route.id, actions, back, reminderPermission,
                                                chooseAppInitially = route.related == "chooseApp")
                                            Page.ENTITLEMENTS -> ServiceLifecycleScreen(ledger, route.id, actions)
                                            Page.FUNDS -> FundsScreen(ledger, route.id, route.related, actions)
                                            Page.TRANSFER_SUBSCRIPTION -> SubscriptionTransferScreen(ledger, route.id, actions) { target ->
                                                while (tabStack.size > 1) tabStack.removeAt(tabStack.lastIndex)
                                                navigate(Screen(Page.SUBSCRIPTION, target))
                                            }
                                            Page.PAYMENT -> PaymentDetail(ledger, route.id, actions, navigate, back, showHistory)
                                            Page.EDIT_PAYMENT -> PaymentForm(ledger, route.id, route.related, actions, back,
                                                route.renewalDay, route.renewalProof)
                                            Page.BUNDLES -> LibraryPane(tabHome, changeLibrary) {
                                                BundleList(ledger, selectedId, create) { openDetail(Page.BUNDLE, it) }
                                            }
                                            Page.BUNDLE -> LedgerDetailContent(route.id, primaryDetail && multiPane) { id ->
                                                BundleDetail(ledger, id, actions, navigate, back, showHistory, closeDetail)
                                            }
                                            Page.EDIT_BUNDLE -> BundleForm(ledger, route.id, actions, back, route.related) { purchase ->
                                                tabStack[tabStack.lastIndex] = Screen(Page.BUNDLE, purchase)
                                            }
                                            Page.REPORTS -> ReportScreen(ledger, currentCompiled, actions, businessDay, pages = pages,
                                                currentMonth = route.related == "month",
                                                openPlanning = navigate,
                                                openCashFact = { fact ->
                                                    val owner = currentCompiled.cashFactOwner(LedgerId(fact))
                                                    if (owner != null) navigate(Screen(Page.FUNDS, owner.value, fact)) else showHistory(RecordKind.FACT, fact)
                                                },
                                                onPreferencesChanged = { preferences -> actions.updatePresentation("修改报表偏好") { it.copy(reports = preferences) } },
                                                openPayment = { if (it in ledger.payments) navigate(Screen(Page.PAYMENT, it)) else showHistory(RecordKind.PAYMENT, it) },
                                                openBundle = {
                                                    if (it in ledger.bundles) navigate(Screen(Page.BUNDLE, it))
                                                    else showHistory(RecordKind.BUNDLE, it)
                                                },
                                            ) { if (it in ledger.subscriptions) navigate(Screen(Page.SUBSCRIPTION, it)) else showHistory(RecordKind.SUBSCRIPTION, it) }
                                            Page.BUDGETS, Page.YEAR_REVIEW -> SpendingScreen(ledger, currentCompiled, businessDay,
                                                requireNotNull(route.period), route.page == Page.YEAR_REVIEW, navigate)
                                            Page.EDIT_BUDGET -> BudgetForm(ledger, route.id, requireNotNull(route.period).period, actions, back) { period ->
                                                val index = tabStack.indexOf(route) - 1
                                                if (index >= 0 && period != route.period.period) {
                                                    tabStack[index] = Screen(Page.BUDGETS, period = route.period.copy(period = period),
                                                        visit = icu.gxb.subtrace.platform.newId())
                                                }
                                                back()
                                            }
                                            Page.SETTINGS -> SettingsScreen(ledger, actions, pendingImport,
                                                ledgerId = currentCompiled.facts.ledgerId.value,
                                                launchImport = launchImport,
                                                showHistory = { navigate(Screen(Page.HISTORY)) },
                                                showCategories = { navigate(Screen(Page.CATEGORIES)) },
                                                showServiceTemplates = { navigate(Screen(Page.SERVICE_TEMPLATES)) },
                                                showReminderCheck = { navigate(Screen(Page.REMINDER_CHECK)) },
                                                showFieldTemplates = { navigate(Screen(Page.FIELD_TEMPLATES)) })
                                            Page.REMINDER_CHECK -> ReminderCheckScreen()
                                            Page.CATEGORIES -> SubscriptionCategoriesScreen(ledger, actions, route.id,
                                                open = { navigate(Screen(Page.CATEGORIES, it)) }, back = back)
                                            Page.FIELD_TEMPLATES -> FieldTemplateList(ledger) { navigate(Screen(Page.EDIT_FIELD_TEMPLATE, it)) }
                                            Page.SERVICE_TEMPLATES -> ServiceTemplateList(ledger, navigate)
                                            Page.EDIT_SERVICE_TEMPLATE -> ServiceTemplateForm(ledger, currentCompiled, businessDay,
                                                route.id, route.related, actions, back)
                                            Page.EDIT_FIELD_TEMPLATE -> FieldTemplateForm(ledger, route.id, actions, back)
                                            Page.HISTORY -> HistoryScreen(actions,
                                                record = route.related.takeIf { it.isNotEmpty() && it != "revision" }?.let {
                                                    RecordRef(RecordKind.valueOf(it), route.id)
                                                },
                                                initialRevisionId = route.id.takeIf { route.related == "revision" },
                                                openRevision = { navigate(Screen(Page.HISTORY, it, "revision")) },
                                                openSnapshot = { navigate(Screen(Page.HISTORICAL_LEDGER, it.id, it.occurredAt.toString())) })
                                            Page.HISTORICAL_LEDGER -> HistoricalLedgerScreen(actions, route.id, route.related.toLong())
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactBottomBar(visible: Boolean, home: Page, pendingCount: Int, tab: (Page) -> Unit) {
    val motion = MaterialTheme.motionScheme
    val background by animateColorAsState(
        if (visible) ShortNavigationBarDefaults.containerColor else Color.Transparent,
        motion.fastEffectsSpec(),
        label = "底栏背景",
    )
    Box(Modifier.background(background).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
        AnimatedVisibility(
            visible = visible,
            enter = expandVertically(motion.fastSpatialSpec(), expandFrom = Alignment.Bottom) +
                slideInVertically(motion.fastSpatialSpec()) { it } + fadeIn(motion.fastEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec(), shrinkTowards = Alignment.Bottom) +
                slideOutVertically(motion.fastSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
        ) {
            ShortNavigationBar {
                destinations.forEach { destination ->
                    ShortNavigationBarItem(
                        selected = home.navigationPage == destination,
                        onClick = { tab(destination) },
                        icon = { DestinationIcon(destination, home.navigationPage, pendingCount) },
                        label = { Text(destination.title) },
                    )
                }
            }
        }
    }
}

private fun axisTransition(motion: MotionScheme, direction: Int): ContentTransform =
    if (motion === NoMotion) EnterTransition.None togetherWith ExitTransition.None
    else (slideInHorizontally(motion.defaultSpatialSpec()) { direction * it / 12 } + fadeIn(motion.fastEffectsSpec()))
        .togetherWith(slideOutHorizontally(motion.defaultSpatialSpec()) { -direction * it / 12 } + fadeOut(motion.fastEffectsSpec()))

@Composable
private fun LedgerDetailContent(id: String, split: Boolean, content: @Composable (String) -> Unit) {
    if (split) {
        val motion = MaterialTheme.motionScheme
        AnimatedContent(id, transitionSpec = {
            (fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())).using(null)
        }, label = "详情切换") { content(it) }
    } else content(id)
}

@Composable
private fun CreationFab(visible: Boolean, expanded: Boolean, label: String, onClick: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(visible,
        enter = scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
        exit = scaleOut(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
    ) {
        ActionHint(label) {
            SmallExtendedFloatingActionButton(
                modifier = Modifier.semantics { contentDescription = label },
                onClick = onClick, expanded = expanded,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                icon = { Icon(Icons.Rounded.Add, null) },
                text = {
                    AnimatedContent(label, transitionSpec = {
                        (fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()))
                            .using(SizeTransform { _, _ -> motion.fastSpatialSpec() })
                    }, label = "新建按钮") { Text(it, maxLines = 1) }
                },
            )
        }
    }
}

private fun screenTitle(screen: Screen): String = when (screen.page) {
    Page.EDIT_SUBSCRIPTION -> if (screen.id.isEmpty()) "新建订阅" else screen.page.title
    Page.EDIT_PAYMENT -> if (screen.id.isEmpty()) "记一笔" else "编辑记录"
    Page.EDIT_BUNDLE -> if (screen.id.isEmpty()) "新建联合会员" else screen.page.title
    Page.EDIT_FIELD_TEMPLATE -> if (screen.id.isEmpty()) "新建字段模板" else screen.page.title
    Page.EDIT_SERVICE_TEMPLATE -> if (screen.id.isEmpty()) "新建服务模板" else screen.page.title
    Page.EDIT_BUDGET -> if (screen.id.isEmpty()) "新建预算" else screen.page.title
    else -> screen.page.title
}

@Composable
private fun DestinationIcon(destination: Page, home: Page, pendingCount: Int) {
    val active = destination == home
    when (destination) {
        Page.RECENT -> BadgedBox(badge = {
            if (pendingCount > 0) Badge { Text(if (pendingCount > 99) "99+" else pendingCount.toString()) }
        }) { Icon(Icons.Rounded.DateRange, if (pendingCount > 0) "${pendingCount} 项待处理" else null) }
        Page.SUBSCRIPTIONS -> Icon(painterResource(if (active) R.drawable.ic_subscriptions_selected else R.drawable.ic_subscriptions), null)
        Page.REPORTS -> Icon(painterResource(if (active) R.drawable.ic_assessment_selected else R.drawable.ic_assessment), null)
        else -> error("无效的主导航页面")
    }
}

@Composable
internal fun CloseDetailButton(close: () -> Unit) {
    ActionHint("关闭详情") {
        IconButton(onClick = close) { Icon(Icons.Rounded.Close, "关闭详情") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionHint(label: String, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(), content = content)
}
