package vn.canhbao.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import vn.canhbao.BuildConfig
import vn.canhbao.core.Tile
import vn.canhbao.core.TileCodec
import vn.canhbao.core.TileSource
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

data class Manifest(
    val format: Int, val version: String, val osmTimestamp: String, val size: Long, val sha256: String,
    val cameras: Int, val signs: Int, val taggedRoads: Int, val attribution: String,
) {
    companion object {
        fun parse(s: String): Manifest = JSONObject(s).run {
            Manifest(
                getInt("format"), getString("version"), getString("osmTimestamp"), getLong("size"), getString("sha256"),
                optInt("cameras"), optInt("signs"), optInt("taggedRoads"), optString("attribution"),
            )
        }
    }
}

/**
 * Gói dữ liệu cả nước nằm trong một file ZIP trên máy, đọc từng ô khi cần nên chạy được khi mất mạng.
 * Bản đầu đi kèm APK; bản mới tải về được kiểm mã băm rồi mới thay bản cũ.
 */
object DataStore : TileSource {
    private const val TAG = "DataStore"
    private const val SUPPORTED_FORMAT = 1
    private const val ZIP = "vn-data.zip"
    private const val MANIFEST = "manifest.json"

    private val lock = Any()
    private var zip: ZipFile? = null
    @Volatile var manifest: Manifest? = null
        private set
    /** Tăng mỗi khi thay gói dữ liệu, để engine biết mà nạp lại. */
    @Volatile var generation = 0
        private set

    sealed interface Result {
        data class Updated(val m: Manifest) : Result
        data object UpToDate : Result
        data class Failed(val message: String) : Result
    }

    fun open(ctx: Context) = synchronized(lock) {
        if (zip != null) return@synchronized
        val dir = dir(ctx)
        try {
            val bundled = runCatching { ctx.assets.open(MANIFEST).use { Manifest.parse(it.reader().readText()) } }.getOrNull()
            val local = readManifest(File(dir, MANIFEST))
            // Cài bản APK mới có dữ liệu mới hơn dữ liệu đã tải thì dùng bản trong APK.
            if (bundled != null && (local == null || !File(dir, ZIP).exists() || bundled.version > local.version)) {
                val tmp = File(dir, "$ZIP.tmp")
                ctx.assets.open(ZIP).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                replace(dir, tmp, ctx.assets.open(MANIFEST).use { it.reader().readText() })
            }
            load(dir)
        } catch (e: IOException) {
            Log.e(TAG, "Không mở được dữ liệu", e)
        }
    }

    override fun load(latIdx: Int, lonIdx: Int): Tile? = synchronized(lock) {
        val z = zip ?: return null
        val e = z.getEntry(TileCodec.tileName(latIdx, lonIdx)) ?: return null
        try {
            TileCodec.decode(z.getInputStream(e).use { it.readBytes() })
        } catch (ex: Exception) {
            Log.e(TAG, "Ô dữ liệu hỏng: ${e.name}", ex)
            null
        }
    }

    /** Chạy ở luồng nền. */
    fun update(ctx: Context, baseUrl: String = BuildConfig.DATA_URL): Result {
        if (baseUrl.isBlank()) return Result.Failed("Bản cài này chưa được gắn địa chỉ dữ liệu")
        val dir = dir(ctx)
        val tmp = File(dir, "$ZIP.download")
        return try {
            val text = get("$baseUrl/$MANIFEST").use { it.inputStream.reader().readText() }
            val m = Manifest.parse(text)
            when {
                m.format > SUPPORTED_FORMAT -> Result.Failed("Dữ liệu mới cần phiên bản app mới hơn")
                manifest?.let { m.version <= it.version } == true -> Result.UpToDate
                else -> {
                    val md = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    get("$baseUrl/$ZIP").use { c ->
                        c.inputStream.use { i ->
                            tmp.outputStream().use { o ->
                                val buf = ByteArray(1 shl 16)
                                while (true) {
                                    val n = i.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > m.size) throw IOException("Tải về lớn hơn dự kiến")
                                    md.update(buf, 0, n)
                                    o.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    val sha = md.digest().joinToString("") { "%02x".format(it) }
                    if (sha != m.sha256) throw IOException("Dữ liệu tải về không khớp mã kiểm tra")
                    synchronized(lock) {
                        zip?.close(); zip = null
                        replace(dir, tmp, text)
                        load(dir)
                    }
                    Result.Updated(m)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cập nhật dữ liệu lỗi", e)
            Result.Failed(e.message ?: "Lỗi mạng")
        } finally {
            tmp.delete()
        }
    }

    private class Conn(val c: HttpURLConnection) : AutoCloseable {
        val inputStream get() = c.inputStream
        override fun close() = c.disconnect()
    }

    private fun get(url: String): Conn {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.useCaches = false
        if (c.responseCode != 200) { c.disconnect(); throw IOException("Máy chủ dữ liệu trả mã ${c.responseCode}") }
        return Conn(c)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "map").apply { mkdirs() }
    private fun readManifest(f: File) = if (f.exists()) runCatching { Manifest.parse(f.readText()) }.getOrNull() else null

    /** Xoá manifest trước, ghi lại sau cùng: nếu bị ngắt giữa chừng thì lần sau app nạp lại từ APK thay vì đọc cặp file lệch nhau. */
    private fun replace(dir: File, newZip: File, manifestText: String) {
        val mf = File(dir, MANIFEST)
        val z = File(dir, ZIP)
        mf.delete()
        if (z.exists() && !z.delete()) throw IOException("Không thay được dữ liệu cũ")
        if (!newZip.renameTo(z)) throw IOException("Không lưu được dữ liệu mới")
        mf.writeText(manifestText)
    }

    private fun load(dir: File) {
        zip = ZipFile(File(dir, ZIP))
        manifest = readManifest(File(dir, MANIFEST))
        generation++
    }
}
