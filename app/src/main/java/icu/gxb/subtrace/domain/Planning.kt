package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable

/** 模板仅保存可重复填写的套餐资料。新建订阅时按当时的汇率重新确定入账依据。 */
@Serializable
data class ServiceTemplate(
    val id: String,
    val name: String,
    val plan: String = "",
    val term: ServiceTerm? = null,
    val lifetime: Boolean = false,
    val amount: String? = null,
    val currency: String? = null,
) {
    init {
        require(id.isNotBlank() && name.isNotBlank() && name == name.trim()) { "请输入模板名称" }
        require(plan == plan.trim()) { "请检查套餐名称" }
        require(!lifetime || term == null) { "终身权益不能设置计费周期" }
        require(plan.isNotEmpty() || term != null || lifetime || amount != null) { "请填写套餐、周期或标准价" }
        term?.let(::validateTemplateTerm)
        require((amount == null) == (currency == null)) { "请同时填写标准价和币种" }
        if (amount != null && currency != null) {
            require(originalCurrencyCode(currency) == currency) { "请检查标准价币种" }
            requireCurrencyPrecision(enteredDecimal(amount, "标准价"), currency)
        }
    }
}

internal fun validateTemplateTerm(term: ServiceTerm) {
    require(Billing.advance(editableServiceDates.first, term.unit, term.count) <= editableServiceDates.last) {
        "计费周期超出可填写的日期范围"
    }
}

@Serializable
enum class BudgetPeriod { MONTH, YEAR }

@Serializable
enum class BudgetBasis { PAID, AMORTIZED }

/** 指定分类时，空标识表示「未分类」。 */
@Serializable
data class BudgetCategory(val id: String?) {
    init { require(id == null || id.isNotBlank()) { "预算分类标识无效" } }
}

@Serializable
data class Budget(
    val id: String,
    val period: BudgetPeriod,
    val basis: BudgetBasis,
    val limit: Money,
    val category: BudgetCategory? = null,
) {
    init {
        require(id.isNotBlank()) { "预算标识无效" }
        require(limit.currency == limit.entryCurrency && limit.terms.quote == null && limit.terms.settled == null) {
            "请用主币种设置预算"
        }
        val amount = enteredDecimal(limit.amount, "预算金额")
        require(amount.signum() > 0 && limit.base.toBigDecimal().signum() > 0) { "预算金额必须大于零" }
        requireCurrencyPrecision(amount, limit.currency)
    }
}

internal fun validatePlanning(
    templates: Map<String, ServiceTemplate>,
    budgets: Map<String, Budget>,
    categoryIds: Set<String>,
) {
    require(templates.all { (id, value) -> id == value.id }) { "服务模板标识不一致" }
    require(templates.values.distinctBy { it.name }.size == templates.size) { "已有同名服务模板" }
    require(budgets.all { (id, value) -> id == value.id }) { "预算标识不一致" }
    require(budgets.values.all { it.category?.id == null || it.category.id in categoryIds }) { "预算引用的分类不存在" }
    require(budgets.values.distinctBy { Triple(it.period, it.basis, it.category) }.size == budgets.size) {
        "该周期、分类和统计方式已有预算"
    }
}

internal fun LedgerState.changeServiceTemplate(previous: ServiceTemplate?, next: ServiceTemplate?): LedgerState {
    val id = (previous ?: requireNotNull(next)).id
    require(serviceTemplates[id] == previous) { "服务模板已变更，请重新打开" }
    val updated = if (next == null) serviceTemplates - id else serviceTemplates + (id to next)
    validatePlanning(updated, budgets, categories.keys)
    return copy(serviceTemplates = updated)
}

internal fun LedgerState.changeBudget(previous: Budget?, next: Budget?): LedgerState {
    val id = (previous ?: requireNotNull(next)).id
    require(budgets[id] == previous) { "预算已变更，请重新打开" }
    val updated = if (next == null) budgets - id else budgets + (id to next)
    validatePlanning(serviceTemplates, updated, categories.keys)
    return copy(budgets = updated)
}
