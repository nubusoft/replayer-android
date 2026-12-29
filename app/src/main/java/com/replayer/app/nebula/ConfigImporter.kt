// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.nebula

import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.StringRes
import com.replayer.app.R
import com.replayer.app.net.TooLargeException
import com.replayer.app.net.httpGet
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

data class ImportedNebulaConfig(
    val boot: Boot,
    val resolverUrl: String,
    val resolverSecret: String?,
)

/** Why a package was refused, for the log: [message] never repeats an address or what the package says. The user is told [reason]. */
class ImportRefused(message: String, cause: Throwable? = null, val reason: ImportReason? = ImportReason.NOT_CATALOG) : IOException(message, cause)

/** The only reasons the user is given for a failed import (standard F15): the error's own words could hold an address or a key. */
enum class ImportReason(@StringRes val text: Int) {
    UNREACHABLE(R.string.remote_import_unreachable),
    NOT_CATALOG(R.string.remote_import_not_catalog),
    KEY(R.string.remote_import_key),
    SPACE(R.string.remote_import_space),
}

/** Which of them applies to [e], or null. */
internal fun importReason(e: Throwable): ImportReason? = when {
    generateSequence(e) { it.cause }.take(8).any { it is ErrnoException && it.errno == OsConstants.ENOSPC } -> ImportReason.SPACE
    e is ImportRefused -> e.reason
    // Of [Boot.parse], the only one an import throws: what sync.json says is no catalog.
    e is NebulaException || e is ZipException || e is TooLargeException -> ImportReason.NOT_CATALOG
    e is IOException -> ImportReason.UNREACHABLE
    else -> null
}

/** What the user is told of a failed import, with the texts that [say] gives. */
internal fun importFailed(e: Throwable, say: (Int) -> String): String =
    listOfNotNull(R.string.remote_error_import, importReason(e)?.text).joinToString(". ", transform = say)

/** Reads only the public sync configuration from a Kodi addon ZIP; it never extracts or executes addon files. */
object ConfigImporter {
    private const val CONFIG_PATH = "plugin.video.nebula/resources/sync.json"
    private const val MAX_URL_LENGTH = 2_048
    private const val MAX_ARCHIVE_BYTES = 8L * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 16L * 1024 * 1024
    private const val MAX_CONFIG_BYTES = 64 * 1024
    private const val MAX_ENTRIES = 256
    private const val MAX_LISTING_BYTES = 256L * 1024
    private val PACKAGE_NAME = Regex("""(?<![A-Za-z0-9._-])plugin\.video\.nebula-(\d{1,9})\.(\d{1,9})\.(\d{1,9})\.zip(?![A-Za-z0-9._-])""")

    /**
     * [url] is the addon ZIP itself, or the site that publishes it: then the newest package listed in its `repo/`
     * is used, so the address survives new addon versions. Blocking: call off the main thread.
     */
    fun download(url: String): ImportedNebulaConfig {
        val address = validatePackageUrl(url)
        val listing = listingUrl(address)
        val source = if (listing == null) address else {
            val page = httpGet(listing, MAX_LISTING_BYTES)
            if (page.status !in 200..299) throw ImportRefused("HTTP ${page.status} reading the package list", reason = refusal(page.status))
            // Only the name comes from the page: the package is always fetched from the address the user gave.
            listing + (newestPackage(page.body.toString(Charsets.UTF_8)) ?: throw ImportRefused("no addon package found in repo/"))
        }
        val response = httpGet(source, MAX_ARCHIVE_BYTES)
        if (response.status !in 200..299) throw ImportRefused("HTTP ${response.status} downloading package", reason = refusal(response.status))
        return parseZip(response.body)
    }

    internal fun refusal(status: Int) = if (status == 401 || status == 403) ImportReason.KEY else ImportReason.UNREACHABLE

    /**
     * Saves an imported package, its catalog location and what plays its links, and turns the catalog on. Shared by
     * Settings and the phone page so both import the same way.
     */
    fun install(config: ImportedNebulaConfig, prefs: com.replayer.app.data.UserPrefs) {
        val secrets = com.replayer.app.data.Playback.secrets
        prefs.catalogBoot = config.boot
        secrets.setProvider(com.replayer.app.data.ProviderField.URL, config.resolverUrl)
        secrets.setProvider(com.replayer.app.data.ProviderField.SECRET, config.resolverSecret)
        secrets.setCatalogs(secrets.rebornUrl, "", secrets.rebornEnabled, nebula = true)
    }

