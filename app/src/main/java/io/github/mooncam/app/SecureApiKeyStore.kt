package io.github.mooncam.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureApiKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun selection(): ImageProvider = ImageProvider.fromId(preferences.getString("image_provider", null))

    fun select(provider: ImageProvider) {
        preferences.edit().putString("image_provider", provider.name).apply()
    }

    private fun field(provider: ImageProvider, name: String): String =
        if (provider == ImageProvider.OPENAI) name else "${provider.name}_$name"

    fun revision(provider: ImageProvider) = preferences.getString(field(provider, "config_revision"), "legacy").orEmpty()
    private fun android.content.SharedPreferences.Editor.nextRevision(provider: ImageProvider) =
        putString(field(provider, "config_revision"), java.util.UUID.randomUUID().toString())

    internal class RequestConfiguration(val apiKey: String, val workspace: String?)

    internal fun snapshot(provider: ImageProvider, expectedRevision: String): RequestConfiguration? =
        synchronized(CONFIG_LOCK) {
            if (revision(provider) != expectedRevision) return@synchronized null
            val key = load(provider)?.takeIf { it.isNotBlank() } ?: return@synchronized null
            val workspace = workspace(provider)
            if (provider.requiresWorkspace && workspace == null) return@synchronized null
            RequestConfiguration(key, workspace)
        }

    fun save(apiKey: String, provider: ImageProvider = ImageProvider.OPENAI) = synchronized(CONFIG_LOCK) {
        require(provider.canEdit)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))

        preferences.edit()
            .putString(field(provider, KEY_CIPHERTEXT), Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(field(provider, KEY_IV), Base64.encodeToString(cipher.iv, Base64.NO_WRAP)).nextRevision(provider)
            .apply()
    }

    fun load(provider: ImageProvider = ImageProvider.OPENAI): String? {
        if (!provider.canEdit) return null
        return try {
            val encrypted = preferences.getString(field(provider, KEY_CIPHERTEXT), null) ?: return null
            val iv = preferences.getString(field(provider, KEY_IV), null) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun workspace(provider: ImageProvider): String? =
        preferences.getString(field(provider, "workspace"), null)?.takeIf(ImageProvider.Companion::validWorkspaceId)

    fun saveWorkspace(provider: ImageProvider, workspace: String) = synchronized(CONFIG_LOCK) {
        require(provider.requiresWorkspace && ImageProvider.validWorkspaceId(workspace))
        if (this.workspace(provider) == workspace) return@synchronized
        preferences.edit().putString(field(provider, "workspace"), workspace).nextRevision(provider).apply()
    }

    internal fun recordSuccessfulImageEdit(provider: ImageProvider, requestRevision: String) = synchronized(CONFIG_LOCK) {
        if (revision(provider) == requestRevision) {
            preferences.edit().putString(field(provider, "last_success_revision"), requestRevision).apply()
        }
    }

    internal fun hasVerifiedImageEdit(provider: ImageProvider): Boolean = synchronized(CONFIG_LOCK) {
        preferences.getString(field(provider, "last_success_revision"), null) == revision(provider)
    }

    /** A parsed, successful recommendation proves only this model and key revision. */
    internal fun recordSuccessfulRecipeVision(provider: ImageProvider, requestRevision: String) = synchronized(CONFIG_LOCK) {
        if (provider == ImageProvider.OPENAI && revision(provider) == requestRevision) {
            preferences.edit().putString("recipe_vision_success_revision", requestRevision)
                .putString("recipe_vision_success_model", MoonServiceCapabilityStatus.RECIPE_VISION_MODEL).apply()
        }
    }

    internal fun hasVerifiedRecipeVision(provider: ImageProvider): Boolean = synchronized(CONFIG_LOCK) {
        provider == ImageProvider.OPENAI &&
            preferences.getString("recipe_vision_success_revision", null) == revision(provider) &&
            preferences.getString("recipe_vision_success_model", null) == MoonServiceCapabilityStatus.RECIPE_VISION_MODEL
    }

    fun clear(provider: ImageProvider) = synchronized(CONFIG_LOCK) {
        preferences.edit().remove(field(provider, KEY_CIPHERTEXT))
            .remove(field(provider, KEY_IV)).nextRevision(provider).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        val CONFIG_LOCK = Any()
        const val PREFERENCES_NAME = "secure_openai"
        const val KEY_CIPHERTEXT = "api_key_ciphertext"
        const val KEY_IV = "api_key_iv"
        const val KEY_ALIAS = MoonUpgradeCompat.SECURE_KEY_ALIAS
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
