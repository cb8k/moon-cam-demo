package io.github.mooncam.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Optional wiring only. No init-time access and never connects to any network. */
internal fun openMoonApiProfiles(context: Context): MoonApiProfiles =
    MoonApiProfiles(MoonAndroidApiBackend(context.applicationContext), MoonAndroidApiCipher())

internal object MoonApiProfileJson {
    fun encode(state: MoonApiState): String {
        val rows = JSONArray()
        state.rows.values.forEach { row ->
            val values = JSONObject()
                .put("id", row.id).put("revision", row.version).put("editVersion", row.editVersion).put("alias", row.draft.alias)
                .put("provider", row.draft.provider.name).put("model", row.draft.model)
                .put("workspace", row.draft.workspace).put("legacy", row.legacy)
                .put("legacyEvidence", row.legacyEvidence.name).put("probe", row.activeProbe)
                .put("connection", row.connection.name).put("visionVerified", row.visionVerified)
                .put("outputModels", JSONArray(row.outputModels.sorted()))
            row.sealed?.let { values.put("sealed", JSONObject().put("data", it.ciphertext)
                .put("iv", it.iv).put("aad", it.boundToProfile)) }
            rows.put(values)
        }
        return JSONObject().put("schema", 1).put("active", state.activeId)
            .put("vision", state.visionId ?: JSONObject.NULL).put("rows", rows).toString()
    }

    fun decode(json: String): MoonApiState {
        val state = JSONObject(json)
        require(state.getInt("schema") == 1) { "Unsupported credentials store schema" }
        val rows = state.getJSONArray("rows")
        val mapped = linkedMapOf<String, MoonApiRow>()
        repeat(rows.length()) { i ->
            val value = rows.getJSONObject(i)
            val id = value.getString("id")
            require(id !in mapped) { "Duplicate API profiles" }
            val provider = ImageProvider.valueOf(value.getString("provider"))
            val model = value.getString("model")
            require(model.isNotBlank() && model.length <= 200 && model.none(Char::isISOControl)) { "Invalid stored model ID" }
            val output = value.getJSONArray("outputModels")
            val outputModels = (0 until output.length()).map(output::getString).toSet()
            require(outputModels.all { it.isNotBlank() && it.length <= 200 && it.none(Char::isISOControl) }) { "Invalid verified model ID" }
            val sealed = value.optJSONObject("sealed")?.let {
                MoonSealedApiKey(it.getString("data"), it.getString("iv"), it.getBoolean("aad"))
            }
            mapped[id] = MoonApiRow(
                id = id, version = value.getString("revision"), editVersion = value.getString("editVersion"),
                draft = MoonApiProfileDraft(value.getString("alias"), provider, model, value.optionalString("workspace")),
                sealed = sealed, legacy = value.getBoolean("legacy"),
                legacyEvidence = MoonLegacyApiEvidence.valueOf(value.getString("legacyEvidence")),
                activeProbe = value.optionalString("probe"),
                connection = MoonApiSignal.valueOf(value.getString("connection")),
                outputModels = outputModels,
                visionVerified = value.optBoolean("visionVerified", false)
            )
        }
        val active = state.optionalString("active")
        require(active == null || active in mapped) { "Dangling API profile selection" }
        // Older files did not have an independent read role. Preserve only the old working route.
        val vision = if (state.has("vision")) state.optionalString("vision")
        else active?.takeIf { mapped[it]?.draft?.provider == ImageProvider.OPENAI }
        require(vision == null || mapped[vision]?.draft?.provider?.visionModel != null) { "Invalid vision profile selection" }
        return MoonApiState(mapped, active, vision)
    }

    private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)
}

internal class MoonAndroidApiBackend(context: Context) : MoonApiBackend {
    private val prefs = context.getSharedPreferences("secure_openai", Context.MODE_PRIVATE)
    private val store = AtomicFile(File(context.noBackupFilesDir, "moon-api-profiles-v1.json"))

