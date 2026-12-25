package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.domain.isSensitiveFieldName
import icu.gxb.subtrace.domain.looksLikeCredentialValue
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal sealed interface RepositoryState {
    data object Loading : RepositoryState
    data class Ready(val inspection: JournalInspection, val ledger: CompiledLedger) : RepositoryState
    data class RecoveryRequired(val inspection: JournalInspection?, val message: String) : RepositoryState
    data class Unsupported(val message: String) : RepositoryState
    data class Error(val message: String) : RepositoryState
}

internal data class LedgerPreview(
    val ledgerId: LedgerId,
    val transaction: JournalTransaction,
    val digest: String,
    val result: CompiledLedger,
    val credentials: Set<String>,
    val warnings: List<LedgerDiagnostic>,
    val preserved: List<String> = emptyList(),
    val revertDependencies: List<ReversalDependency> = emptyList(),
)

/** 预览与提交共享编译器，确认绑定同一版本头及同一事件内容。 */
internal class LedgerRepository(
    private val file: File,
    private val writer: LedgerId,
    private val clock: Clock = Clock.systemUTC(),
    private val newJournal: (File, JournalHeader) -> JsonlJournal = { path, header -> JsonlJournal(path).also { it.initialize(header) } },
    private val syncDirectory: (File) -> Unit = {},
    private val writing: (Boolean) -> Unit = {},
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<RepositoryState>(RepositoryState.Loading)
    val state: StateFlow<RepositoryState> = mutableState.asStateFlow()
    private var journal = JsonlJournal(file)

    suspend fun open() = withContext(Dispatchers.IO) { mutex.withLock { load() } }

    private fun load() {
        mutableState.value = RepositoryState.Loading
        try {
            if (!file.exists()) journal = newJournal(file, JournalHeader(newId()))
            var inspection = journal.inspect()
            if (inspection.incompleteTail) {
                mutableState.value = RepositoryState.RecoveryRequired(inspection, "账本存在未提交的尾部事务")
                return
            }
            if (inspection.head == null) {
                val revision = revision(inspection, "创建账本", LocalDate.now(clock), listOf(
                    LedgerEventCodec.encode(LedgerId(newId()), LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")),
                    LedgerEventCodec.encode(LedgerId(newId()), initialHomeSetting),
                ))
                inspection = journal.append(JournalTransaction(newId(), null, revision.header.id, listOf(revision)))
            }
            mutableState.value = RepositoryState.Ready(inspection, compile(inspection, requireNotNull(inspection.head)))
        } catch (error: JournalUnsupportedException) {
            mutableState.value = RepositoryState.Unsupported(error.message ?: "账本格式不受支持")
        } catch (error: JournalReadException) {
            mutableState.value = RepositoryState.RecoveryRequired(null, error.message ?: "账本文件损坏")
        } catch (error: IOException) {
            mutableState.value = RepositoryState.Error("账本文件读写失败")
        } catch (error: IllegalArgumentException) {
            mutableState.value = RepositoryState.RecoveryRequired(null, error.message ?: "账本事实无效")
        }
    }

    private fun compile(inspection: JournalInspection, head: String): CompiledLedger = journal.readRevisions(inspection) { revisions ->
        LedgerCompiler.compile(FactCompiler.compile(LedgerId(inspection.header.ledgerId), LedgerId(head), inspection.revisions.map { it.header }, revisions))
    }

    suspend fun snapshotAt(head: LedgerId): CompiledLedger = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = ready()
            if (current.ledger.facts.head == head) current.ledger else {
                val locations = current.inspection.revisions.associateBy { it.header.id }
                val dependencies = mutableSetOf<String>()
                val pending = ArrayDeque(listOf(head.value))
                while (pending.isNotEmpty()) {
                    val id = pending.removeFirst()
                    if (dependencies.add(id)) pending.addAll(requireNotNull(locations[id]) { "找不到所选账本版本" }.header.replayDependencies())
                }
                val selected = current.inspection.copy(revisions = current.inspection.revisions.filter { it.header.id in dependencies }.toPersistentList())
                compile(selected, head.value)
            }
        }
    }

    suspend fun preview(description: String, date: LocalDate, events: List<FactEvent>, expected: LedgerId? = null): LedgerPreview? = withContext(Dispatchers.Default) {
        mutex.withLock {
            val base = ready()
            require(expected == null || expected == base.ledger.facts.head) { "账本版本已更新，请重新预览" }
            prepare(base, description, date, events)
        }
    }

    suspend fun <T> historyRevisions(consume: (JournalInspection, Sequence<JournalRevision>) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val inspection = ready().inspection
            journal.readRevisions(inspection) { revisions -> consume(inspection, revisions) }
        }
    }

    private fun prepare(base: RepositoryState.Ready, description: String, date: LocalDate, events: List<FactEvent>,
        action: JournalAction = JournalAction.UPDATE, source: String? = null, historical: CompiledLedger? = null): LedgerPreview? {
        if (events.isEmpty()) return null
        val revision = revision(base.inspection, description, date, events, action, source)
        val applied = LedgerCompiler.applyWithDelta(base.ledger, revision, historical = historical)
        val result = applied.ledger
        if (applied.added == null && result.facts.facts == base.ledger.facts.facts) return null
        val transaction = JournalTransaction(newId(), base.inspection.head, revision.header.id, listOf(revision))
        val credentials = credentialsChanged(base.ledger, applied.added ?: result)
        return LedgerPreview(result.facts.ledgerId, transaction, transaction.digest(), result,
            credentials, result.diagnostics.filter { it !in base.ledger.diagnostics })
    }

    private fun revision(inspection: JournalInspection, description: String, date: LocalDate, events: List<FactEvent>,
        action: JournalAction = JournalAction.UPDATE, source: String? = null): JournalRevision {
        require(description.isNotBlank()) { "操作说明不能为空" }
        val sequence = inspection.revisions.lastOrNull { it.header.writerId == writer.value }?.header?.sequence ?: 0L
        val safeDescription = if (containsSuspectedCredential(description)) "更新账本" else description
        return JournalRevision(RevisionHeader(newId(), listOfNotNull(inspection.head), writer.value, Math.incrementExact(sequence),
            OffsetDateTime.now(clock).toString(), date.toString(), action, safeDescription, source), events.toList())
    }

    suspend fun commit(preview: LedgerPreview, credentialsConfirmed: Boolean = false, warningsConfirmed: Boolean = false): LedgerId =
        withContext(Dispatchers.IO) { mutex.withLock {
            val base = ready()
            require(preview.ledgerId == base.ledger.facts.ledgerId && preview.digest == preview.transaction.digest()) { "预览所属账本或内容已改变" }
            require(preview.credentials.isEmpty() || credentialsConfirmed) { "请确认疑似敏感信息" }
            require(preview.warnings.isEmpty() || warningsConfirmed) { "请确认权益日期诊断" }
            val existing = base.inspection.revisions.firstOrNull { it.header.id == preview.transaction.newHead }
            if (existing == null) require(base.inspection.head == preview.transaction.expectedHead) { "账本版本已更新，请重新预览" }
            else require(existing.digest == preview.transaction.revisions.last().digest()) { "修改版本身份冲突" }
            writing(true)
            try {
                val inspection = journal.append(preview.transaction)
                val compiled = if (inspection.head == preview.transaction.newHead) preview.result else compile(inspection, requireNotNull(inspection.head))
                mutableState.value = RepositoryState.Ready(inspection, compiled)
                LedgerId(preview.transaction.newHead)
            } catch (error: IOException) {
                load()
                throw error
            } finally {
                writing(false)
            }
        } }

    suspend fun recoverTail(copy: File) = withContext(Dispatchers.IO) { mutex.withLock {
        val recovery = state.value as? RepositoryState.RecoveryRequired ?: error("账本无需恢复尾部")
        writing(true)
        try {
            journal.recoverTail(requireNotNull(recovery.inspection), copy)
            load()
        } finally {
            writing(false)
        }
    } }

    suspend fun exportRaw(write: (File) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(file.isFile) { "找不到账本文件" }
            write(file)
        }
    }

    suspend fun exportBackup(destination: File): EventBackup = withContext(Dispatchers.IO) {
        mutex.withLock { ready(); LedgerBackupFiles.export(journal, destination) }
    }

    suspend fun readBackup(input: InputStream, directory: File): EventBackup = withContext(Dispatchers.IO) {
        LedgerBackupFiles.stage(input, directory)
    }

    suspend fun previewImport(backup: EventBackup, date: LocalDate, choices: Map<LedgerId, MergeChoice> = emptyMap()): LedgerImportPreview =
        withContext(Dispatchers.IO) { mutex.withLock {
            val base = ready()
            val incoming = LedgerBackupFiles.verifyUnchanged(backup)
            val (kind, common) = LedgerImports.classify(base, incoming)
            val credentials = if (kind == LedgerImportKind.CURRENT) emptySet() else backupCredentials(incoming)
            var conflicts = emptyList<LedgerMergeConflict>()
            var adopted = emptyList<FactAdopt>()
            val prepared = when (kind) {
                LedgerImportKind.FRESH, LedgerImportKind.CURRENT, LedgerImportKind.FORWARD, LedgerImportKind.DIFFERENT -> null
                LedgerImportKind.OLDER -> {
                    val source = requireNotNull(incoming.compiled.facts.head)
                    val ids = base.ledger.facts.facts.keys + incoming.compiled.facts.facts.keys
                    val changes = ids.mapNotNull { id -> difference(base.ledger.facts.facts[id], incoming.compiled.facts.facts[id], id, source) }
                    if (changes.isEmpty()) null else prepare(base, "恢复备份版本", date,
                        listOf(event(RevisionRestore(source))) + changes, JournalAction.RESTORE, source.value, incoming.compiled)
                }
                LedgerImportKind.DIVERGED -> {
                    val ancestor = compile(base.inspection, requireNotNull(common).value)
                    val merged = LedgerImports.merge(ancestor, base.ledger, incoming.compiled, choices)
                    conflicts = merged.conflicts
                    adopted = merged.adopted
                    if (conflicts.isEmpty()) mergePreview(base, incoming, date, merged) else null
                }
            }
            LedgerImportPreview(kind, incoming, requireNotNull(base.ledger.facts.head), base.ledger.facts.ledgerId, common,
                conflicts, adopted, credentials + prepared?.credentials.orEmpty(), prepared)
        } }

    private fun mergePreview(base: RepositoryState.Ready, backup: EventBackup, date: LocalDate, merged: LedgerMergeResult): LedgerPreview {
        val incomingHead = requireNotNull(backup.compiled.facts.head)
        val events = listOf(event(RevisionMerge(incomingHead))) + merged.voided.map(::event) + merged.adopted.map(::event) + merged.edits.map(::event)
        val drafted = revision(base.inspection, "合并账本分支", date, events, JournalAction.MERGE)
        val sequence = maxOf(drafted.header.sequence - 1, backup.inspection.revisions.lastOrNull { it.header.writerId == writer.value }?.header?.sequence ?: 0) + 1
        val revision = drafted.copy(header = drafted.header.copy(parents = listOf(requireNotNull(base.inspection.head), incomingHead.value), sequence = sequence))
        val result = LedgerCompiler.apply(base.ledger, revision, backup.compiled)
        val known = base.inspection.revisions.map { it.header.id }.toSet()
        val remote = JsonlJournal(backup.file).readRevisions(backup.inspection) { revisions -> revisions.filter { it.header.id !in known }.toList() }
        val transaction = JournalTransaction(newId(), base.inspection.head, revision.header.id, remote + revision)
        return LedgerPreview(result.facts.ledgerId, transaction, transaction.digest(), result,
            credentialsChanged(base.ledger, result), result.diagnostics.filter { it !in base.ledger.diagnostics })
    }

    suspend fun safetyBackup(preview: LedgerImportPreview, destination: File): LedgerImportPreview = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(preview.kind == LedgerImportKind.DIFFERENT) { "该导入无需替换备份" }
            checkImportBase(preview, ready())
            preview.copy(safetyBackup = LedgerBackupFiles.export(journal, destination))
        }
    }

    suspend fun applyImport(preview: LedgerImportPreview, credentialsConfirmed: Boolean = false, warningsConfirmed: Boolean = false) {
        val prepared = preview.prepared
        if (prepared != null) {
            require(preview.credentials.isEmpty() || credentialsConfirmed) { "请确认备份中的疑似敏感信息" }
            withContext(Dispatchers.IO) { LedgerBackupFiles.verifyUnchanged(preview.backup) }
            commit(prepared, credentialsConfirmed, warningsConfirmed)
            return
        }
        withContext(Dispatchers.IO) { mutex.withLock {
            val base = ready()
            checkImportBase(preview, base)
            require(preview.credentials.isEmpty() || credentialsConfirmed) { "请确认备份中的疑似敏感信息" }
            val incoming = LedgerBackupFiles.verifyUnchanged(preview.backup)
            val (kind, _) = LedgerImports.classify(base, incoming)
            require(kind == preview.kind) { "备份与当前账本关系已改变" }
            if (kind == LedgerImportKind.CURRENT || kind == LedgerImportKind.OLDER) return@withLock
            require(kind != LedgerImportKind.DIVERGED) { "请先确认合并冲突" }
            if (kind == LedgerImportKind.DIFFERENT) {
                val safety = LedgerBackupFiles.verifyUnchanged(requireNotNull(preview.safetyBackup) { "请先保存当前账本的安全备份" })
                require(safety.inspection.header == base.inspection.header && safety.inspection.head == base.inspection.head &&
                    safety.inspection.lastCommittedHash == base.inspection.lastCommittedHash) { "安全备份不对应当前账本版本" }
            }
            writing(true)
            try {
                val inspection = journal.replaceWith(base.inspection, incoming)
                syncDirectory(requireNotNull(file.absoluteFile.parentFile))
                mutableState.value = RepositoryState.Ready(inspection, incoming.compiled)
            } catch (error: IOException) {
                load()
                throw error
            } finally {
                writing(false)
            }
        } }
    }

    private fun checkImportBase(preview: LedgerImportPreview, base: RepositoryState.Ready) {
        require(preview.currentHead == base.ledger.facts.head && preview.currentLedger == base.ledger.facts.ledgerId) { "当前账本已经改变，请重新预览" }
    }

    suspend fun previewRestore(source: LedgerId, date: LocalDate, selected: Set<LedgerId>? = null): LedgerPreview? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val base = ready()
            val target = compile(base.inspection, source.value)
            val ids = selected ?: (base.ledger.facts.facts.keys + target.facts.facts.keys)
            val changes = ids.mapNotNull { id ->
                difference(base.ledger.facts.facts[id], target.facts.facts[id], id, source)
            }
            if (changes.isEmpty()) return@withLock null
            prepare(base, "恢复历史版本", date, listOf(event(RevisionRestore(source, selected?.toList()))) + changes,
                JournalAction.RESTORE, source.value, target)
        }
    }

    suspend fun previewRevert(source: LedgerId, date: LocalDate, choices: Map<LedgerId, ReversalChoice> = emptyMap()): LedgerPreview? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val base = ready()
            val header = requireNotNull(base.inspection.revisions.firstOrNull { it.header.id == source.value }) { "找不到目标修改版本" }.header
            val parent = requireNotNull(header.parents.firstOrNull()) { "初始化版本不能撤销" }
            val beforeLedger = compile(base.inspection, parent)
            val afterLedger = compile(base.inspection, source.value)
            val metadata = reverseMetadata(beforeLedger, afterLedger, base.ledger)
            val before = beforeLedger.facts.facts
            val after = afterLedger.facts.facts
            val current = base.ledger.facts.facts
            val changes = (before.keys + after.keys).mapNotNull { id ->
                if (id in metadata.handled || before[id] == after[id] || current[id] != after[id]) null else difference(current[id], before[id], id)
            } + metadata.edits.map(::event)
            if (changes.isEmpty()) return@withLock null
            val resolution = resolveReversalDependencies(base.ledger, changes, choices)
            prepare(base, "撤销历史操作", date, listOf(event(RevisionRevert(source))) + resolution.events,
                JournalAction.REVERT, source.value)?.copy(preserved = metadata.preserved, revertDependencies = resolution.dependencies)
        }
    }

    private fun difference(current: EffectiveFact?, target: EffectiveFact?, id: LedgerId, source: LedgerId? = null): FactEvent? {
        if (current == target || current?.payload == target?.payload && current?.active == target?.active) return null
        if (target == null || !target.active) return if (current?.active == true) event(FactVoid(id, current.version, "恢复历史状态")) else null
        if (current == null) return event(FactRecover(id, requireNotNull(source) { "找不到恢复来源版本" }, target.version))
        return event(FactCorrect(id, current.version, LedgerEventCodec.encode(id, target.payload).data, target.eventType.takeIf { it != current.eventType }))
    }

    private fun ready(): RepositoryState.Ready = state.value as? RepositoryState.Ready ?: error("账本当前无法写入")

    private fun event(payload: LedgerEventPayload): FactEvent = LedgerEventCodec.encode(LedgerId(newId()), payload)
}

