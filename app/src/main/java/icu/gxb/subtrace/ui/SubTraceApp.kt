package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.annotation.DrawableRes
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.navigation3.runtime.NavEntry
import icu.gxb.subtrace.R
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

private data class Destination(val page: Page, @param:DrawableRes val outline: Int, @param:DrawableRes val filled: Int)

private val destinations = listOf(
    Destination(Page.SUBSCRIPTIONS, R.drawable.ic_subscriptions, R.drawable.ic_subscriptions_selected),
    Destination(Page.BUNDLES, R.drawable.ic_layers, R.drawable.ic_layers_selected),
    Destination(Page.REPORTS, R.drawable.ic_assessment, R.drawable.ic_assessment_selected),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3AdaptiveApi::class)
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
    val subscriptions = rememberNavBackStack(Screen(Page.SUBSCRIPTIONS))
    val bundles = rememberNavBackStack(Screen(Page.BUNDLES))
    val reports = rememberNavBackStack(Screen(Page.REPORTS))
    var home by rememberSaveable { mutableStateOf(Page.SUBSCRIPTIONS) }
    val stack = when (home) {
        Page.BUNDLES -> bundles
        Page.REPORTS -> reports
        else -> subscriptions
    }
    val tabStates = rememberSaveableStateHolder()
    val screen = stack.last() as Screen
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
            home = Page.SUBSCRIPTIONS
            val destination = Screen(Page.SUBSCRIPTION, requestedSubscription)
            if (subscriptions.last() != destination) {
                while (subscriptions.size > 1) subscriptions.removeAt(subscriptions.lastIndex)
                subscriptions.add(destination)
            }
            requestHandled()
        }
    }
    val tab = { page: Page ->
        if (page == home) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
        } else home = page
    }
    val size = LocalWindowInfo.current.containerSize
    val window = with(LocalDensity.current) { androidx.compose.ui.unit.DpSize(size.width.toDp(), size.height.toDp()) }
    val wide = window.width >= 600.dp
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val directive = remember(adaptiveInfo) { calculatePaneScaffoldDirective(adaptiveInfo) }
    val scene = rememberListDetailSceneStrategy<NavKey>(directive = directive)
    val dual = directive.maxHorizontalPartitions > 1 && when (home) {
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
    val create = when {
        overview && home == Page.SUBSCRIPTIONS -> Screen(Page.EDIT_SUBSCRIPTION) to "新建订阅"
        overview && home == Page.BUNDLES -> Screen(Page.EDIT_BUNDLE) to "新建联合会员"
        else -> null
    }
    val scroll = key(home, screen.page) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior() }
    val largeTitle = !wide && overview && window.height >= 520.dp
    val title: @Composable () -> Unit = {
        Text(if (dual) home.title else screenTitle(screen), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val settings: @Composable () -> Unit = {
        if (overview) ActionHint("设置") {
            IconButton(onClick = { navigate(Screen(Page.SETTINGS)) }) { Icon(Icons.Default.Settings, "设置") }
        }
    }
    Row(Modifier.fillMaxSize()) {
        if (wide) {
            WideNavigationRail(colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), header = {
                Box(Modifier.size(width = 96.dp, height = 56.dp), contentAlignment = Alignment.Center) {
                    if (create != null) ActionHint(create.second) {
                        FloatingActionButton(onClick = { navigate(create.first) },
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer) { Icon(Icons.Default.Add, create.second) }
                    }
                }
            }) {
                destinations.forEach { destination ->
                    WideNavigationRailItem(
                        railExpanded = false,
                        selected = home == destination.page,
                        onClick = { tab(destination.page) },
                        icon = { DestinationIcon(destination, home) },
                        label = { Text(destination.page.title) },
                    )
                }
            }
        }
        Scaffold(
            modifier = Modifier.weight(1f).then(if (largeTitle) Modifier.nestedScroll(scroll.nestedScrollConnection) else Modifier),
            topBar = {
                if (largeTitle) MediumFlexibleTopAppBar(title = title, actions = { settings() }, scrollBehavior = scroll)
                else TopAppBar(
                    title = title,
                    navigationIcon = {
                        if (stack.size > 1) ActionHint("返回") {
                            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                        }
                    },
                    actions = { settings() },
                )
            },
            bottomBar = {
                if (!wide && stack.size == 1) ShortNavigationBar {
                    destinations.forEach { destination ->
                        ShortNavigationBarItem(
                            selected = home == destination.page,
                            onClick = { tab(destination.page) },
                            icon = { DestinationIcon(destination, home) },
                            label = { Text(destination.page.title) },
                        )
                    }
                }
            },
            floatingActionButton = {
                if (!wide && create != null) ExtendedFloatingActionButton(
                    modifier = Modifier.semantics { contentDescription = create.second },
                    onClick = { navigate(create.first) },
                    expanded = LocalDensity.current.fontScale < 1.4f && scroll.state.collapsedFraction < 0.65f,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text(create.second) },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            if (state == null) {
                Box(Modifier.fillMaxSize().padding(padding)) { LoadingLedger() }
                return@Scaffold
            }
            tabStates.SaveableStateProvider(home.name) {
                NavDisplay(
                    modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
                    backStack = stack,
                    onBack = back,
                    sceneStrategies = listOf(scene),
                    entryProvider = { navKey ->
                        val route = navKey as Screen
                        val metadata = when {
                            route.page == Page.SUBSCRIPTIONS -> ListDetailSceneStrategy.listPane(home.name) {
                                EmptyPage("选择订阅以查看详情", ImageVector.vectorResource(R.drawable.ic_subscriptions))
                            }
                            route.page == Page.BUNDLES -> ListDetailSceneStrategy.listPane(home.name) {
                                EmptyPage("选择联合会员以查看详情", ImageVector.vectorResource(R.drawable.ic_layers))
                            }
                            route.page == Page.SUBSCRIPTION && home == Page.SUBSCRIPTIONS ||
                                route.page == Page.BUNDLE && home == Page.BUNDLES -> ListDetailSceneStrategy.detailPane(home.name)
                            else -> emptyMap()
                        }
                        NavEntry(navKey, metadata = metadata) {
                            val ledger = state ?: return@NavEntry
                            CompositionLocalProvider(LocalLedger provides ledger) {
                                when (route.page) {
                                    Page.SUBSCRIPTIONS -> SubscriptionList(ledger, businessDay, selectedId) { openDetail(Page.SUBSCRIPTION, it) }
                                    Page.SUBSCRIPTION -> SubscriptionDetail(ledger, route.id, businessDay, actions, navigate, back, showHistory)
                                    Page.EDIT_SUBSCRIPTION -> SubscriptionForm(ledger, route.id, actions, back)
                                    Page.PAYMENT -> PaymentDetail(ledger, route.id, actions, navigate, back, showHistory)
                                    Page.EDIT_PAYMENT -> PaymentForm(ledger, route.id, route.related, actions, back)
                                    Page.BUNDLES -> BundleList(ledger, selectedId) { openDetail(Page.BUNDLE, it) }
                                    Page.BUNDLE -> BundleDetail(ledger, route.id, actions, navigate, back, showHistory)
                                    Page.EDIT_BUNDLE -> BundleForm(ledger, route.id, actions, back)
                                    Page.REPORTS -> ReportScreen(ledger, actions, businessDay) { navigate(Screen(Page.SUBSCRIPTION, it)) }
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

private fun screenTitle(screen: Screen): String = when (screen.page) {
    Page.EDIT_SUBSCRIPTION -> if (screen.id.isEmpty()) "新建订阅" else screen.page.title
    Page.EDIT_PAYMENT -> if (screen.id.isEmpty()) "登记付费" else screen.page.title
    Page.EDIT_BUNDLE -> if (screen.id.isEmpty()) "新建联合会员" else screen.page.title
    else -> screen.page.title
}

@Composable
private fun DestinationIcon(destination: Destination, home: Page) {
    Icon(painterResource(if (home == destination.page) destination.filled else destination.outline), null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionHint(label: String, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(), content = content)
}
