package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.runtime.entryProvider
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.ExchangeUpdates
import icu.gxb.subtrace.platform.rememberBusinessDay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
internal enum class Page(val title: String) {
    SUBSCRIPTIONS("订阅"), SUBSCRIPTION("订阅详情"), EDIT_SUBSCRIPTION("编辑订阅"),
    PAYMENT("付费详情"), EDIT_PAYMENT("编辑付费"), BUNDLES("联合会员"),
    BUNDLE("联合会员详情"), EDIT_BUNDLE("编辑联合会员"), REPORTS("报表"),
    SETTINGS("设置"), HISTORY("修改历史"),
}

@Serializable
internal data class Screen(val page: Page, val id: String = "", val related: String = "") : NavKey

internal class LedgerActions(
    val store: LedgerStore,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val onLedgerChanged: () -> Unit,
) {
    var busy by mutableStateOf(false)
        private set

    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                task()
            } catch (error: IllegalArgumentException) {
                tell(error.message ?: "请检查输入")
            } catch (error: IllegalStateException) {
                tell(error.message ?: "操作失败")
            } catch (error: IOException) {
                tell(error.message ?: "文件读写失败")
            } finally {
                busy = false
            }
        }
    }

    fun update(description: String, done: () -> Unit = {}, transform: (LedgerState) -> LedgerState) = run {
        store.update(description, transform)
        changed()
        done()
    }

    fun changed() = onLedgerChanged()

    fun tell(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }
}

private data class Destination(val page: Page, val icon: ImageVector)