    override fun <T> transaction(block: (MoonApiState?, () -> MoonLegacyApiState, (MoonApiState) -> Unit) -> T): T =
        synchronized(LOCK) {
            val state = try {
                MoonApiProfileJson.decode(store.readFully().toString(Charsets.UTF_8))
            } catch (_: FileNotFoundException) {
                // An absent first-run file is normal, but an unreadable existing store is not.
                check(!store.baseFile.exists() && !File(store.baseFile.path + ".bak").exists()) {
                    "Unable to open encrypted API profiles"
                }
                null
            } catch (_: Exception) {
                // JSON parser failures may include source content; retain the previous store and fail closed.
                throw IllegalStateException("Unable to read encrypted API profiles")
            }
            block(state, ::oldState) { change ->
                val encoded = MoonApiProfileJson.encode(change).toByteArray(Charsets.UTF_8)
                val output = store.startWrite()
                try {
                    output.write(encoded)
                    output.fd.sync()
                    store.finishWrite(output)
                } catch (_: Exception) {
                    store.failWrite(output)
                    throw IllegalStateException("Unable to save API profiles")
                }
            }
        }

    private fun oldState(): MoonLegacyApiState {
        val rows = ImageProvider.entries.filter { it.canEdit }.map { p ->
            fun field(name: String) = if (p == ImageProvider.OPENAI) name else "${p.name}_$name"
            val encrypted = prefs.getString(field("api_key_ciphertext"), null)
            val iv = prefs.getString(field("api_key_iv"), null)
            val revision = prefs.getString(field("config_revision"), "legacy").orEmpty()
            val workspace = prefs.getString(field("workspace"), null)?.takeIf(ImageProvider.Companion::validWorkspaceId)
            val sealed = if (!encrypted.isNullOrEmpty() && !iv.isNullOrEmpty())
                MoonSealedApiKey(encrypted, iv, boundToProfile = false) else null
            MoonLegacyApiRow(p, revision, workspace, sealed,
                prefs.getString(field("last_success_revision"), null) == revision,
                p == ImageProvider.OPENAI && prefs.getString("recipe_vision_success_revision", null) == revision &&
                    prefs.getString("recipe_vision_success_model", null) == MoonServiceCapabilityStatus.RECIPE_VISION_MODEL)
        }
        return MoonLegacyApiState(ImageProvider.fromId(prefs.getString("image_provider", null)), rows)
    }

    private companion object {
        val LOCK = Any()
    }
}

internal class MoonAndroidApiCipher : MoonApiCipher {
    override fun seal(profileId: String, secret: MoonApiSecret): MoonSealedApiKey = synchronized(LOCK) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(true) ?: error("Android Keystore unavailable"))
        cipher.updateAAD(binding(profileId))
        val plain = secret.forUse().toByteArray(Charsets.UTF_8)
        try {
            MoonSealedApiKey(Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP),
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP), true)
        } finally { plain.fill(0) }
    }

    override fun open(profileId: String, sealed: MoonSealedApiKey): MoonApiSecret? = synchronized(LOCK) {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = key(false) ?: return@synchronized null
            cipher.init(Cipher.DECRYPT_MODE, key,
                GCMParameterSpec(128, Base64.decode(sealed.iv, Base64.NO_WRAP)))
            if (sealed.boundToProfile) cipher.updateAAD(binding(profileId))
            val plain = cipher.doFinal(Base64.decode(sealed.ciphertext, Base64.NO_WRAP))
            try { MoonApiSecret(String(plain, Charsets.UTF_8)) } finally { plain.fill(0) }
        } catch (_: Exception) { null }
    }

    private fun binding(id: String) = "MoonApiProfile.v1:$id".toByteArray(Charsets.UTF_8)

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(MoonUpgradeCompat.SECURE_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(KeyGenParameterSpec.Builder(MoonUpgradeCompat.SECURE_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private companion object {
        val LOCK = Any()
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
