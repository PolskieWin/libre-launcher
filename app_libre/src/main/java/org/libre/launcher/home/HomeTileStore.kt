package org.libre.launcher.home

import android.content.Context
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import org.libre.launcher.R
import org.libre.launcher.RustManifestParser
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** Keeps the tiles of the home screen (right) and sidebar (left) in default preferences. */
object HomeTileStore {
    const val COLUMNS = 12
    const val SIDEBAR_COLUMNS = 6
    const val MIN_ROWS = 4
    private const val MAX_TILES = 128
    private const val FORMAT_VERSION = 3
    private const val PREF_KEY = "home_tiles_v2"
    private const val PREF_SIDEBAR_KEY = "sidebar_tiles_v1"
    private const val PREF_OLD_SIDEBAR_ORDER = "sidebar_order_v1"

    private val gson = Gson()
    private val tileListType = object : TypeToken<List<HomeTile>>() {}.type

    /** An exported or imported layout: home tiles and optional sidebar tiles. */
    class Layout(
        @JvmField val tiles: List<HomeTile>,
        @JvmField val sidebarTiles: List<HomeTile>?,
    )

    @JvmStatic
    fun load(context: Context): List<HomeTile> =
        read(context, PREF_KEY, COLUMNS) ?: defaults()

    @JvmStatic
    fun loadSidebar(context: Context): List<HomeTile> =
        read(context, PREF_SIDEBAR_KEY, SIDEBAR_COLUMNS) ?: sidebarDefaults(context)

    private fun read(context: Context, key: String, columns: Int): List<HomeTile>? {
        val json = PreferenceManager.getDefaultSharedPreferences(context).getString(key, null) ?: return null
        if (RustManifestParser.isAvailable()) {
            val sanitizedJson = RustManifestParser.sanitizeHomeTilesJson(json, columns) ?: return null
            return try {
                gson.fromJson<List<HomeTile>>(sanitizedJson, tileListType)
            } catch (_: JsonParseException) {
                null
            }
        }
        return try {
            val loaded = gson.fromJson<List<HomeTile>>(json, tileListType) ?: return null
            sanitizeFallback(loaded, columns)
        } catch (_: JsonParseException) {
            null
        }
    }

