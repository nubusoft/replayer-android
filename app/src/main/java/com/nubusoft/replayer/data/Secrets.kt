// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import com.nubusoft.replayer.addon.Addon
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.parseServers
import com.nubusoft.replayer.network.toJson
import com.nubusoft.replayer.origin.validBase
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.usenet.parseAccounts
import com.nubusoft.replayer.usenet.toJson
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Account secrets (debrid API keys, one per [Debrid] provider), stored encrypted with an AES-GCM key that never leaves the Android
 * Keystore. Write-only from the UI: it can tell whether a key is set, never show it.
 */
/** What a Nebula provider brings to play its links, set by adding it (ConfigImporter). Sealed; never shown. */
enum class ProviderField(val pref: String) {
    URL("provider_url"), SECRET("provider_secret"),
}

class Secrets(private val prefs: SharedPreferences) {
    /** Null when there is none, or it isn't text. */
    private fun text(name: String): String? = try { prefs.getString(name, null) } catch (_: ClassCastException) { null }

    /** The providers' settings; each one stored wrong counts as its default (standard F42). An Origin whose key can't be read is none ([made]). */
    private class Catalogs(stored: String?, made: (String) -> com.nubusoft.replayer.origin.Origin?) {
        private val json = runCatching { org.json.JSONObject(stored!!) }.getOrDefault(org.json.JSONObject())
        val nebula = json.opt("nebula") as? Boolean ?: true
        val origin by lazy { (json.opt("url") as? String)?.let(made) }
        val url get() = origin?.base.orEmpty()
        val enabled get() = url.isNotEmpty() && json.opt("enabled") == true

        /** With other values. One of Origin that can't be read stays as it was stored while nobody writes another. */
        fun with(url: String, enabled: Boolean, nebula: Boolean) = org.json.JSONObject(json.toString()).put("nebula", nebula)
            .apply { if (url.isNotEmpty() || this@Catalogs.url.isNotEmpty() || !has("url")) put("url", url).put("enabled", enabled) }.toString()
    }

    private val catalogSettings = mutableStateOf(Catalogs(text("catalogSettings"), ::originAt))
    val nebulaEnabled get() = catalogSettings.value.nebula
    val originUrl get() = catalogSettings.value.url
    val originEnabled get() = catalogSettings.value.enabled
    fun hasOriginKey() = originUrl.isNotEmpty()
    internal fun origin(): com.nubusoft.replayer.origin.Origin? = if (originEnabled) savedOrigin() else null

    /** Also while it is off, to check it before it is switched on. */
    internal fun savedOrigin(): com.nubusoft.replayer.origin.Origin? = catalogSettings.value.origin
    private fun originAt(url: String) = runCatching { com.nubusoft.replayer.origin.Origin(url, decrypt(text("originKey")!!)) }.getOrNull()

    /** Whether they can be saved: an Origin has its key with it, or is the one that is saved. */
    fun validCatalogs(url: String, key: String, enabled: Boolean): Boolean =
        key.length <= 512 && key.all { it in '!'..'~' } &&
            if (url.isEmpty()) !enabled else validBase(url) && (key.isNotEmpty() || url == originUrl)

    @Synchronized fun setCatalogs(url: String, key: String, enabled: Boolean, nebula: Boolean) {
        require(validCatalogs(url, key, enabled))
        keep(catalogSettings.value.with(url, enabled, nebula)) {
            if (key.isNotEmpty()) putString("originKey", encrypt(key)) else if (url != originUrl) remove("originKey")
        }
    }

    /** Nebula's switch alone: whatever is stored of Origin, it can always be saved. */
    @Synchronized fun setNebula(on: Boolean) = keep(catalogSettings.value.with(originUrl, originEnabled, on))

    private fun keep(settings: String, more: SharedPreferences.Editor.() -> Unit = {}) {
        val before = savedOrigin()
        prefs.edit { more(); putString("catalogSettings", settings) }
        catalogSettings.value = Catalogs(settings, ::originAt)
        if (!originEnabled) before?.forgetRefusal()
    }

