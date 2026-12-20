package com.venera.compose.sync

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.venera.compose.data.db.asMap
import com.venera.compose.data.db.jsonArray
import com.venera.compose.data.db.jsonObject
import com.venera.compose.data.db.objectAt
import com.venera.compose.data.db.optTextValue
import com.venera.compose.data.db.parseJsonArray
import com.venera.compose.data.db.parseJsonObject
import com.venera.compose.source.InstalledSourceMeta

/**
 * 备份里「整机状态」那三栏的纯编解码：偏好设置、全局 Cookie 罐、漫画源脚本。
 *
 * 这三栏跟历史/收藏那九栏不同，不是用户攒下的内容，而是**运行环境的快照**：
 * - 偏好设置：主 `venera_preferences` 键值表；
 * - 全局 Cookie：OkHttp 那只按 domain 分桶的持久化罐；
 * - 源脚本：`filesDir/comic_source` 目录下 `.js` 的正文与已安装元数据。
 *
 * 设计口径：
 * 1. **可选 member**：没勾选导出 ⇒ 归档里根本没有这个 member；导入侧据此区分
 *    「这次没带」与「带了但是空的」，与 `source_accounts.json` 同一套判据。
 * 2. **解析全在动库之前**：任何一栏格式坏掉都在 `importBackup` 写入任何存储之前抛。
 * 3. **文件名/域名必须干净**：归档是会被下载到别处、被别的东西读到的文件，
 *    不能让里面的 `fileName` 把脚本写到 `comic_source` 目录之外。
 *
 * 本文件零 Android 依赖，编解码能被 `:app:test` 真用例钉住。
 */
/** 三栏整机状态的导出开关。默认全关：凭据和脚本不该默认进一份会被分享的归档。 */
data class BackupExtraOptions(
    val includePreferences: Boolean = false,
    val includeCookies: Boolean = false,
    val includeSourceScripts: Boolean = false,
)

object SyncExtrasBackup {

    const val PREFERENCES_MEMBER = "preferences.json"
    const val COOKIES_MEMBER = "cookies.json"
    const val SOURCE_SCRIPTS_MEMBER = "source_scripts.json"

    /** Cookie 罐里这枚是迁移标记，不是 cookie，不进包也不还原。 */
    const val COOKIE_MIGRATION_FLAG = "cookie_domain_migration_v1"

    private const val TYPE_STRING = "string"
    private const val TYPE_BOOLEAN = "boolean"
    private const val TYPE_INT = "int"
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"
    private const val TYPE_STRING_SET = "string_set"

    // ------------------------------------------------------------------ 偏好设置

    /** 主偏好表 → JSON 数组。类型标签是显式写的，不靠「值长什么样」猜。 */
    fun encodePreferences(values: Map<String, Any>): String {
        val rows = values.entries.sortedBy { it.key }.map { (key, value) ->
            val (type, payload) = when (value) {
                is String -> TYPE_STRING to value
                is Boolean -> TYPE_BOOLEAN to value
                is Int -> TYPE_INT to value
                is Long -> TYPE_LONG to value
                is Float -> TYPE_FLOAT to value
                is Set<*> -> TYPE_STRING_SET to value.map { item ->
                    require(item is String) { "偏好键 $key 的集合元素不是字符串" }
                    item
                }
                else -> throw IllegalArgumentException(
                    "偏好键 $key 的值类型不支持进备份：${value.javaClass.name}",
                )
            }
            mapOf("key" to key, "type" to type, "value" to payload)
        }
        return jsonArray(rows).toString()
    }

    /**
     * @return member 不存在 ⇒ null；存在但内容坏 ⇒ 抛。空数组 ⇒ 空表（合法）。
     */
    fun decodePreferences(text: String?): Map<String, Any>? {
        if (text == null) return null
        val array = parseJsonArray(text)
        val out = LinkedHashMap<String, Any>()
        for (i in 0 until array.size()) {
            val row = array.objectAt(i)
            val key = row.optTextValue("key")
            require(key.isNotBlank()) { "偏好表第 $i 行没有 key" }
            require(key !in out) { "偏好表里 key 重复：$key" }
            val type = row.optTextValue("type")
            val element = row["value"] ?: throw IllegalArgumentException("偏好键 $key 缺 value")
            out[key] = when (type) {
                TYPE_STRING -> element.asPrimitive(key).asString
                TYPE_BOOLEAN -> element.asPrimitive(key).asBoolean
                TYPE_INT -> element.asPrimitive(key).asString.toIntOrNull()
                    ?: throw IllegalArgumentException("偏好键 $key 不是整数")
                TYPE_LONG -> element.asPrimitive(key).asString.toLongOrNull()
                    ?: throw IllegalArgumentException("偏好键 $key 不是长整数")
                TYPE_FLOAT -> element.asPrimitive(key).asString.toFloatOrNull()
                    ?: throw IllegalArgumentException("偏好键 $key 不是小数")
                TYPE_STRING_SET -> {
                    val elements = element as? JsonArray
                        ?: throw IllegalArgumentException("偏好键 $key 不是字符串集合")
                    elements.map { item ->
                        (item as? JsonPrimitive)?.asString
                            ?: throw IllegalArgumentException("偏好键 $key 的集合元素不是字符串")
                    }.toSet()
                }
                else -> throw IllegalArgumentException("偏好键 $key 的类型标签不认识：$type")
            }
        }
        return out
    }