    /** Forgets the provider. The downloaded catalog stays on disk, off, so adding it again only fetches what changed. */
    fun remove(prefs: com.replayer.app.data.UserPrefs) {
        val secrets = com.replayer.app.data.Playback.secrets
        prefs.catalogBoot = null
        com.replayer.app.data.ProviderField.entries.forEach { secrets.setProvider(it, null) }
        secrets.setCatalogs(secrets.rebornUrl, "", secrets.rebornEnabled, nebula = false)
    }

    fun parseZip(archive: ByteArray): ImportedNebulaConfig {
        if (archive.size > MAX_ARCHIVE_BYTES) throw ImportRefused("package exceeds size limit")
        var config: ByteArray? = null
        var expanded = 0L
        var entries = 0
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                if (entries > MAX_ENTRIES) throw ImportRefused("package has too many entries")
                if (entry.name.length > 512) throw ImportRefused("package entry name is too long")
                val isConfig = entry.name == CONFIG_PATH && !entry.isDirectory
                if (isConfig && config != null) throw ImportRefused("package contains duplicate sync configuration")
                val out = if (isConfig) ByteArrayOutputStream() else null
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    expanded += count
                    if (expanded > MAX_EXPANDED_BYTES) throw ImportRefused("package expands beyond size limit")
                    if (out != null) {
                        if (out.size() + count > MAX_CONFIG_BYTES) throw ImportRefused("sync configuration exceeds size limit")
                        out.write(buffer, 0, count)
                    }
                }
                if (out != null) config = out.toByteArray()
                zip.closeEntry()
            }
        }
        val jsonBytes = config ?: throw ImportRefused("package does not contain $CONFIG_PATH")
        val json = try {
            JSONObject(jsonBytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw ImportRefused("sync configuration is not valid JSON", e)
        }
        val boot = Boot.parse(json)
        val resolverUrl = json.optString("r").trim()
        validateResolverUrl(resolverUrl)
        val secret = if (!json.has("rs") || json.isNull("rs")) {
            null
        } else {
            val value = json.opt("rs")
            if (value !is String) throw ImportRefused("resolver secret must be a string")
            value.trim().takeIf { it.isNotEmpty() }
                ?.also { if (it.length > 4_096) throw ImportRefused("resolver secret is too long") }
        }
        return ImportedNebulaConfig(boot, resolverUrl, secret)
    }

    /** The `repo/` listing of a site address, or null when [url] already points at a ZIP. */
    internal fun listingUrl(url: String): String? {
        val uri = URI(url)
        val path = uri.rawPath.orEmpty().trimEnd('/')
        if (path.endsWith(".zip", ignoreCase = true)) return null
        return "https://${uri.rawAuthority}" + (if (path.endsWith("/repo")) path else "$path/repo") + "/"
    }

    /** File name of the highest version in a listing (compared as numbers: 0.1.10 is newer than 0.1.9). */
    internal fun newestPackage(listing: String): String? = PACKAGE_NAME.findAll(listing)
        .maxWithOrNull(compareBy({ it.groupValues[1].toInt() }, { it.groupValues[2].toInt() }, { it.groupValues[3].toInt() }))
        ?.value

    internal fun validatePackageUrl(value: String): String {
        val url = value.trim()
        if (url.length > MAX_URL_LENGTH) throw ImportRefused("package URL is too long", reason = null)
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            throw ImportRefused("package URL is invalid", e, reason = null)
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawFragment != null
        ) {
            throw ImportRefused("package URL must be an HTTPS URL without credentials or fragment", reason = null)
        }
        return url
    }

    internal fun validateResolverUrl(value: String) {
        val uri = try {
            URI(value)
        } catch (e: Exception) {
            throw ImportRefused("resolver URL is invalid", e)
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null
        ) {
            throw ImportRefused("sync configuration needs an HTTPS resolver URL in \"r\"")
        }
    }
}
