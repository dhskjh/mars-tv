package io.wren.ministream.pairing

import android.content.Context
import android.net.wifi.WifiManager
import fi.iki.elonen.NanoHTTPD
import io.wren.ministream.data.Store
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 局域网配对服务：手机/电脑浏览器访问 http://电视IP:端口/?k=口令
 *
 * GET  /                -> 添加页（直播源 / 节目单两个表单 + 推送文本 + 导出）
 * POST /add?k=口令       -> 添加直播源或节目单（form: type=playlist|epg, name, url, switch）
 * POST /push?k=口令      -> 接收 m3u 文本（form: content），直接作为当前播放列表地址
 * GET  /export?k=口令    -> 导出当前播放列表地址
 */
class PairingServer(
    private val context: Context,
    private val store: Store,
    port: Int,
) : NanoHTTPD(port) {

    private val json = Json { ignoreUnknownKeys = true }

    override fun serve(session: IHTTPSession): Response {
        val token = store.settings.pairingToken
        val k = session.parms["k"] ?: session.uri.substringAfter("k=", "").substringBefore("&")
        // 写操作（添加 / 推送 / 导出 / 备份 / 恢复）必须校验口令；空口令时一律拒绝。
        // 以前是 token.isNotBlank() 才校验，导致没设口令时局域网任何人都能改源。
        val isWrite = session.method == Method.POST ||
            session.uri.startsWith("/export") || session.uri.startsWith("/backup")
        if (isWrite && (token.isBlank() || k != token)) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "invalid token")
        }
        // 主页也要求口令，避免未授权的人看到已保存的源地址（含 /restore 上传页）
        if (token.isBlank() || k != token) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "请在电视上开启配对并设置口令")
        }

        return when {
            session.method == Method.POST && session.uri.startsWith("/add") -> handleAdd(session)
            session.method == Method.POST && session.uri.startsWith("/push") -> handlePush(session)
            session.method == Method.POST && session.uri.startsWith("/restore") -> handleRestore(session)
            session.uri.startsWith("/export") -> handleExport()
            session.uri.startsWith("/backup") -> handleBackup()
            session.uri.startsWith("/restore") -> newFixedLengthResponse(Response.Status.OK, MIME_HTML, restorePage())
            else -> newFixedLengthResponse(Response.Status.OK, MIME_HTML, page())
        }
    }

    /**
     * 自己读原始 body 并按 UTF-8 解析表单。
     *
     * 不能用 NanoHTTPD 的 `parseBody`：它把 urlencoded 表单按单字节处理，
     * 中文会变成一串 U+FFFD 替换字符（实测「测试直播源」提交后全是问号）。
     * 这里直接读 Content-Length 字节、按 UTF-8 解码，再做百分号解码。
     */
    private fun readForm(session: IHTTPSession): Map<String, String> {
        val len = session.headers["content-length"]?.toIntOrNull() ?: return emptyMap()
        if (len <= 0 || len > MAX_BYTES) return emptyMap()
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = runCatching { session.inputStream.read(buf, read, len - read) }.getOrDefault(-1)
            if (n <= 0) break
            read += n
        }
        val body = String(buf, 0, read, Charsets.UTF_8)
        return body.split("&").mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val k = part.substringBefore("=")
            val v = part.substringAfter("=", "")
            val dk = runCatching { java.net.URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
            val dv = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            dk to dv
        }.toMap()
    }

    private fun handleAdd(session: IHTTPSession): Response {
        val form = readForm(session)
        val type = form["type"].orEmpty().trim().ifBlank { "playlist" }
        val name = form["name"].orEmpty().trim()
        val url = form["url"].orEmpty().trim()
        val switch = form["switch"].orEmpty().lowercase() in setOf("on", "true", "1", "yes")

        if (url.isBlank() || url.length > 4096) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "地址为空或过长")
        }

        val s = store.settings
        if (type == "epg") {
            val n = name.ifBlank { "节目单 ${s.epgSources.size + 1}" }
            val map = s.epgSources + (n to url)
            store.settings = if (switch) s.copy(epgSources = map, epgUrl = url) else s.copy(epgSources = map)
        } else {
            val n = name.ifBlank { "直播源 ${s.sources.size + 1}" }
            val map = s.sources + (n to url)
            store.settings =
                if (switch) s.copy(sources = map, playlistUrl = url, currentSource = n)
                else s.copy(sources = map)
        }
        return newFixedLengthResponse(Response.Status.OK, MIME_HTML, resultPage("已添加：${html(name.ifBlank { "未命名" })}", html(url)))
    }

    private fun handlePush(session: IHTTPSession): Response {
        val content = readForm(session)["content"].orEmpty()
        if (content.isBlank() || content.length > MAX_BYTES) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "empty or too large")
        }
        store.settings = store.settings.copy(playlistUrl = content.trim())
        return newFixedLengthResponse(Response.Status.OK, MIME_HTML, resultPage("已推送播放列表", ""))
    }

    private fun handleExport(): Response {
        val settings = store.settings
        // 只导出当前播放列表地址；以前包了一个 Playlist 数据类，它没有别的用处，已经删掉
        val body = json.encodeToString(
            mapOf("name" to "export", "source" to settings.playlistUrl)
        )
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    /** 下载完整备份（整个 SharedPreferences），让浏览器存成文件。 */
    private fun handleBackup(): Response {
        val body = store.exportBackup()
        val response = newFixedLengthResponse(Response.Status.OK, "application/json", body)
        response.addHeader(
            "Content-Disposition",
            "attachment; filename=mars-tv-backup.json"
        )
        return response
    }

    /** 从网页上传备份文本恢复。content 是备份 JSON 全文。 */
    private fun handleRestore(session: IHTTPSession): Response {
        val content = readForm(session)["content"].orEmpty()
        if (content.isBlank() || content.length > MAX_BYTES) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "备份内容为空或过大")
        }
        return runCatching { store.importBackup(content) }
            .fold(
                onSuccess = { count ->
                    newFixedLengthResponse(
                        Response.Status.OK, MIME_HTML,
                        resultPage("已恢复 $count 项配置", "回到电视查看，设置已更新")
                    )
                },
                onFailure = { e ->
                    newFixedLengthResponse(
                        Response.Status.BAD_REQUEST, MIME_HTML,
                        resultPage("恢复失败", html(e.message ?: "备份格式不正确"))
                    )
                }
            )
    }

    /** 恢复页：粘贴备份 JSON 或选文件读入 textarea。 */
    private fun restorePage(): String {
        val token = html(store.settings.pairingToken)
        return """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>恢复配置</title>
<style>
body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei";max-width:680px;margin:24px auto;padding:0 16px;color:#222}
h2{margin:24px 0 8px;font-size:18px}
textarea{width:100%;height:220px;box-sizing:border-box;padding:8px;font-size:13px}
button{padding:9px 22px;font-size:15px;border:0;border-radius:6px;background:#2b7de9;color:#fff}
.hint{color:#888;font-size:12px}
</style>
<h2>恢复配置</h2>
<p class="hint">把之前下载的备份文件内容粘贴进来，或选文件自动读入。恢复会覆盖当前全部设置。</p>
<input type="file" id="f" accept=".json,application/json">
<form method="post" action="/restore?k=$token">
<textarea name="content" id="c" placeholder="在这里粘贴备份 JSON…"></textarea><br><br>
<button type="submit">恢复配置</button>
</form>
<script>
document.getElementById('f').addEventListener('change',function(e){{
  var file=e.target.files[0]; if(!file)return;
  var r=new FileReader();
  r.onload=function(){{document.getElementById('c').value=r.result;}};
  r.readAsText(file,'utf-8');
}});
</script>
</html>""".trimIndent()
    }

    /** HTML 转义：源名称/地址来自网络，直接拼进页面会形成 XSS。 */
    private fun html(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    private fun page(): String {
        val s = store.settings
        val token = html(s.pairingToken)
        val sources = s.sources.entries.joinToString("") { (n, u) ->
            "<li><b>${html(n)}</b>　${html(u)}</li>"
        }
        val epgs = s.epgSources.entries.joinToString("") { (n, u) ->
            "<li><b>${html(n)}</b>　${html(u)}</li>"
        }
        return """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MARS TV 配对</title>
<style>
body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei";max-width:680px;margin:24px auto;padding:0 16px;color:#222}
h2{margin:28px 0 8px;font-size:18px}
input[type=text]{width:100%;padding:8px;margin:4px 0 10px;box-sizing:border-box;font-size:15px}
textarea{width:100%;height:110px;box-sizing:border-box;padding:8px;font-size:14px}
button{padding:9px 22px;font-size:15px;border:0;border-radius:6px;background:#2b7de9;color:#fff}
label{font-size:14px;color:#555}
ul{padding-left:18px;color:#555;font-size:13px;word-break:break-all}
.hint{color:#888;font-size:12px}
</style>
<h2>添加直播源</h2>
<form method="post" action="/add?k=$token">
<input type="hidden" name="type" value="playlist">
<input type="text" name="name" placeholder="名称（可留空）">
<input type="text" name="url" placeholder="http://... 或 file:///sdcard/..." required>
<label><input type="checkbox" name="switch" checked> 立即切换到这个源</label><br><br>
<button type="submit">添加直播源</button>
</form>
${if (sources.isBlank()) "" else "<h2>已保存的直播源</h2><ul>$sources</ul>"}

<h2>添加节目单</h2>
<form method="post" action="/add?k=$token">
<input type="hidden" name="type" value="epg">
<input type="text" name="name" placeholder="名称（可留空）">
<input type="text" name="url" placeholder="http://.../epg.xml 或 epg.gz" required>
<label><input type="checkbox" name="switch" checked> 立即使用这个节目单</label><br><br>
<button type="submit">添加节目单</button>
</form>
${if (epgs.isBlank()) "" else "<h2>已保存的节目单</h2><ul>$epgs</ul>"}

<h2>直接推送播放列表文本</h2>
<p class="hint">把整份 m3u 内容粘贴进来，会直接作为当前播放列表地址。</p>
<form method="post" action="/push?k=$token">
<textarea name="content" placeholder="#EXTM3U&#10;#EXTINF:-1,频道名&#10;rtp://..."></textarea><br><br>
<button type="submit">推送到电视</button>
</form>

<h2>备份与恢复</h2>
<p><a href="/backup?k=$token">下载完整备份</a>　<span class="hint">直播源/收藏/历史/请求头全都在里面</span></p>
<p><a href="/restore?k=$token">从备份恢复</a>　<span class="hint">粘贴或选择之前下载的备份文件</span></p>
<p class="hint">也可以只<a href="/export?k=$token">导出当前播放列表地址</a></p>
<p class="hint">当前播放列表地址：${html(s.playlistUrl)}</p>
</html>""".trimIndent()
    }

    private fun resultPage(title: String, url: String): String = """<!doctype html>
<html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>已提交</title>
<style>body{font-family:system-ui;max-width:640px;margin:40px auto;padding:0 16px;text-align:center}
a{display:inline-block;margin-top:18px;color:#2b7de9}</style>
<h2>$title</h2>
<p style="color:#666;word-break:break-all">$url</p>
<p>可以回到电视查看，盒子上会自动添加。</p>
<a href="javascript:history.back()">返回</a>
</html>""".trimIndent()

    fun localIp(): String = runCatching {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ip = wifi?.connectionInfo?.ipAddress ?: 0
        "%d.%d.%d.%d".format(
            ip and 0xff, (ip shr 8) and 0xff, (ip shr 16) and 0xff, (ip shr 24) and 0xff
        )
    }.getOrDefault("127.0.0.1")

    companion object {
        private const val MAX_BYTES = 8 * 1024 * 1024
    }
}