private val destinations = listOf(
    Destination(Page.SUBSCRIPTIONS, Icons.AutoMirrored.Filled.List),
    Destination(Page.BUNDLES, Icons.Default.ShoppingCart),
    Destination(Page.REPORTS, Icons.Default.DateRange),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubTraceApp(
    store: LedgerStore,
    ledgerState: StateFlow<LedgerState?>,
    requestedSubscription: String?,
    requestHandled: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val state by ledgerState.collectAsStateWithLifecycle()
    val today = rememberBusinessDay()
    val stack = rememberNavBackStack(Screen(Page.SUBSCRIPTIONS))
    val screen = stack.last() as Screen
    val home = (stack.first() as Screen).page
    LaunchedEffect(state?.fx, state?.rates) { state?.let { ExchangeUpdates.schedule(context, it) } }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val actions = remember(store, scope, snackbar, context) {
        LedgerActions(store, scope, snackbar) { RenewalReminders.scanSoon(context) }
    }
    val navigate: (Screen) -> Unit = { destination ->
        if (stack.last() != destination) stack.add(destination)
    }
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    val showHistory: (RecordKind, String) -> Unit = { kind, id ->
        navigate(Screen(Page.HISTORY, id, kind.name))
    }
    LaunchedEffect(requestedSubscription) {
        if (requestedSubscription != null) {
            navigate(Screen(Page.SUBSCRIPTION, requestedSubscription))
            requestHandled()
        }
    }
    val tab = { page: Page ->
        stack.clear()
        stack.add(Screen(page))
    }
    val size = LocalWindowInfo.current.containerSize
    val window = with(LocalDensity.current) { androidx.compose.ui.unit.DpSize(size.width.toDp(), size.height.toDp()) }
    val wide = window.width >= 600.dp && window.height >= 480.dp
    val dual = window.width >= 840.dp && home == Page.SUBSCRIPTIONS &&
        screen.page in setOf(Page.SUBSCRIPTIONS, Page.SUBSCRIPTION)
    val openSubscription: (String) -> Unit = { id ->
        if (dual && screen.page == Page.SUBSCRIPTION) {
            stack[stack.lastIndex] = Screen(Page.SUBSCRIPTION, id)
        } else navigate(Screen(Page.SUBSCRIPTION, id))
    }
    Row(Modifier.fillMaxSize()) {
        if (wide) {
            NavigationRail {
                destinations.forEach { destination ->
                    NavigationRailItem(
                        selected = home == destination.page,
                        onClick = { tab(destination.page) },
                        icon = { Icon(destination.icon, null) },
                        label = { Text(destination.page.title) },
                    )
                }
            }
        }
        Scaffold(
            modifier = Modifier.weight(1f),
            topBar = {
                TopAppBar(
                    title = { Text(screenTitle(screen, state)) },
                    navigationIcon = {
                        if (stack.size > 1) IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    },
                    actions = {
                        if (stack.size == 1) IconButton(onClick = { navigate(Screen(Page.SETTINGS)) }) {
                            Icon(Icons.Default.Settings, "设置")
                        }
                    },
                )
            },
            bottomBar = {
                if (!wide && stack.size == 1) NavigationBar {
                    destinations.forEach { destination ->
                        NavigationBarItem(
                            selected = home == destination.page,
                            onClick = { tab(destination.page) },
                            icon = { Icon(destination.icon, null) },
                            label = { Text(destination.page.title) },
                        )
                    }
                }
            },
            floatingActionButton = {
                val create = when (screen.page) {
                    Page.SUBSCRIPTIONS -> Screen(Page.EDIT_SUBSCRIPTION) to "新建订阅"
                    Page.BUNDLES -> Screen(Page.EDIT_BUNDLE) to "新建联合会员"
                    else -> null
                }
                if (create != null) ExtendedFloatingActionButton(
                    modifier = Modifier.semantics { contentDescription = create.second },
                    onClick = { navigate(create.first) },
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text(create.second) },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            val currentLedger = state
            if (currentLedger == null) {
                Box(Modifier.fillMaxSize().padding(padding)) { LoadingLedger() }
                return@Scaffold
            }
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (dual) {
                    Box(Modifier.fillMaxHeight().weight(0.45f)) {
                        CompositionLocalProvider(LocalLedger provides currentLedger) { SubscriptionList(currentLedger, today, openSubscription) }
                    }
                    VerticalDivider()
                }
                NavDisplay(
                    modifier = Modifier.weight(if (dual) 0.55f else 1f),
                    backStack = stack,
                    onBack = back,
                    entryProvider = entryProvider {
                        entry<Screen> { route ->
                            val ledger = currentLedger
                            CompositionLocalProvider(LocalLedger provides ledger) {
                                when (route.page) {
                                    Page.SUBSCRIPTIONS -> if (dual) EmptyPage("选择订阅以查看详情")
                                        else SubscriptionList(ledger, today, openSubscription)
                                    Page.SUBSCRIPTION -> SubscriptionDetail(ledger, route.id, today, actions, navigate, back, showHistory)
                                    Page.EDIT_SUBSCRIPTION -> SubscriptionForm(ledger, route.id, actions, back)
                                    Page.PAYMENT -> PaymentDetail(ledger, route.id, actions, navigate, back, showHistory)
                                    Page.EDIT_PAYMENT -> PaymentForm(ledger, route.id, route.related, actions, back)
                                    Page.BUNDLES -> BundleList(ledger) { navigate(Screen(Page.BUNDLE, it)) }
                                    Page.BUNDLE -> BundleDetail(ledger, route.id, actions, navigate, back, showHistory)
                                    Page.EDIT_BUNDLE -> BundleForm(ledger, route.id, actions, back)
                                    Page.REPORTS -> ReportScreen(ledger, actions, today) { navigate(Screen(Page.SUBSCRIPTION, it)) }
                                    Page.SETTINGS -> SettingsScreen(ledger, actions) { navigate(Screen(Page.HISTORY)) }
                                    Page.HISTORY -> HistoryScreen(
                                        actions, route.id.takeIf(String::isNotEmpty)?.let { RecordRef(RecordKind.valueOf(route.related), it) },
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun screenTitle(screen: Screen, state: LedgerState?): String = when (screen.page) {
    Page.SUBSCRIPTION -> state?.subscriptions?.get(screen.id)?.name ?: screen.page.title
    Page.BUNDLE -> state?.bundles?.get(screen.id)?.name ?: screen.page.title
    Page.EDIT_SUBSCRIPTION -> if (screen.id.isEmpty()) "新建订阅" else screen.page.title
    Page.EDIT_PAYMENT -> if (screen.id.isEmpty()) "登记付费" else screen.page.title
    Page.EDIT_BUNDLE -> if (screen.id.isEmpty()) "新建联合会员" else screen.page.title
    else -> screen.page.title
}