    // ------------------------------------------------------------------ 全局 Cookie

    /** Cookie 罐 → JSON 数组。value 就是 SharedPreferences 里那一整串 JSON，不再解一层。 */
    fun encodeCookies(values: Map<String, Any>): String {
        val rows = values
            .filterKeys { it != COOKIE_MIGRATION_FLAG }
            .entries
            .sortedBy { it.key }
            .map { (host, raw) ->
                require(isValidCookieHost(host)) { "Cookie 桶名不合法：$host" }
                mapOf("host" to host, "json" to raw.toString())
            }
        return jsonArray(rows).toString()
    }

    /** @return member 不存在 ⇒ null；存在但内容坏 ⇒ 抛。 */
    fun decodeCookies(text: String?): Map<String, String>? {
        if (text == null) return null
        val array = parseJsonArray(text)
        val out = LinkedHashMap<String, String>()
        for (i in 0 until array.size()) {
            val row = array.objectAt(i)
            val host = row.optTextValue("host")
            require(isValidCookieHost(host)) { "Cookie 桶名不合法：$host" }
            require(host !in out) { "Cookie 桶重复：$host" }
            val json = row.optTextValue("json")
            require(json.isNotBlank()) { "Cookie 桶 $host 的内容是空的" }
            out[host] = json
        }
        return out
    }

    // ------------------------------------------------------------------ 源脚本

    data class ScriptFile(val fileName: String, val content: String)

    data class SourceScriptRestore(
        val metas: List<InstalledSourceMeta>,
        val files: List<ScriptFile>,
    )

    /** 脚本正文 + 已安装元数据。文件名是身份标识，不能带任何路径段。 */
    fun encodeSourceScripts(
        files: List<Pair<String, String>>,
        metas: List<InstalledSourceMeta>,
    ): String {
        val fileRows = files.map { (fileName, content) ->
            require(isValidScriptFileName(fileName)) { "源脚本文件名不合法：$fileName" }
            mapOf("fileName" to fileName, "content" to content)
        }
        val metaRows = metas.map { meta ->
            require(isValidScriptFileName(meta.fileName)) { "源元数据文件名不合法：${meta.fileName}" }
            mapOf(
                "fileName" to meta.fileName,
                "key" to meta.key,
                "name" to meta.name,
                "version" to meta.version,
                "enabled" to meta.enabled,
                "pinned" to meta.pinned,
            )
        }
        return jsonObject(
            listOf(
                "meta" to metaRows,
                "files" to fileRows,
            ),
        ).toString()
    }

    /** @return member 不存在 ⇒ null；存在但内容坏 ⇒ 抛。 */
    fun decodeSourceScripts(text: String?): SourceScriptRestore? {
        if (text == null) return null
        val root = parseJsonObject(text)
        val files = mutableListOf<ScriptFile>()
        root.optArray("files").forEachIndexed { i, element ->
            val row = element as? JsonObject
                ?: throw IllegalArgumentException("源脚本第 $i 项不是对象")
            val fileName = row.optTextValue("fileName")
            require(isValidScriptFileName(fileName)) { "源脚本文件名不合法：$fileName" }
            files += ScriptFile(fileName, row.optTextValue("content"))
        }
        val metas = mutableListOf<InstalledSourceMeta>()
        root.optArray("meta").forEachIndexed { i, element ->
            val row = element as? JsonObject
                ?: throw IllegalArgumentException("源元数据第 $i 项不是对象")
            val fileName = row.optTextValue("fileName")
            require(isValidScriptFileName(fileName)) { "源元数据文件名不合法：$fileName" }
            metas += InstalledSourceMeta(
                fileName = fileName,
                key = row.optTextValue("key"),
                name = row.optTextValue("name"),
                version = row.optTextValue("version"),
                enabled = row.optBoolean("enabled", true),
                pinned = row.optBoolean("pinned", false),
            )
        }
        return SourceScriptRestore(metas, files)
    }

    // ------------------------------------------------------------------ 校验

    /** 只接受 `xxx.js` 这种裸文件名；`..`、分隔符、控制字符一律拒。 */
    fun isValidScriptFileName(name: String): Boolean {
        if (name.isBlank() || name.length > 200) return false
        if (!name.endsWith(".js", ignoreCase = true)) return false
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
        return name.none { it.isISOControl() || it.isWhitespace() }
    }

    /** 只接受域名/桶名形状：允许前置点，但不许路径段、空白与 `..`。 */
    fun isValidCookieHost(host: String): Boolean {
        if (host.isBlank() || host.length > 255) return false
        if (host.contains('/') || host.contains('\\') || host.contains("..")) return false
        return host.none { it.isISOControl() || it.isWhitespace() }
    }

    private fun JsonObject.optArray(key: String): JsonArray =
        this[key] as? JsonArray ?: JsonArray()

    private fun JsonObject.optBoolean(key: String, fallback: Boolean): Boolean =
        (this[key] as? JsonPrimitive)?.asBoolean ?: fallback

    private fun com.google.gson.JsonElement.asPrimitive(key: String): JsonPrimitive =
        this as? JsonPrimitive
            ?: throw IllegalArgumentException("偏好键 $key 的值不是标量")
}
