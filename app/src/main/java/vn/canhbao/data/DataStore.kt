package vn.canhbao.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import vn.canhbao.BuildConfig
import vn.canhbao.core.SmallSource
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
 * Dữ liệu cả nước nằm trong máy, đọc từng ô khi cần nên chạy được khi mất mạng. Có hai gói tách rời:
 * gói cảnh báo đổi mỗi ngày, và gói đường nhỏ chỉ để vẽ, nặng hơn nên khoảng mỗi tháng mới đổi.
 */
object DataStore : TileSource {
    private const val TAG = "DataStore"
    private const val SUPPORTED_FORMAT = 1

    private val alerts = Pack("vn-data.zip", "manifest.json")
    private val roads = Pack("vn-roads.zip", "roads.json")

    val manifest: Manifest? get() = alerts.manifest
    val roadsManifest: Manifest? get() = roads.manifest
    /** Tăng mỗi khi thay gói cảnh báo, để engine biết mà nạp lại. */
    val generation: Int get() = alerts.generation
    /** Tăng khi thay bất cứ gói nào, để bản đồ vẽ lại. */
    val mapGeneration: Int get() = alerts.generation + roads.generation

    sealed interface Result {
        data class Updated(val m: Manifest) : Result
        data object UpToDate : Result
        data class Failed(val message: String) : Result
    }

    fun open(ctx: Context) {
        alerts.open(ctx)
        roads.open(ctx)
    }

    override fun load(latIdx: Int, lonIdx: Int): Tile? = alerts.read(latIdx, lonIdx) { TileCodec.decode(it) }

    val smallRoads = SmallSource { i, j -> roads.read(i, j) { TileCodec.decodeSmall(i, j, it) } }

    /** Chạy ở luồng nền. Đường nhỏ tải lỗi thì chỉ ghi lại, lần kiểm tra sau thử tiếp: thiếu nó cảnh báo vẫn đủ. */
    fun update(ctx: Context, baseUrl: String = BuildConfig.DATA_URL): Result {
        if (baseUrl.isBlank()) return Result.Failed("Bản cài này chưa được gắn địa chỉ dữ liệu")
        val a = alerts.update(ctx, baseUrl)
        val r = roads.update(ctx, baseUrl)
        return if (a == Result.UpToDate && r is Result.Updated) r else a
    }

    /** Một file ZIP các ô kèm file mô tả. Bản đầu đi kèm APK; bản tải về được kiểm mã băm rồi mới thay bản cũ. */
    private class Pack(private val zipName: String, private val manifestName: String) {
        private val lock = Any()
        private var zip: ZipFile? = null
        @Volatile var manifest: Manifest? = null
            private set
        @Volatile var generation = 0
            private set

        fun open(ctx: Context): Unit = synchronized(lock) {
            if (zip != null) return@synchronized
            val dir = dir(ctx)
            try {
                val bundled = runCatching { ctx.assets.open(manifestName).use { Manifest.parse(it.reader().readText()) } }.getOrNull()
                val local = readManifest(File(dir, manifestName))
                // Cài bản APK mới có dữ liệu mới hơn dữ liệu đã tải thì dùng bản trong APK.
                if (bundled != null && (local == null || !File(dir, zipName).exists() || bundled.version > local.version)) {
                    val tmp = File(dir, "$zipName.tmp")
                    ctx.assets.open(zipName).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    replace(dir, tmp, ctx.assets.open(manifestName).use { it.reader().readText() })
                }
                load(dir)
                Log.i(TAG, "$zipName bản ${manifest?.version}")
            } catch (e: IOException) {
                Log.e(TAG, "Không mở được $zipName", e)
            }
        }

        fun <T> read(latIdx: Int, lonIdx: Int, decode: (ByteArray) -> T): T? {
            val name = TileCodec.tileName(latIdx, lonIdx)
            return try {
                val bytes = synchronized(lock) {
                    val z = zip ?: return null
                    val e = z.getEntry(name) ?: return null
                    z.getInputStream(e).use { it.readBytes() }
                }
                decode(bytes)
            } catch (ex: Exception) {
                Log.e(TAG, "Ô dữ liệu hỏng: $zipName $name", ex)
                null
            }
        }

        fun update(ctx: Context, baseUrl: String): Result {
            val dir = dir(ctx)
            val tmp = File(dir, "$zipName.download")
            return try {
                val text = get("$baseUrl/$manifestName").use { it.inputStream.reader().readText() }
                val m = Manifest.parse(text)
                when {
                    m.format > SUPPORTED_FORMAT -> Result.Failed("Dữ liệu mới cần phiên bản app mới hơn")
                    manifest?.let { m.version <= it.version } == true -> Result.UpToDate
                    else -> {
                        download("$baseUrl/$zipName", tmp, m)
                        synchronized(lock) {
                            zip?.close(); zip = null
                            replace(dir, tmp, text)
                            load(dir)
                        }
                        Result.Updated(m)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cập nhật $zipName lỗi", e)
                Result.Failed(e.message ?: "Lỗi mạng")
            } finally {
                tmp.delete()
            }
        }

        private fun download(url: String, to: File, m: Manifest) {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            get(url).use { c ->
                c.inputStream.use { i ->
                    to.outputStream().use { o ->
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
        }

        /** Xoá manifest trước, ghi lại sau cùng: nếu bị ngắt giữa chừng thì lần sau app nạp lại từ APK thay vì đọc cặp file lệch nhau. */
        private fun replace(dir: File, newZip: File, manifestText: String) {
            val mf = File(dir, manifestName)
            val z = File(dir, zipName)
            mf.delete()
            if (z.exists() && !z.delete()) throw IOException("Không thay được dữ liệu cũ")
            if (!newZip.renameTo(z)) throw IOException("Không lưu được dữ liệu mới")
            mf.writeText(manifestText)
        }

        private fun load(dir: File) {
            zip = ZipFile(File(dir, zipName))
            manifest = readManifest(File(dir, manifestName))
            generation++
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
}
