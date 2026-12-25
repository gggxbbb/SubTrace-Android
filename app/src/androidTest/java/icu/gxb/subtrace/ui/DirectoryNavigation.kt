package icu.gxb.subtrace.ui

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick

internal fun ComposeTestRule.openLibrary() {
    val library = hasText("订阅") and hasClickAction()
    waitUntil(20_000) { onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
    onNode(library).performClick()
    waitUntil(15_000) { onAllNodesWithText("全部订阅").fetchSemanticsNodes().isNotEmpty() }
}

internal val createBundleAction = (hasText("新建联合会员") or hasContentDescription("新建联合会员")) and hasClickAction()
