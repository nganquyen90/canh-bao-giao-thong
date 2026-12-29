package vn.canhbao.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import vn.canhbao.core.Fix
import vn.canhbao.core.Kind
import vn.canhbao.core.Poi
import java.io.File
import kotlin.math.roundToInt

/** Camera, biển người dùng tự lưu khi đang chạy. Lưu GeoJSON để chia sẻ thẳng vào nguồn cộng đồng được. */
class UserPoints(ctx: Context) {
    private val file = File(ctx.applicationContext.filesDir, "diem-cua-toi.geojson")
    private val features: MutableList<JSONObject> = read()

    val count get() = features.size
    fun pois(): List<Poi> = features.mapNotNull(::toPoi)
    fun geoJson(): String = JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString(2)

    fun add(kind: Kind, fix: Fix, heading: Float, value: Int = 0): Poi {
        val props = JSONObject().put("kind", jsName(kind)).put("value", value).put("dir", heading.roundToInt().mod(360))
            .put("label", "").put("addedAt", System.currentTimeMillis())
        val geom = JSONObject().put("type", "Point").put("coordinates", JSONArray().put(fix.lon).put(fix.lat))
        val f = JSONObject().put("type", "Feature").put("properties", props).put("geometry", geom)
        features += f
        save()
        return toPoi(f)!!
    }

    fun removeLast(): Boolean {
        if (features.isEmpty()) return false
        features.removeAt(features.size - 1)
        save()
        return true
    }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(geoJson())
        tmp.renameTo(file)
    }

    private fun read(): MutableList<JSONObject> = runCatching {
        val a = JSONObject(file.readText()).getJSONArray("features")
        MutableList(a.length()) { a.getJSONObject(it) }
    }.getOrDefault(mutableListOf())

    private fun toPoi(f: JSONObject): Poi? = runCatching {
        val p = f.getJSONObject("properties")
        val c = f.getJSONObject("geometry").getJSONArray("coordinates")
        val kind = Kind.entries.first { jsName(it) == p.getString("kind") }
        Poi(kind, SOURCE_USER, 0, p.optInt("value"), p.optInt("dir", -1), c.getDouble(1), c.getDouble(0), p.optString("label"))
    }.getOrNull()

    companion object {
        const val SOURCE_USER = 5
        /** Tên loại dùng trong pipeline/format.mjs: SPEED_CAMERA -> speedCamera. */
        fun jsName(k: Kind) = k.name.lowercase().split('_').mapIndexed { i, s -> if (i == 0) s else s.replaceFirstChar { it.uppercase() } }.joinToString("")
    }
}
