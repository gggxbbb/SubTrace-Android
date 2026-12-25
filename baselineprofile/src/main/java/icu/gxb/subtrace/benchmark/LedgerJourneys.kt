package icu.gxb.subtrace.benchmark

import android.os.Build
import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2

internal const val APP = "icu.gxb.subtrace"
private const val SUBSCRIPTION = "基准测试订阅"

internal fun UiDevice.await(selector: BySelector): UiObject2 {
    val deadline = SystemClock.elapsedRealtime() + 12_000
    do {
        findObject(selector)?.let { return it }
        SystemClock.sleep(20)
    } while (SystemClock.elapsedRealtime() < deadline)
    val labels = findObjects(By.pkg(APP)).mapNotNull { it.text ?: it.contentDescription }.filter(String::isNotBlank)
    error("页面中未出现控件 $selector，当前显示 $labels")
}

internal fun UiDevice.tap(selector: BySelector) {
    val point = await(selector).visibleCenter
    check(click(point.x, point.y))
}

internal fun prepareLedger() {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    Configurator.getInstance().waitForIdleTimeout = 0
    if (Build.VERSION.SDK_INT >= 33) {
        device.executeShellCommand("pm grant $APP android.permission.POST_NOTIFICATIONS")
    }
    device.executeShellCommand("am start -S -W -n $APP/.MainActivity")
    device.tap(By.text("订阅"))
    device.await(By.desc("新建订阅"))
    if (!device.hasObject(By.text(SUBSCRIPTION))) {
        device.tap(By.desc("新建订阅"))
        fun field(label: String) = By.clazz("android.widget.EditText").hasDescendant(By.text(label))
        device.await(field("订阅名称")).text = SUBSCRIPTION
        device.tap(By.text("一年"))
        device.await(field("本次实付（可留空）")).text = "120"
        device.tap(By.text("保存"))
        device.await(By.desc("新建订阅"))
        device.await(By.text(SUBSCRIPTION))
    }
    device.executeShellCommand("am force-stop $APP")
}

internal fun MacrobenchmarkScope.openRecent() {
    startActivityAndWait()
    device.await(By.text("查看概览"))
}

internal fun MacrobenchmarkScope.openSubscription() {
    device.tap(By.text("订阅"))
    device.tap(By.text(SUBSCRIPTION))
    device.await(By.text("记一笔"))
}

internal fun MacrobenchmarkScope.openEntry() {
    device.tap(By.text("记一笔"))
    device.await(By.text("本次实付（可留空）"))
}

internal fun MacrobenchmarkScope.openReport() {
    device.tap(By.text("报表"))
    device.await(By.text("已记录实付"))
}
