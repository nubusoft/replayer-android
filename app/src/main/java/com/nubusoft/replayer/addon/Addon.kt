// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.origin.validBase
import java.net.URI
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** What an addon can give, and be asked for or not (standard F160). */
enum class Part(val id: String) { TITLES("titles"), FILES("files"), /** Its lists as rows of their own on Home (standard B992). */ ROWS("rows") }

/** An addon of Stremio's kind (standard F160), a server that somebody else runs. */
data class Addon(
    /** Ours: two addons can say the same one of their own. */
    val id: String,
    /** Without its final `/manifest.json`. A secret: people's settings and keys travel in its path (F161). */
    val address: String,
    val enabled: Boolean,
    /** The parts of it that are switched off. */
    val off: Set<Part>,
    val manifest: Manifest,
    /** When [manifest] was read. */
    val readAt: Long,
    /** Its logo as a PNG in Base64 (F170). */
    val logo: String? = null,
    /** Whether [address] was of the home network when it was given: what its name says later doesn't count (F175). */
    val atHome: Boolean = false,
) {
    val host: String get() = URI(address).host
    fun gives(part: Part) = if (part == Part.FILES) manifest.givesFiles else manifest.givesTitles
    /** Whether it is asked for [part] (standard B961). */
    fun on(part: Part) = enabled && part !in off && gives(part) && (part != Part.ROWS || Part.TITLES !in off)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", STREMIO).put("address", address).put("enabled", enabled)
        .put("off", JSONArray(off.map { it.id })).put("manifest", manifest.toJson()).put("readAt", readAt).put("logo", logo).put("atHome", atHome)

    override fun toString() = "Addon($id)"

    companion object {
        const val STREMIO = "stremio"

        /** Throws if it isn't one that can be used. */
        fun parse(o: JSONObject): Addon {
            require(o.getString("kind") == STREMIO)
            val address = o.getString("address")
            require(addressOf("$address/manifest.json") == address)
            val off = o.getJSONArray("off")
            return Addon(
                UUID.fromString(o.getString("id")).toString(), address, o.getBoolean("enabled"),
                (0 until off.length()).mapNotNull { i -> Part.entries.firstOrNull { it.id == off.getString(i) } }.toSet(),
                Manifest.stored(o.getJSONObject("manifest")), o.getLong("readAt"), o.optString("logo").ifEmpty { null }, o.opt("atHome") == true,
            )
        }

        /** What is typed, as it is kept (F161), or null if it isn't the address of an addon. */
        fun addressOf(typed: String): String? {
            val scheme = typed.trim().substringBefore("://", "").lowercase()
            if (scheme != "https" && scheme != "stremio") return null
            val address = "https://" + typed.trim().substringAfter("://")
            return address.takeIf { it.endsWith(MANIFEST) && validBase(it) && it.all { c -> c in '!'..'~' } }?.removeSuffix(MANIFEST)
        }

        const val MANIFEST = "/manifest.json"
    }
}

/** Why an addon can't be added (F164). */
enum class Refusal { ADDRESS, UNREACHABLE, MANIFEST, CONFIGURE, NOTHING, ALREADY }

class AddonRefused(val why: Refusal) : Exception(why.name)

/** What one of an addon's resources is for; [prefixes] null: any id. */
data class Resource(val types: Set<MediaType>, val prefixes: List<String>?) {
    fun takes(type: MediaType, id: String) = type in types && prefixes?.any(id::startsWith) != false

    /**
     * The id that this resource takes a title by, of its two (F166): TMDB's only if its prefixes name it, as most addons know IMDb's alone.
     * Null: it isn't to be asked.
     */
    fun idFor(type: MediaType, tmdb: Long, imdb: () -> String?): String? {
        if (type !in types) return null
        if (prefixes?.any { it.startsWith("tmdb") && "tmdb:$tmdb".startsWith(it) } == true) return "tmdb:$tmdb"
        return imdb()?.takeIf { takes(type, it) }
    }
}

/** One of an addon's lists. [searches]: it can be asked for words; [shows]: also for no words. [name]: as the addon gives it, empty if it gives none; null where it was kept before names were. */
data class AddonList(val type: MediaType, val id: String, val pages: Boolean, val searches: Boolean, val shows: Boolean, val name: String? = "")

