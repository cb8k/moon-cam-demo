package io.github.mooncam.app

import java.util.UUID

/** Machine-readable outcomes. Never stores an upstream body, URL, headers or any credential. */
internal enum class MoonApiSignal {
    NOT_TESTED, SAVED_ONLY, NO_FREE_PROBE, NETWORK_UNAVAILABLE, TIMEOUT, REDIRECT_REJECTED,
    CREDENTIAL_REJECTED, ACCESS_DENIED, ENDPOINT_OR_MODEL_UNAVAILABLE, MODEL_UNAVAILABLE, QUOTA_OR_RATE_LIMIT,
    PROVIDER_ERROR, MALFORMED_RESPONSE, AUTHENTICATED, REQUESTED_MODEL_LISTED
}

internal data class MoonApiStatus(
    val connection: MoonApiSignal,
    val imageOutputVerified: Boolean,
    val historicImageOutput: Boolean = false,
    val visionVerified: Boolean = false
)

/** Ciphertext and IV only; redacts accidental string rendering. Raw strings remain in the storage boundary. */
internal class MoonSealedApiKey(
    val ciphertext: String,
    val iv: String,
    val boundToProfile: Boolean
) {
    override fun toString() = "MoonSealedApiKey([redacted])"
}

internal class MoonApiSecret(private val value: String) {
    init { require(value.isNotBlank() && value.length <= 4096) { "Invalid credential length" } }
    fun forUse() = value
    override fun toString() = "[redacted]"
}

internal data class MoonApiProfileDraft(
    val alias: String,
    val provider: ImageProvider,
    val model: String,
    val workspace: String? = null
)

internal data class MoonApiProfile(
    val id: String,
    val version: String,
    val editVersion: String,
    val draft: MoonApiProfileDraft,
    val hasStoredKey: Boolean,
    val status: MoonApiStatus
)

internal data class MoonApiTicket(
    val id: String,
    val version: String,
    val provider: ImageProvider,
    val model: String
)

internal data class MoonApiProbe(val ticket: MoonApiTicket, val attempt: String)

internal enum class MoonLegacyApiEvidence { NOT_RECORDED, PREVIOUS_IMAGE_SUCCESS_MODEL_UNKNOWN }

internal data class MoonApiRow(
    val id: String,
    val version: String,
    val draft: MoonApiProfileDraft,
    val sealed: MoonSealedApiKey?,
    val legacy: Boolean = false,
    val legacyEvidence: MoonLegacyApiEvidence = MoonLegacyApiEvidence.NOT_RECORDED,
    val activeProbe: String? = null,
    val connection: MoonApiSignal = MoonApiSignal.NOT_TESTED,
    val outputModels: Set<String> = emptySet(),
    val editVersion: String = version,
    val visionVerified: Boolean = false
) {
    fun publicView() = MoonApiProfile(
        id, version, editVersion, draft, sealed != null,
        MoonApiStatus(
            if (connection == MoonApiSignal.NOT_TESTED && sealed != null) MoonApiSignal.SAVED_ONLY
            else connection, draft.model in outputModels,
            legacyEvidence == MoonLegacyApiEvidence.PREVIOUS_IMAGE_SUCCESS_MODEL_UNKNOWN, visionVerified
        )
    )
}

internal data class MoonApiState(
    val rows: Map<String, MoonApiRow> = emptyMap(),
    // null means local-only, never a silent provider fallback
    val activeId: String? = null,
    // Independent of generation. Null means disabled and must survive migrations and reloads.
    val visionId: String? = null
)

internal data class MoonLegacyApiRow(
    val provider: ImageProvider,
    val revision: String,
    val workspace: String?,
    val sealed: MoonSealedApiKey?,
    val imageSucceededForRevision: Boolean,
    val visionSucceededForRevision: Boolean = false
)

internal data class MoonLegacyApiState(val selected: ImageProvider, val rows: List<MoonLegacyApiRow>)

/** Implementations must serialize reads and atomic writes together across instances in the application process. */
internal interface MoonApiBackend {
    fun <T> transaction(block: (MoonApiState?, () -> MoonLegacyApiState, (MoonApiState) -> Unit) -> T): T
}