private fun credentialsChanged(before: CompiledLedger, after: CompiledLedger): Set<String> = buildSet {
    fun inspect(value: JsonElement, name: String) {
        when (value) {
            is JsonObject -> for ((key, child) in value) if (key != "argbZlib") inspect(child, key)
            is JsonArray -> value.forEach { inspect(it, name) }
            is JsonPrimitive -> if (value.isString && containsSuspectedCredential(value.content)) add("账本字段 · $name")
        }
    }
    for (fact in after.facts.activeFacts) {
        val previous = before.facts.facts[fact.id]
        if (previous == fact) continue
        inspect(LedgerEventCodec.encode(fact.id, fact.payload).data, "记录")
    }
    val historicalNames by lazy { fieldNames(before.facts.activeFacts.map { it.payload } + after.facts.activeFacts.map { it.payload }) }
    for (subscription in after.subscriptions.values) {
        val previous = before.subscriptions[subscription.id]
        for ((template, values) in subscription.fieldValues) {
            for ((field, value) in values) {
                val definition = after.templates[template]?.fields?.firstOrNull { it.id == field } ?: continue
                val oldDefinition = before.templates[template]?.fields?.firstOrNull { it.id == field }
                if (previous?.fieldValues?.get(template)?.get(field) == value && definition == oldDefinition) continue
                for (name in historicalNames[template to field].orEmpty() + definition.name) {
                    if (containsSuspectedCredential(value, name)) add(fieldCredentialLocation(name))
                }
            }
        }
    }
}

