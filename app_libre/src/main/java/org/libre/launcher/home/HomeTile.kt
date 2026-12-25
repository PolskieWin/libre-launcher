package org.libre.launcher.home

import java.util.UUID

/** One tile of the home screen, positioned and sized in grid cells. Serialized with Gson. */
class HomeTile {
    @JvmField var id: String? = null
    /** Name of a [HomeTileType]. */
    @JvmField var type: String? = null
    @JvmField var x: Int = 0
    @JvmField var y: Int = 0
    @JvmField var w: Int = 0
    @JvmField var h: Int = 0
    /** Instance tiles only: the instance key, empty follows the selected instance. */
    @JvmField var instanceKey: String? = null
    /** Separator/text tiles only: label text, empty for a plain line. */
    @JvmField var label: String? = null

    constructor()

    constructor(type: HomeTileType, x: Int, y: Int, w: Int, h: Int) {
        this.id = UUID.randomUUID().toString()
        this.type = type.name
        this.x = x
        this.y = y
        this.w = w
        this.h = h
    }

    fun getType(): HomeTileType? = HomeTileType.fromName(type)

    companion object {
        @JvmStatic
        fun create(type: HomeTileType): HomeTile = HomeTile(type, 0, 0, type.defaultW, type.defaultH)
    }
}
