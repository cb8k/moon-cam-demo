package io.github.mooncam.app

import org.json.JSONObject

/** No secrets in queue records. Explicit unknown/malformed schema never falls back to legacy. */
internal sealed interface MoonQueuedApiRoute {
    data object Legacy : MoonQueuedApiRoute
    data object Unavailable : MoonQueuedApiRoute
    data class Bound(val ticket: MoonApiTicket) : MoonQueuedApiRoute
}

internal object MoonQueuedApiCodec {
    private const val FIELD = "apiRoute"
    // Protect rollback to builds that ignore apiRoute but still compare configRevision.
    const val BLOCK_OLD_READER = "moon-explicit-route-no-legacy-fallback"

    // Only encoding/decoding metadata. Legacy lookup remains explicit, never derives from active selection.
    fun read(job: JSONObject): MoonQueuedApiRoute {
        if (!job.has(FIELD)) {
            return if (job.optString("configRevision") == BLOCK_OLD_READER) MoonQueuedApiRoute.Unavailable
            else MoonQueuedApiRoute.Legacy
        }
        if (job.optString("configRevision") != BLOCK_OLD_READER) return MoonQueuedApiRoute.Unavailable
        return try {
            val data = job.getJSONObject(FIELD)
            if (data.getInt("version") != 1) return MoonQueuedApiRoute.Unavailable
            val provider = ImageProvider.valueOf(data.getString("provider"))
            val ticket = MoonApiTicket(data.getString("id"), data.getString("revision"), provider, data.getString("model"))
            if (!isValid(ticket)) MoonQueuedApiRoute.Unavailable
            else MoonQueuedApiRoute.Bound(ticket)
        } catch (_: Exception) { MoonQueuedApiRoute.Unavailable }
    }

    fun write(job: JSONObject, route: MoonQueuedApiRoute): JSONObject {
        if (route == MoonQueuedApiRoute.Legacy) {
            job.remove(FIELD)
            return job
        }
        job.put("configRevision", BLOCK_OLD_READER)
        val encoded = if (route is MoonQueuedApiRoute.Bound && isValid(route.ticket)) with(route.ticket) {
            JSONObject().put("version", 1).put("provider", provider.name)
                .put("id", id).put("revision", version).put("model", model)
        } else JSONObject().put("version", 0)
        return job.put(FIELD, encoded)
    }

    private val uuid = Regex("[a-f0-9-]{8,64}")
    // Only explicit, post-bootstrap route tickets are accepted. Old methods use Legacy, not a fabricated ticket.
    private fun isValid(ticket: MoonApiTicket) =
        (uuid.matches(ticket.id) || ticket.id == MoonApiProfiles.legacyId(ticket.provider)) &&
            (uuid.matches(ticket.version) || (ticket.id == MoonApiProfiles.legacyId(ticket.provider) &&
                ticket.version == "legacy")) &&
            ticket.provider.canEdit && MoonApiProfiles.isCatalogModel(ticket.provider, ticket.model)
}

internal class MoonQueuedCredentials(
    val secret: MoonApiSecret,
    val workspace: String?,
    val model: String,
    val recordImageOutput: () -> Unit
) {
    override fun toString() = "MoonQueuedCredentials([redacted])"
}

internal object MoonQueuedApiRouter {
    fun resolve(
        route: MoonQueuedApiRoute,
        provider: ImageProvider,
        quality: PhotoQuality,
        legacyRevision: String,
        legacy: (ImageProvider, String, String) -> MoonQueuedCredentials?,
        claim: (MoonApiTicket) -> MoonQueuedCredentials?
    ): MoonQueuedCredentials? {
        val expectedModel = provider.editModel(quality) ?: return null
        return when (route) {
            MoonQueuedApiRoute.Legacy -> if (legacyRevision == MoonQueuedApiCodec.BLOCK_OLD_READER) null
                else legacy(provider, legacyRevision, expectedModel)
            MoonQueuedApiRoute.Unavailable -> null
            is MoonQueuedApiRoute.Bound -> {
                val captured = route.ticket
                if (captured.provider != provider || captured.model != expectedModel) null
                else claim(captured)?.takeIf { it.model == captured.model }
            }
        }
    }
}