    private val limit = mutableStateOf(
        (try { prefs.getInt("usenetLimit", USENET_LIMIT) } catch (_: ClassCastException) { USENET_LIMIT }).takeIf { it in 1..UsenetAccount.MAX_CONNECTIONS } ?: USENET_LIMIT,
    )
    val usenetLimit get() = limit.value

    fun setUsenetLimit(value: Int) {
        require(value in 1..UsenetAccount.MAX_CONNECTIONS)
        prefs.edit { putInt("usenetLimit", value) }
        limit.value = value
    }

    private val accounts = mutableStateOf(
        text("usenet")?.let { runCatching { JSONArray(decrypt(it)).readable("usenet", UsenetAccount::id) { one -> parseAccounts(one).single() } }.getOrNull() }.orEmpty().take(UsenetAccount.MAX_CONNECTIONS),
    )
    val usenetAccounts: List<UsenetAccount> get() = accounts.value

    @Synchronized fun setUsenetAccounts(value: List<UsenetAccount>) {
        require(value.size <= UsenetAccount.MAX_CONNECTIONS && value.all { it.isComplete })
        val encoded = JSONArray(value.map { it.toJson(includePassword = true) })
        prefs.edit { if (value.isEmpty()) remove("usenet") else putString("usenet", encrypt(encoded.toString())) }
        accounts.value = value.toList()
    }

    private val storedServers = text("network")?.let { runCatching { JSONArray(decrypt(it)) }.getOrNull() } ?: JSONArray()
    private val servers = mutableStateOf(
        storedServers.readable("network", NetworkServer::id) { one -> parseServers(one).single() }.take(NetworkServer.MAX),
    )
    /** Some of the stored servers couldn't be read, so they are no more (F41b). Not when it is the whole list: that may be the key store's fault. */
    val lostServers = servers.value.size < storedServers.length()

    /** The servers of the Network tab (standard F130). Observable. */
    val networkServers: List<NetworkServer> get() = servers.value

    @Synchronized fun setNetworkServers(value: List<NetworkServer>) {
        require(value.size <= NetworkServer.MAX && value.all { it.isComplete })
        val encoded = JSONArray(value.map { it.toJson(includePassword = true) })
        prefs.edit { if (value.isEmpty()) remove("network") else putString("network", encrypt(encoded.toString())) }
        servers.value = value.toList()
    }

    private val storedAddons = mutableStateOf(
        text("addons")?.let { runCatching { JSONArray(decrypt(it)).readable("addons", Addon::id) { one -> Addon.parse(one.getJSONObject(0)) } }.getOrNull() }.orEmpty(),
    )

    /** The addons of Stremio's kind (standard F160), in the person's order. Their addresses are secrets. Observable. */
    val addons: List<Addon> get() = storedAddons.value

    @Synchronized fun setAddons(value: List<Addon>) {
        val before = addons
        prefs.edit { if (value.isEmpty()) remove("addons") else putString("addons", encrypt(JSONArray(value.map { it.toJson() }).toString())) }
        storedAddons.value = value.toList()
        for (b in before) if (value.none { it.address == b.address && it.enabled }) Refusals.forget(b.address)
        for (b in before) if (value.none { it.id == b.id && it.address == b.address }) Playback.links?.forgetFrom("addon:" + b.id)
    }

    /** What the user accepted of [server] (B912), unless it was changed or removed meanwhile. */
    @Synchronized fun trust(server: NetworkServer, fingerprint: String): NetworkServer? {
        if (server !in networkServers) return null
        val trusting = server.copy(trusted = fingerprint)
        setNetworkServers(networkServers.map { if (it.id == server.id) trusting else it })
        return trusting
    }

    private val configured = Debrid.entries.associateWith { mutableStateOf(prefs.contains(it.pref)) }
    private val tmdbConfigured = mutableStateOf(prefs.contains(TMDB_PREF))

    /** Observable: whether [d] has a key stored. */
    fun has(d: Debrid): Boolean = configured.getValue(d).value