internal interface MoonApiCipher {
    fun seal(profileId: String, secret: MoonApiSecret): MoonSealedApiKey
    fun open(profileId: String, sealed: MoonSealedApiKey): MoonApiSecret?
}

internal class MoonApiRequest internal constructor(
    val ticket: MoonApiTicket,
    val workspace: String?,
    val secret: MoonApiSecret
) {
    override fun toString() = "MoonApiRequest([redacted])"
}

internal class MoonApiProfiles(
    private val backend: MoonApiBackend,
    private val cipher: MoonApiCipher,
    private val newToken: () -> String = { UUID.randomUUID().toString() }
) {
    private fun <T> tx(block: (MoonApiState, (MoonApiState) -> Unit) -> T): T =
        backend.transaction { stored, legacy, save ->
            val current = stored ?: migrate(legacy()).also(save)
            block(current, save)
        }

    private fun migrate(legacy: MoonLegacyApiState): MoonApiState {
        val entries = legacy.rows.mapNotNull { row ->
            if (!row.provider.canEdit || (row.sealed == null && row.workspace == null)) return@mapNotNull null
            val id = legacyId(row.provider)
            id to MoonApiRow(
                id, row.revision, MoonApiProfileDraft(
                    row.provider.catalogName, row.provider, requireNotNull(row.provider.editModel(PhotoQuality.MAX)),
                    row.workspace?.takeIf(ImageProvider.Companion::validWorkspaceId)
                ), row.sealed, true,
                if (row.imageSucceededForRevision) MoonLegacyApiEvidence.PREVIOUS_IMAGE_SUCCESS_MODEL_UNKNOWN
                else MoonLegacyApiEvidence.NOT_RECORDED,
                visionVerified = row.visionSucceededForRevision
            )
        }.toMap()
        val active = legacyId(legacy.selected).takeIf(entries::containsKey)
        // Preserve the formerly working OpenAI read route once, not as a runtime fallback.
        return MoonApiState(entries, active, active?.takeIf { entries[it]?.draft?.provider == ImageProvider.OPENAI })
    }

    fun list(): List<MoonApiProfile> = tx { s, _ -> s.rows.values.map(MoonApiRow::publicView) }
    fun active(): MoonApiProfile? = tx { s, _ -> s.rows[s.activeId]?.publicView() }

    fun activeVision(): MoonApiProfile? = tx { s, _ -> s.rows[s.visionId]?.takeIf(::visionConfigured)?.publicView() }

    fun activateVision(id: String?, expectedVersion: String? = null): Boolean = tx { s, save ->
        if (id != null) {
            val row = s.rows[id]?.takeIf { expectedVersion == it.version && visionConfigured(it) } ?: return@tx false
            if (cipher.open(row.id, requireNotNull(row.sealed)) == null) return@tx false
        }
        if (s.visionId != id) save(s.copy(visionId = id))
        true
    }

    fun visionTicket(): MoonApiTicket? = tx { s, _ ->
        s.rows[s.visionId]?.takeIf(::visionConfigured)?.ticket()
    }

    /** Compare the entire confirmed selection under the same transaction as obtaining its key. */
    fun claimVision(ticket: MoonApiTicket): MoonApiRequest? = tx { s, _ ->
        val row = s.rows[s.visionId]?.takeIf { visionConfigured(it) && it.ticket() == ticket } ?: return@tx null
        val key = cipher.open(row.id, requireNotNull(row.sealed)) ?: return@tx null
        MoonApiRequest(ticket, row.draft.workspace, key)
    }

    fun add(draft: MoonApiProfileDraft, secret: MoonApiSecret): MoonApiProfile = tx { s, save ->
        val clean = validate(draft)
        val id = newToken()
        require(isGeneratedToken(id) && id !in s.rows) { "Invalid or duplicate profile ID" }
        val row = MoonApiRow(id, revision(), clean, cipher.seal(id, secret))
        save(s.copy(rows = s.rows + (id to row)))
        row.publicView()
    }

    /** CAS protects stale editors. Editing/validating a profile never activates it. */
    fun edit(id: String, expectedEditVersion: String, draft: MoonApiProfileDraft, replacement: MoonApiSecret? = null): MoonApiProfile? =
        tx { s, save ->
            val old = s.rows[id]?.takeIf { it.editVersion == expectedEditVersion } ?: return@tx null
            val clean = validate(draft)
            require(clean.provider == old.draft.provider) { "Create a new profile to change provider" }
            val invalidate = replacement != null || clean.copy(alias = old.draft.alias) != old.draft
            if (!invalidate && clean == old.draft) return@tx old.publicView()
            val editStamp = revision()
            val new = if (invalidate) old.copy(
                version = editStamp,
                editVersion = editStamp,
                draft = clean,
                sealed = replacement?.let { cipher.seal(id, it) } ?: old.sealed,
                legacy = false,
                legacyEvidence = MoonLegacyApiEvidence.NOT_RECORDED,
                activeProbe = null,
                connection = MoonApiSignal.NOT_TESTED,
                outputModels = emptySet(),
                visionVerified = false
            ) else old.copy(draft = clean, editVersion = editStamp)
            if (new != old) save(s.copy(rows = s.rows + (id to new)))
            new.publicView()
        }

    fun activate(id: String?, expectedVersion: String? = null): Boolean = tx { s, save ->
        if (id != null) {
            val row = s.rows[id]?.takeIf { expectedVersion == it.version } ?: return@tx false
            if (!configured(row) || cipher.open(row.id, requireNotNull(row.sealed)) == null) return@tx false
        }
        if (s.activeId != id) save(s.copy(activeId = id))
        true
    }

    fun remove(id: String, expectedEditVersion: String): Boolean = tx { s, save ->
        if (s.rows[id]?.editVersion != expectedEditVersion) return@tx false
        save(s.copy(rows = s.rows - id, activeId = s.activeId.takeIf { it != id }, visionId = s.visionId.takeIf { it != id }))
        true
    }

    /** Ticket is bound when the user confirms; later changes to active selection do not reroute work. */
    fun ticketForActive(): MoonApiTicket? = tx { s, _ ->
        s.rows[s.activeId]?.takeIf(::configured)?.let { it.ticket() }
    }

    /** Queued 1.0.58 work may target either quality model under the original revision. */
    fun ticketForLegacy(provider: ImageProvider, revision: String, originalModel: String): MoonApiTicket? = tx { s, _ ->
        s.rows[legacyId(provider)]?.takeIf {
            it.legacy && it.version == revision && configured(it) && isCatalogModel(provider, originalModel)
        }?.ticket(originalModel)
    }

    /** Once claimed, use this immutable in-memory request. Unclaimed stale/deleted tickets fail closed. */
    fun claim(ticket: MoonApiTicket): MoonApiRequest? = tx { s, _ ->
        val row = current(s, ticket)?.takeIf(::configured) ?: return@tx null
        val key = cipher.open(row.id, requireNotNull(row.sealed)) ?: return@tx null
        MoonApiRequest(ticket, row.draft.workspace, key)
    }

    fun beginProbe(id: String, expectedVersion: String): MoonApiProbe? = tx { s, save ->
        val row = s.rows[id]?.takeIf { it.version == expectedVersion && configured(it) } ?: return@tx null
        val attempt = revision()
        save(s.copy(rows = s.rows + (id to row.copy(activeProbe = attempt))))
        MoonApiProbe(row.ticket(), attempt)
    }

    fun finishProbe(probe: MoonApiProbe, signal: MoonApiSignal): Boolean = tx { s, save ->
        require(signal !in setOf(MoonApiSignal.NOT_TESTED, MoonApiSignal.SAVED_ONLY))
        val row = current(s, probe.ticket)?.takeIf { it.activeProbe == probe.attempt && it.draft.model == probe.ticket.model } ?: return@tx false
        save(s.copy(rows = s.rows + (row.id to row.copy(connection = signal, activeProbe = null))))
        true
    }

    /** Call only after the image body is validated by the existing generation decoder. */
    fun recordImageOutput(ticket: MoonApiTicket): Boolean = tx { s, save ->
        val row = current(s, ticket)?.takeIf(::configured) ?: return@tx false
        save(s.copy(rows = s.rows + (row.id to row.copy(outputModels = row.outputModels + ticket.model))))
        true
    }

    fun recordVisionOutput(ticket: MoonApiTicket): Boolean = tx { s, save ->
        val row = current(s, ticket)?.takeIf { it.id == s.visionId && visionConfigured(it) && it.ticket() == ticket } ?: return@tx false
        if (!row.visionVerified) save(s.copy(rows = s.rows + (row.id to row.copy(visionVerified = true))))
        true
    }

    private fun visionConfigured(row: MoonApiRow) = row.draft.provider.visionModel != null && configured(row)

    private fun configured(row: MoonApiRow) = row.draft.provider.canEdit && row.sealed != null &&
        isCatalogModel(row.draft.provider, row.draft.model) &&
        (!row.draft.provider.requiresWorkspace || row.draft.workspace?.let(ImageProvider.Companion::validWorkspaceId) == true)

    private fun current(s: MoonApiState, ticket: MoonApiTicket) = s.rows[ticket.id]?.takeIf {
        it.version == ticket.version && it.draft.provider == ticket.provider &&
            (it.draft.model == ticket.model || (it.legacy && isCatalogModel(ticket.provider, ticket.model)))
    }

    private fun MoonApiRow.ticket(model: String = draft.model) = MoonApiTicket(id, version, draft.provider, model)
    private fun revision() = newToken().also { require(isGeneratedToken(it)) { "Invalid revision token" } }

    private fun validate(input: MoonApiProfileDraft): MoonApiProfileDraft {
        val alias = input.alias.trim()
        require(alias.isNotBlank() && alias.length <= 60 && alias.none(Char::isISOControl)) { "Invalid profile alias" }
        require(input.provider.canEdit && isCatalogModel(input.provider, input.model)) { "Unsupported provider model" }
        val workspace = input.workspace?.trim()?.takeIf(String::isNotEmpty)
        require(if (input.provider.requiresWorkspace) workspace?.let(ImageProvider.Companion::validWorkspaceId) == true
        else workspace == null) { "Invalid workspace" }
        return input.copy(alias = alias, workspace = workspace)
    }

    companion object {
        fun legacyId(provider: ImageProvider) = "legacy:${provider.name}"
        private fun isGeneratedToken(value: String) = value.matches(Regex("[a-f0-9-]{8,64}"))
        internal fun isCatalogModel(provider: ImageProvider, model: String) =
            PhotoQuality.entries.any { provider.editModel(it) == model }
    }
}

/** Classifies an already parsed, bounded connection-test observation; performs no network. */
internal object MoonApiProbeSignals {
    fun http(code: Int, semanticAuthSuccess: Boolean = false, listedModels: Set<String>? = null,
             requestedModel: String? = null): MoonApiSignal = when {
        code in 300..399 -> MoonApiSignal.REDIRECT_REJECTED
        code == 401 -> MoonApiSignal.CREDENTIAL_REJECTED
        code == 403 -> MoonApiSignal.ACCESS_DENIED
        code == 404 -> MoonApiSignal.ENDPOINT_OR_MODEL_UNAVAILABLE
        code == 429 -> MoonApiSignal.QUOTA_OR_RATE_LIMIT
        code in 500..599 -> MoonApiSignal.PROVIDER_ERROR
        code !in 200..299 -> MoonApiSignal.PROVIDER_ERROR
        !semanticAuthSuccess -> MoonApiSignal.MALFORMED_RESPONSE
        requestedModel != null && listedModels != null -> if (requestedModel in listedModels)
            MoonApiSignal.REQUESTED_MODEL_LISTED else MoonApiSignal.MODEL_UNAVAILABLE
        else -> MoonApiSignal.AUTHENTICATED
    }
}
