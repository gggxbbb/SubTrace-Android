# Android 恢复页面时，按 Java 序列化保存的类名和枚举值读取旧版本状态。
-keep,allowoptimization enum icu.gxb.subtrace.ui.SubscriptionFilter,
    icu.gxb.subtrace.ui.SubscriptionSort,
    icu.gxb.subtrace.ui.Page,
    icu.gxb.subtrace.ui.ReportPeriod,
    icu.gxb.subtrace.ui.ReportExport,
    icu.gxb.subtrace.ui.CategoryEdit,
    icu.gxb.subtrace.platform.IconPage,
    icu.gxb.subtrace.domain.AllocationRule,
    icu.gxb.subtrace.domain.CycleUnit,
    icu.gxb.subtrace.domain.PaymentSource,
    icu.gxb.subtrace.domain.TrackingMode {
    public static final ** *;
}

# Navigation 3 用导航键的类名恢复之前打开的页面。
-keepnames class icu.gxb.subtrace.ui.Screen

# 账本 JSON、图标资源名和主题偏好使用枚举值的原名。
-keepclassmembers,allowoptimization @kotlinx.serialization.Serializable enum icu.gxb.subtrace.** {
    public static final ** *;
}
-keepclassmembers,allowoptimization enum icu.gxb.subtrace.ui.ThemeChoice {
    public static final ** *;
}