    /** The key, or null. A key the Keystore can no longer open (cleared app data, restored backup) counts as none.
     *  Cleaned here too: versions before 0.6.5 saved what was pasted as it came. */
    fun key(d: Debrid): String? = text(d.pref)?.let { runCatching { cleanKey(decrypt(it)) }.getOrNull() }

    /** Observable: whether the user has set their own TMDB API key. */
    fun hasTmdbKey(): Boolean = tmdbConfigured.value

    /** The user's TMDB key (v3 API key or v4 Bearer token), else null. Write-only in the UI. */
    fun tmdbKey(): String? = text(TMDB_PREF)?.let { runCatching { cleanKey(decrypt(it)) }.getOrNull() }

    fun setTmdbKey(key: String?) {
        val k = cleanKey(key)
        prefs.edit { if (k.isEmpty()) remove(TMDB_PREF) else putString(TMDB_PREF, encrypt(k)) }
        tmdbConfigured.value = k.isNotEmpty()
        onTmdbKey()
    }

    /** After the TMDB key was set or removed, from wherever it was. */
    @Volatile var onTmdbKey: () -> Unit = {}

    /** The link with Trakt (standard F183), or null: a pair that the Keystore can no longer open counts as not linked. */
    internal fun trakt(): String? = text(TRAKT_PREF)?.let { runCatching { decrypt(it) }.getOrNull() }

    /** On disk when it returns: the pair before it works no more. */
    internal fun setTrakt(tokens: String?) = prefs.edit(commit = true) { if (tokens == null) remove(TRAKT_PREF) else putString(TRAKT_PREF, encrypt(tokens)) }

    /** Whether a Nebula provider was added, on or off. */
    fun hasProvider(): Boolean = prefs.contains(ProviderField.URL.pref)

    fun provider(f: ProviderField): String? = text(f.pref)?.let { runCatching { decrypt(it) }.getOrNull() }?.takeIf { it.isNotBlank() }

    fun setProvider(f: ProviderField, value: String?) {
        val v = value?.trim().orEmpty()
        val same = v == provider(f).orEmpty()
        prefs.edit { if (v.isEmpty()) remove(f.pref) else putString(f.pref, encrypt(v)) }
        if (!same) Playback.links?.forgetFrom(KeptLinks.NEBULA)
    }

    /** Saves [key]; null or blank removes it. */
    fun setKey(d: Debrid, key: String?) {
        val k = cleanKey(key)
        val same = k == key(d).orEmpty()
        prefs.edit { if (k.isEmpty()) remove(d.pref) else putString(d.pref, encrypt(k)) }
        if (!same) Playback.links?.forgetFrom(d.label)
        configured.getValue(d).value = k.isNotEmpty()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    internal fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    internal fun decrypt(stored: String): String {
        val sealed = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return String(cipher.doFinal(sealed, 12, sealed.size - 12))
    }

    private companion object {
        const val KEY_ALIAS = "replayer-secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TMDB_PREF = "tmdb_api_key"
        const val TRAKT_PREF = "trakt"
        const val USENET_LIMIT = 16
    }
}

/**
 * A pasted API key without spaces, line breaks or invisible characters, wherever they are: no service has them in its
 * keys, and a line break inside can't go in a header, so every request failed before leaving the device.
 */
internal fun cleanKey(key: String?): String =
    key.orEmpty().filterNot { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }

/** Longer than any address or key the app takes. */
private const val MAX_TEXT = 2048

/** What a text field keeps of what is typed or pasted, here and on the phone page: only digits where a number goes (B19). */
internal fun cleanText(text: String, number: Boolean = false): String {
    val kept = text.filter { if (number) it in '0'..'9' else !it.isISOControl() }
    // Counted whole, so that an emoji is never cut in half.
    return if (kept.codePointCount(0, kept.length) <= MAX_TEXT) kept else kept.substring(0, kept.offsetByCodePoints(0, MAX_TEXT))
}