internal fun backupCredentials(backup: EventBackup): Set<String> = buildSet {
    val types = mutableMapOf<LedgerId, String>()
    val names = mutableMapOf<Pair<String, String>, MutableSet<String>>()
    val populatedFields = mutableSetOf<Pair<String, String>>()
    fun record(payload: LedgerEventPayload) {
        val template = when (payload) {
            is TemplateDefine -> payload.template
            is TemplateEdit -> payload.template
            else -> null
        }
        if (template != null) for (field in template.fields) names.getOrPut(template.id to field.id, ::linkedSetOf).add(field.name)
        if (payload is FieldValue && payload.value?.trim()?.let(::looksLikeCredentialValue) == true) {
            populatedFields.add(payload.templateId to payload.fieldId)
        }
    }
    record(TemplateDefine(icu.gxb.subtrace.domain.domainFieldTemplate))
    fun inspect(value: JsonElement, name: String) {
        when (value) {
            is JsonObject -> for ((key, child) in value) if (key != "argbZlib") inspect(child, key)
            is JsonArray -> value.forEach { inspect(it, name) }
            is JsonPrimitive -> if (value.isString && containsSuspectedCredential(value.content)) add("历史字段 · $name")
        }
    }
    JsonlJournal(backup.file).readRevisions(backup.inspection) { revisions ->
        for (revision in revisions) {
            if (containsSuspectedCredential(revision.header.description)) add("历史操作说明")
            for (event in revision.events) {
                inspect(event.data, "记录")
                val payload = LedgerEventCodec.decode(event)
                if (payload is FactCorrect) {
                    val type = types[payload.target] ?: continue
                    record(LedgerEventCodec.decode(FactEvent(payload.target.value, type, 1, payload.replacement)))
                } else if (payload is TemplateDefine || payload is TemplateEdit || payload is FieldValue) {
                    types[LedgerId(event.id)] = event.type
                    record(payload)
                }
            }
        }
    }
    for (field in populatedFields) for (name in names[field].orEmpty()) {
        if (isSensitiveFieldName(name)) add(fieldCredentialLocation(name))
    }
}

private fun fieldNames(payloads: Sequence<LedgerEventPayload>): Map<Pair<String, String>, Set<String>> {
    val names = mutableMapOf<Pair<String, String>, MutableSet<String>>()
    for (payload in sequenceOf(TemplateDefine(icu.gxb.subtrace.domain.domainFieldTemplate)) + payloads) {
        val template = when (payload) {
            is TemplateDefine -> payload.template
            is TemplateEdit -> payload.template
            else -> continue
        }
        for (field in template.fields) names.getOrPut(template.id to field.id, ::linkedSetOf).add(field.name)
    }
    return names
}

private fun fieldCredentialLocation(name: String): String =
    if (containsSuspectedCredential(name)) "自定义字段" else "自定义字段 · $name"