    @JvmStatic
    fun save(context: Context, tiles: List<HomeTile>) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PREF_KEY, gson.toJson(tiles)).apply()
    }

    @JvmStatic
    fun saveSidebar(context: Context, tiles: List<HomeTile>) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PREF_SIDEBAR_KEY, gson.toJson(tiles)).apply()
    }

    @JvmStatic
    fun reset(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .remove(PREF_KEY).remove(PREF_SIDEBAR_KEY).remove(PREF_OLD_SIDEBAR_ORDER).apply()
    }

    @JvmStatic
    fun defaults(): List<HomeTile> = arrayListOf(
        HomeTile(HomeTileType.WIKI, 0, 0, COLUMNS / 2, 1),
        HomeTile(HomeTileType.DISCORD, COLUMNS / 2, 0, COLUMNS / 2, 1),
    )

    @JvmStatic
    fun sidebarDefaults(context: Context): List<HomeTile> {
        val w = SIDEBAR_COLUMNS
        val quick = HomeTile(HomeTileType.TEXT, 0, 0, w, 1).apply {
            label = context.getString(R.string.mcl_section_quick_actions)
        }
        val tools = HomeTile(HomeTileType.TEXT, 0, 4, w, 1).apply {
            label = context.getString(R.string.mcl_section_instance_tools)
        }
        return arrayListOf(
            quick,
            HomeTile(HomeTileType.BROWSE_CONTENT, 0, 1, w, 1),
            HomeTile(HomeTileType.CUSTOM_CONTROLS, 0, 2, w, 1),
            HomeTile(HomeTileType.SEPARATOR, 0, 3, w, 1),
            tools,
            HomeTile(HomeTileType.MANAGE_CONTENT, 0, 5, w, 1),
            HomeTile(HomeTileType.OPEN_FOLDER, 0, 6, w, 1),
            HomeTile(HomeTileType.INSTALL_JAR, 0, 7, w, 1),
            HomeTile(HomeTileType.SHARE_LOGS, 0, 8, w, 1),
        )
    }

    private fun sanitizeFallback(loaded: List<HomeTile>, columns: Int): List<HomeTile> {
        val tiles = ArrayList<HomeTile>(loaded.size)
        for (tile in loaded) {
            if (tiles.size >= MAX_TILES) break
            if (tile.getType() == null) continue
            if (tile.id.isNullOrEmpty()) tile.id = UUID.randomUUID().toString()
            tile.w = tile.w.coerceIn(1, columns)
            tile.h = max(1, tile.h)
            tile.x = max(0, tile.x)
            tile.y = max(0, tile.y)
            tiles.add(tile)
        }
        return tiles
    }

    @JvmStatic
    fun toJson(tiles: List<HomeTile>, sidebarTiles: List<HomeTile>): String {
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.exportHomeLayoutJson(gson.toJson(tiles), gson.toJson(sidebarTiles))
        }
        val root = JsonObject().apply {
            addProperty("version", FORMAT_VERSION)
            addProperty("columns", COLUMNS)
            add("tiles", gson.toJsonTree(tiles))
            addProperty("sidebarColumns", SIDEBAR_COLUMNS)
            add("sidebarTiles", gson.toJsonTree(sidebarTiles))
        }
        return GsonBuilder().setPrettyPrinting().create().toJson(root)
    }

    @JvmStatic
    fun parse(json: String?): Layout? {
        if (json == null) return null
        if (RustManifestParser.isAvailable()) {
            val parsedRaw = RustManifestParser.parseHomeLayoutJson(json) ?: return null
            return try {
                val obj = JsonParser.parseString(parsedRaw).asJsonObject
                val tilesEl = obj.get("tiles") ?: return null
                val tiles = gson.fromJson<List<HomeTile>>(tilesEl, tileListType) ?: return null
                val sidebarEl = obj.get("sidebarTiles")
                val sidebar = if (sidebarEl != null && sidebarEl.isJsonArray) {
                    gson.fromJson<List<HomeTile>>(sidebarEl, tileListType)
                } else {
                    null
                }
                Layout(tiles, sidebar)
            } catch (_: RuntimeException) {
                null
            }
        }
        return try {
            val root = JsonParser.parseString(json)
            val tilesElement: JsonElement?
            var sidebarElement: JsonElement? = null
            var columns = COLUMNS
            var sidebarColumns = SIDEBAR_COLUMNS
            when {
                root.isJsonArray -> tilesElement = root
                root.isJsonObject -> {
                    val obj = root.asJsonObject
                    tilesElement = obj.get("tiles")
                    sidebarElement = obj.get("sidebarTiles")
                    columns = intOr(obj.get("columns"), COLUMNS)
                    sidebarColumns = intOr(obj.get("sidebarColumns"), SIDEBAR_COLUMNS)
                }
                else -> return null
            }
            val tiles = readTilesFallback(tilesElement, columns, COLUMNS) ?: return null
            val sidebar = readTilesFallback(sidebarElement, sidebarColumns, SIDEBAR_COLUMNS)
            Layout(tiles, sidebar)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun intOr(element: JsonElement?, fallback: Int): Int {
        if (element == null || !element.isJsonPrimitive) return fallback
        return max(1, element.asInt)
    }

    private fun readTilesFallback(element: JsonElement?, fromColumns: Int, toColumns: Int): List<HomeTile>? {
        if (element == null || !element.isJsonArray) return null
        val array = element.asJsonArray
        if (array.size() > 0 && !array[0].isJsonObject) return null
        val loaded = gson.fromJson<List<HomeTile>>(array, tileListType) ?: return null
        val tiles = sanitizeFallback(loaded, max(fromColumns, toColumns))
        if (tiles.isEmpty() && loaded.isNotEmpty()) return null
        if (fromColumns != toColumns) {
            val scale = toColumns / fromColumns.toFloat()
            for (tile in tiles) {
                tile.x = (tile.x * scale).roundToInt()
                tile.w = max(1, (tile.w * scale).roundToInt())
            }
        }
        return tiles
    }
}
