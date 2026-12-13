package com.dsh.feature.settings.logic

import com.dsh.core.designsystem.kit.*
import com.dsh.core.model.SecretTokenStore
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Копия API-ключа на устройстве, зашифрованная ключом Android Keystore (AES-GCM).
 *
 * Нужна, чтобы «Настройки» показывали последние 4 символа, дату добавления и живой баланс
 * провайдера. Сам ключ наружу не отдаётся: [last4] и [addedAt] — для показа, [use] —
 * только для запроса баланса внутри приложения. Копировать или показать ключ целиком нельзя.
 */
object ApiKeyVault : SecretTokenStore {
    private const val PREFS = "dsh_key_vault"
    private const val ALIAS = "dsh_api_key_vault"
    private const val V2_PREFIX = "v2:"
    private val vaultLock = Any()

    @Volatile private var app: Context? = null

    fun init(context: Context) { app = context.applicationContext }

    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    /**
     * Запомнить ключ для ссылки [ref] (например `DEEPSEEK_API_KEY`).
     * Привязывает шифротекст через AES-GCM AAD к [ref].
     * @return false — Keystore не зашифровал ключ (G-36): тогда ничего не сохраняется, и «Настройки» не покажут
     *   «ключ …abcd сохранён», который нельзя использовать.
     */
    override fun save(ref: String, key: String): Boolean = synchronized(vaultLock) {
        val p = prefs() ?: return@synchronized false
        val enc = runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, secret())
                updateAAD(ref.toByteArray(Charsets.UTF_8))
            }
            V2_PREFIX + Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(c.doFinal(key.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrNull()
        if (enc == null) {
            return@synchronized false
        }
        storeCipher(p, ref, key.takeLast(4), enc, System.currentTimeMillis())
    }

    /** commit() can fail after updating memory; a failed replacement must retain the old key. */
    @Synchronized
    internal fun storeCipher(p: android.content.SharedPreferences, ref: String, last4: String, encrypted: String, added: Long): Boolean {
        val before = p.all.let { values -> listOf("last4", "added", "enc", "lost").associate { "$ref.$it" to values["$ref.$it"] } }
        val saved = runCatching { p.edit()
            .putString("$ref.last4", last4)
            .putLong("$ref.added", added)
            .putString("$ref.enc", encrypted)
            .remove("$ref.lost")
            .commit() }.getOrDefault(false)
        if (!saved) {
            val rollback = p.edit()
            for ((name, value) in before) when (value) {
                is String -> rollback.putString(name, value)
                is Long -> rollback.putLong(name, value)
                is Boolean -> rollback.putBoolean(name, value)
                else -> rollback.remove(name)
            }
            // Restore memory even if the device still cannot write. Never report success.
            runCatching { rollback.commit() }
        }
        return saved
    }

    /** Сохранённый ключ больше не расшифровывается (ключ Keystore потерян): его нужно ввести заново. */
    override fun lost(ref: String): Boolean = prefs()?.getBoolean("$ref.lost", false) == true

    override fun last4(ref: String): String? = prefs()?.getString("$ref.last4", null)

    fun addedAt(ref: String): Long? = prefs()?.getLong("$ref.added", 0L)?.takeIf { it > 0 }

    override fun has(ref: String): Boolean = last4(ref) != null

    private fun isPermanentKeyLoss(t: Throwable): Boolean =
        t is javax.crypto.AEADBadTagException ||
            t is java.security.InvalidKeyException ||
            t is java.security.UnrecoverableKeyException ||
            t is android.security.keystore.KeyPermanentlyInvalidatedException

    /** Расшифровать ключ на время [block] — только для запросов к провайдеру из приложения. */
    override suspend fun <T> use(ref: String, block: suspend (String) -> T): T? {
        val key = synchronized(vaultLock) {
            val enc = prefs()?.getString("$ref.enc", null) ?: return null
            val decrypted = runCatching {
                val hasAad = enc.startsWith(V2_PREFIX)
                val body = if (hasAad) enc.removePrefix(V2_PREFIX) else enc
                val parts = body.split(":")
                require(parts.size == 2) { "malformed vault record" }
                val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                val data = Base64.decode(parts[1], Base64.NO_WRAP)
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
                    if (hasAad) updateAAD(ref.toByteArray(Charsets.UTF_8))
                }
                String(c.doFinal(data), Charsets.UTF_8)
            }
            decrypted.getOrElse { err ->
                // Удаляем запись и помечаем её как потерянную ТОЛЬКО при необратимой потере ключа Keystore;
                // временные сбои I/O/провайдера не должны уничтожать сохранённый ключ пользователя.
                if (isPermanentKeyLoss(err)) {
                    delete(ref)
                    prefs()?.edit()?.putBoolean("$ref.lost", true)?.apply()
                }
                return null
            }
        }
        return block(key)
    }

    override fun delete(ref: String) {
        synchronized(vaultLock) {
            prefs()?.edit()?.remove("$ref.last4")?.remove("$ref.added")?.remove("$ref.enc")?.apply()
        }
    }

    fun clearAll() {
        synchronized(vaultLock) {
            prefs()?.edit()?.clear()?.apply()
        }
    }
}