/** What Replayer takes of a manifest (F164). */
data class Manifest(
    val name: String, val description: String, val logo: String?, val lists: List<AddonList>,
    val catalog: Resource?, val meta: Resource?, val stream: Resource?,
) {
    val givesTitles get() = catalog != null && lists.any { it.shows }
    val givesFiles get() = stream != null

    fun toJson(): JSONObject = JSONObject().put("name", name).put("description", description).put("logo", logo)
        .put("lists", JSONArray(lists.map { JSONObject().put("type", it.type.db).put("id", it.id).put("pages", it.pages).put("searches", it.searches).put("shows", it.shows).put("name", it.name) }))
        .put("catalog", catalog?.stored()).put("meta", meta?.stored()).put("stream", stream?.stored())

    private fun Resource.stored() = JSONObject().put("types", JSONArray(types.map { it.db })).put("prefixes", prefixes?.let(::JSONArray))

    companion object {
        const val NAME = 100
        const val DESCRIPTION = 500
        /** Of those that are shown, and as many of those that are only searched (F163). */
        const val LISTS = 50
        /** Of an id or a prefix: longer than any that is known. */
        const val ID = 512

        fun stored(o: JSONObject): Manifest {
            fun resource(name: String) = o.optJSONObject(name)?.let { r -> Resource(typesOf(r.getJSONArray("types")), r.optJSONArray("prefixes")?.texts()) }
            return Manifest(
                o.getString("name"), o.getString("description"), o.text("logo"),
                o.getJSONArray("lists").objects().map { AddonList(typeOf(it.getString("type"))!!, it.getString("id"), it.getBoolean("pages"), it.getBoolean("searches"), it.getBoolean("shows"), if (it.has("name")) it.getString("name") else null) },
                resource("catalog"), resource("meta"), resource("stream"),
            )
        }

        /** Throws [AddonRefused] if it isn't one, or nothing of it can be used. */
        fun read(body: ByteArray): Manifest {
            val o = jsonOf(body) ?: throw AddonRefused(Refusal.MANIFEST)
            val name = o.text("name")?.take(ANALYSED)?.shown(NAME).orEmpty()
            val resources = o.optJSONArray("resources")
            val types = o.optJSONArray("types")
            if (o.text("id") == null || o.text("version") == null || name.isEmpty() || resources == null || types == null) throw AddonRefused(Refusal.MANIFEST)
            if (o.optJSONObject("behaviorHints")?.opt("configurationRequired") == true) throw AddonRefused(Refusal.CONFIGURE)
            val prefixes = o.optJSONArray("idPrefixes")?.texts()
            fun resource(wanted: String): Resource? {
                val one = (0 until resources.length()).map(resources::opt).firstOrNull { it == wanted || (it as? JSONObject)?.text("name") == wanted } ?: return null
                val own = one as? JSONObject
                return Resource(typesOf(own?.optJSONArray("types") ?: types), own?.optJSONArray("idPrefixes")?.texts() ?: prefixes).takeIf { it.types.isNotEmpty() }
            }
            val lists = o.optJSONArray("catalogs")?.objects().orEmpty().mapNotNull { c ->
                val extras = c.optJSONArray("extra")?.objects().orEmpty()
                fun has(extra: String) = extras.any { it.text("name") == extra }
                val needed = extras.filter { it.opt("isRequired") == true }.map { it.text("name") }.toSet()
                val id = c.text("id")
                val type = typeOf(c.text("type"))
                if (type == null || id == null || id.length > ID || id == "." || id == ".." || (needed - "search").isNotEmpty()) null
                else AddonList(type, id, has("skip"), has("search"), needed.isEmpty(), c.text("name")?.take(ANALYSED)?.shown(NAME).orEmpty())
            }.distinctBy { it.type to it.id }.let { all ->
                val (shown, searched) = all.partition { it.shows }
                val taken = (shown.take(LISTS) + searched.take(LISTS)).toSet()
                all.filter { it in taken }
            }
            val found = Manifest(name, o.text("description")?.take(ANALYSED)?.shown(DESCRIPTION).orEmpty(), o.text("logo")?.takeIf { it.length <= 2048 && it.startsWith("https://") }, lists, resource("catalog"), resource("meta"), resource("stream"))
            if (!found.givesTitles && !found.givesFiles) throw AddonRefused(Refusal.NOTHING)
            return found
        }

        private fun typeOf(name: String?) = MediaType.entries.firstOrNull { it.db == name }
        private fun typesOf(a: JSONArray) = a.texts().mapNotNull(::typeOf).toSet()
        private fun JSONArray.texts() = (0 until length()).mapNotNull { opt(it) as? String }.filter { it.length <= ID }
    }
}
