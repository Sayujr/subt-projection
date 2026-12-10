package dev.subt.trainingwidget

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
 * The Rainbow API key, encrypted with an Android Keystore AES-GCM key (alias "rainbow_key") and kept in Prefs.
 * The key never goes into the backup, the crash log or any other log. Every call is wrapped so a phone (or a test)
 * without a working Keystore just reports "no key" instead of crashing.
 */
object SecureKey {
    private const val ALIAS = "rainbow_key"
    private const val PROVIDER = "AndroidKeyStore"
    private const val K_ENC = "rw_key_enc"
    private const val K_IV = "rw_key_iv"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    private fun secret(alias: String = ALIAS): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER)
        ks.load(null)
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    /** Encrypts and stores [plain]; false when the Keystore isn't available (nothing is stored then). */
    fun save(ctx: Context, plain: String): Boolean = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret())
        val enc = c.doFinal(clean(plain).toByteArray(Charsets.UTF_8))
        sp(ctx).edit()
            .putString(K_ENC, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(K_IV, Base64.encodeToString(c.iv, Base64.NO_WRAP))
            .apply()
        true
    }.getOrDefault(false)

    fun has(ctx: Context): Boolean = sp(ctx).contains(K_ENC)

    /** The decrypted key, or null when none is saved or it can't be read. */
    /** API keys are letters and digits only: drop spaces, line breaks and invisible characters picked up when copying. */
    fun clean(raw: String): String = raw.filter { it.isLetterOrDigit() && it.code < 128 }

    fun load(ctx: Context): String? = runCatching {
        val p = sp(ctx)
        val enc = Base64.decode(p.getString(K_ENC, null) ?: return@runCatching null, Base64.NO_WRAP)
        val iv = Base64.decode(p.getString(K_IV, null) ?: return@runCatching null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
        clean(String(c.doFinal(enc), Charsets.UTF_8)).takeIf { it.isNotBlank() }
    }.getOrNull()

    /** "••••abcd": only the last 4 characters. */
    fun masked(ctx: Context): String? {
        if (!has(ctx)) return null
        val k = load(ctx) ?: return "•••• (saved, can't be read)"
        return "••••" + k.takeLast(4)
    }

    fun remove(ctx: Context) {
        sp(ctx).edit().remove(K_ENC).remove(K_IV).apply()
        runCatching { KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ALIAS) }
    }

    // ---------------------------------------------------------------- the Hevy key: its own Keystore alias and prefs slots (Rainbow is untouched)

    private const val HEVY_ALIAS = "hevy_key"
    private const val H_ENC = "hevy_key_enc"
    private const val H_IV = "hevy_key_iv"

    /** Encrypts and stores the Hevy key (a UUID: hyphens are kept); false when the Keystore isn't available. */
    fun saveHevy(ctx: Context, plain: String): Boolean = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret(HEVY_ALIAS))
        val enc = c.doFinal(Gym.cleanHevyKey(plain).toByteArray(Charsets.UTF_8))
        sp(ctx).edit()
            .putString(H_ENC, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(H_IV, Base64.encodeToString(c.iv, Base64.NO_WRAP))
            .apply()
        true
    }.getOrDefault(false)

    fun hasHevy(ctx: Context): Boolean = sp(ctx).contains(H_ENC)

    fun loadHevy(ctx: Context): String? = runCatching {
        val p = sp(ctx)
        val enc = Base64.decode(p.getString(H_ENC, null) ?: return@runCatching null, Base64.NO_WRAP)
        val iv = Base64.decode(p.getString(H_IV, null) ?: return@runCatching null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(HEVY_ALIAS), GCMParameterSpec(128, iv))
        Gym.cleanHevyKey(String(c.doFinal(enc), Charsets.UTF_8)).takeIf { it.isNotBlank() }
    }.getOrNull()

    /** "••••abcd": only the last 4 characters. */
    fun maskedHevy(ctx: Context): String? {
        if (!hasHevy(ctx)) return null
        val k = loadHevy(ctx) ?: return "•••• (saved, can't be read)"
        return "••••" + k.takeLast(4)
    }

    fun removeHevy(ctx: Context) {
        sp(ctx).edit().remove(H_ENC).remove(H_IV).apply()
        runCatching { KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(HEVY_ALIAS) }
    }

    // ---------------------------------------------------------------- the intervals.icu API key: its own Keystore alias and prefs slots

    private const val ICU_ALIAS = "icu_key"
    private const val I_ENC = "icu_key_enc"
    private const val I_IV = "icu_key_iv"
    /** The decrypted key, kept in memory so the Keystore is asked once, not on every request / log line. */
    @Volatile private var icuCache: String? = null

    /** Encrypts and stores the intervals.icu key; false when the Keystore isn't available (nothing is stored then). */
    fun saveIcu(ctx: Context, plain: String): Boolean = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret(ICU_ALIAS))
        val enc = c.doFinal(plain.trim().toByteArray(Charsets.UTF_8))
        val ok = sp(ctx).edit()
            .putString(I_ENC, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(I_IV, Base64.encodeToString(c.iv, Base64.NO_WRAP))
            .commit()
        icuCache = null
        ok
    }.getOrDefault(false)

    fun hasIcu(ctx: Context): Boolean = sp(ctx).contains(I_ENC)

    fun loadIcu(ctx: Context): String? {
        icuCache?.let { return it }
        val k = runCatching {
            val p = sp(ctx)
            val enc = Base64.decode(p.getString(I_ENC, null) ?: return@runCatching null, Base64.NO_WRAP)
            val iv = Base64.decode(p.getString(I_IV, null) ?: return@runCatching null, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, secret(ICU_ALIAS), GCMParameterSpec(128, iv))
            String(c.doFinal(enc), Charsets.UTF_8).trim().takeIf { it.isNotBlank() }
        }.getOrNull()
        icuCache = k
        return k
    }

    fun removeIcu(ctx: Context) {
        sp(ctx).edit().remove(I_ENC).remove(I_IV).commit()
        icuCache = null
        runCatching { KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ICU_ALIAS) }
    }

    /**
     * Where the intervals.icu key is kept: "keystore" or, when the phone's Keystore can't be used, the old plain preference ("pref").
     * Called with the plain key to store, it stores it encrypted, reads it back, and only then removes the plain copy; if any step fails
     * the plain copy stays, so the key is never lost.
     */
    fun storeIcuKey(ctx: Context, plain: String, plainPrefKey: String = "api_key"): String {
        val key = plain.trim()
        if (key.isEmpty()) return "none"
        val stored = saveIcu(ctx, key) && loadIcu(ctx) == key
        val e = sp(ctx).edit()
        if (stored) { e.remove(plainPrefKey).commit(); return "keystore" }
        // the plain copy is the only good one now: a stale encrypted key must not win over it
        e.remove(I_ENC).remove(I_IV).putString(plainPrefKey, key).commit()
        icuCache = null
        return "pref"
    }

    /** The intervals.icu key: from the Keystore; a plain key left by an older version is moved there first (store, read back, then delete the old). */
    fun icuKey(ctx: Context, plainPrefKey: String = "api_key"): String? {
        loadIcu(ctx)?.let { k ->
            // an older plain copy beside a working encrypted one is stale
            if (sp(ctx).contains(plainPrefKey)) sp(ctx).edit().remove(plainPrefKey).commit()
            return k
        }
        val old = sp(ctx).getString(plainPrefKey, null)?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // one attempt per run of the app: a phone whose Keystore can't be used keeps the plain key and doesn't retry on every call
        if (!migrationTried) { migrationTried = true; storeIcuKey(ctx, old, plainPrefKey) }
        return old
    }

    @Volatile private var migrationTried = false
}
