package com.piezmaker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一个 AI 接口配置（OpenAI 兼容的 /chat/completions）。
 * [official] = DeepSeek 官方内置项：不能被删除，左滑删除等于"清空内容"。
 */
data class AiEndpoint(
    var name: String,
    var apiUrl: String,
    var apiKey: String,
    var model: String,
    val official: Boolean = false,
    /** 自定义人设（系统提示词）；空 = 用应用内置人设。长按接口列表里的一项可以改 */
    var persona: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("url", apiUrl)
        put("key", apiKey)
        put("model", model)
        put("official", official)
        put("persona", persona)
    }

    /**
     * 能不能直接拿来请求：地址、Key、模型都得有。
     * ★ 地址走 [AiClient.normalizeUrl]：只填 `api.deepseek.com` 或 `…/v1` 也算可用
     *   （以前这里只认 `http` 开头，只写域名的用户会一直看到「接口未配置完整」）。
     */
    val usable: Boolean
        get() = AiClient.normalizeUrl(apiUrl).startsWith("http") &&
            apiKey.isNotBlank() && model.isNotBlank()

    companion object {
        fun fromJson(o: JSONObject) = AiEndpoint(
            o.optString("name", "自定义"),
            o.optString("url", ""),
            o.optString("key", ""),
            o.optString("model", ""),
            o.optBoolean("official", false),
            o.optString("persona", "")
        )
    }
}

/**
 * AI 接口配置存储（SharedPreferences "frphi_ai"，JSON 数组 + 当前选用下标）。
 *
 * 默认列表：DeepSeek 官方 + 自定义1。点「+」创建自定义2、自定义3……
 * 官方项左滑 = 清空内容；自定义项左滑 = 真删除。
 */
object AiStore {
    const val PREF = "frphi_ai"
    private const val K_LIST = "list"
    private const val K_ACTIVE = "active"

    const val OFFICIAL_URL = "https://api.deepseek.com/v1/chat/completions"
    const val OFFICIAL_MODEL = "deepseek-chat"

    fun defaults(): MutableList<AiEndpoint> = mutableListOf(
        AiEndpoint("DeepSeek 官方", OFFICIAL_URL, "", OFFICIAL_MODEL, true),
        AiEndpoint("自定义1", "", "", "", false)
    )

    fun load(ctx: Context): MutableList<AiEndpoint> {
        val p = ctx.getSharedPreferences(PREF, 0)
        val raw = p.getString(K_LIST, null)
        if (raw.isNullOrBlank()) return defaults()
        val list = try {
            val arr = JSONArray(raw)
            val out = mutableListOf<AiEndpoint>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(AiEndpoint.fromJson(o))
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
        if (list.isEmpty()) return defaults()
        // 官方项必须存在（老版本被删过的话补回来）
        if (list.none { it.official }) list.add(0, defaults()[0])
        return list
    }

    fun save(ctx: Context, list: List<AiEndpoint>, active: Int) {
        val arr = JSONArray()
        for (e in list) arr.put(e.toJson())
        ctx.getSharedPreferences(PREF, 0).edit()
            .putString(K_LIST, arr.toString())
            .putInt(K_ACTIVE, active.coerceIn(0, maxOf(0, list.size - 1)))
            .apply()
    }

    fun activeIndex(ctx: Context, list: List<AiEndpoint>): Int =
        ctx.getSharedPreferences(PREF, 0).getInt(K_ACTIVE, 0).coerceIn(0, maxOf(0, list.size - 1))

    fun active(ctx: Context): AiEndpoint? {
        val list = load(ctx)
        return list.getOrNull(activeIndex(ctx, list))
    }

    fun setActive(ctx: Context, list: List<AiEndpoint>, index: Int) = save(ctx, list, index)

    /** 下一个自定义接口的名字：自定义N（N = 现有自定义编号最大值 + 1） */
    fun nextCustomName(list: List<AiEndpoint>): String {
        var max = 0
        for (e in list) {
            if (e.official) continue
            val m = Regex("自定义\\s*(\\d+)").find(e.name) ?: continue
            max = maxOf(max, m.groupValues[1].toIntOrNull() ?: 0)
        }
        return "自定义" + (max + 1)
    }
}

/**
 * AI 聊天记录持久化（SharedPreferences "frphi_ai_chat"）。
 * 只存「我 / AI」两列纯文本；不限制对话次数（上下文靠 [AiMemory] 在满了时压缩）。
 */
object AiChatStore {
    private const val PREF = "frphi_ai_chat"
    private const val K_MSG = "msgs"

    fun load(ctx: Context): MutableList<Pair<Boolean, String>> {
        val out = mutableListOf<Pair<Boolean, String>>()
        val raw = ctx.getSharedPreferences(PREF, 0).getString(K_MSG, null) ?: return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("t", "")
                if (t.isNotEmpty()) out.add(o.optBoolean("me", false) to t)
            }
        } catch (_: Exception) {}
        return out
    }

    fun save(ctx: Context, msgs: List<Pair<Boolean, String>>) {
        val arr = JSONArray()
        for ((me, t) in msgs) {
            arr.put(JSONObject().put("me", me).put("t", t))
        }
        ctx.getSharedPreferences(PREF, 0).edit().putString(K_MSG, arr.toString()).apply()
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, 0).edit().remove(K_MSG).apply()
    }
}

/**
 * AI 的本地长期记忆（`files/memory.md`）。
 *
 * 正常情况下上下文原样全发；只有 API 返回「上下文超长」时才把较早的对话压缩进这里，
 * 之后请求只发「记忆 + 最近若干条」，从而继续无限对话。
 * 点「清空」会同时删掉这个文件和压缩进度。
 */
object AiMemory {
    private const val PREF = "frphi_ai_memory"
    private const val K_COMPRESSED = "compressed"
    private const val FILE_NAME = "memory.md"

    private val generation = java.util.concurrent.atomic.AtomicInteger(0)

    fun load(ctx: Context): String = try {
        val f = File(ctx.filesDir, FILE_NAME)
        if (!f.exists()) "" else f.readText().trim()
    } catch (_: Exception) {
        ""
    }

    fun save(ctx: Context, text: String) {
        try {
            val target = File(ctx.filesDir, FILE_NAME)
            val tmp = File(ctx.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(text.trim())
            if (!tmp.renameTo(target)) target.writeText(text.trim())
        } catch (_: Exception) {}
    }

    /** 已经压进记忆的聊天条数（从聊天记录开头算起）；记忆为空时视为 0 */
    fun compressedCount(ctx: Context): Int {
        if (load(ctx).isBlank()) return 0
        return ctx.getSharedPreferences(PREF, 0).getInt(K_COMPRESSED, 0).coerceAtLeast(0)
    }

    fun setCompressedCount(ctx: Context, count: Int) {
        ctx.getSharedPreferences(PREF, 0).edit().putInt(K_COMPRESSED, count.coerceAtLeast(0)).apply()
    }

    /** 清空按钮：记忆文件和压缩进度一起清掉 */
    fun clear(ctx: Context) {
        generation.incrementAndGet()
        try { File(ctx.filesDir, FILE_NAME).delete() } catch (_: Exception) {}
        ctx.getSharedPreferences(PREF, 0).edit().clear().apply()
    }

    fun generation(): Int = generation.get()
}

/**
 * 上下文超长时的压缩器：把较早的聊天分块合并进 [AiMemory] 的 memory.md。
 * 只在 API 真的报「上下文过长」时调用，不主动截断正常对话。
 */
object AiHistoryCompressor {
    /** 压缩后保留最近这么多条不压，保证最近上下文原样可见 */
    const val KEEP_RECENT = 10
    private const val CHUNK = 12

    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 判断异常是不是「上下文超过模型上限」 */
    fun isContextOverflow(e: Throwable): Boolean {
        if (e is AiClient.ApiError && e.httpCode == 413) return true
        val m = (e.message ?: "").lowercase()
        return m.contains("context length") || m.contains("context_length") ||
            m.contains("maximum context") || m.contains("context window") ||
            m.contains("too many tokens") || m.contains("maximum number of tokens") ||
            m.contains("prompt is too long") || m.contains("input is too long") ||
            m.contains("reduce the length") || m.contains("request too large") ||
            m.contains("exceeds the maximum") || m.contains("token limit") ||
            m.contains("上下文长度") || m.contains("超过最大") || m.contains("token 上限")
    }

    /**
     * 把 [history] 的 [from, to) 压进记忆；成功返回 true。
     * 失败时保留原记忆，调用方把原始异常抛给用户。
     */
    fun compress(
        ctx: Context,
        ep: AiEndpoint,
        history: List<Pair<Boolean, String>>,
        from: Int,
        to: Int,
        cancel: AiClient.Cancel = AiClient.Cancel()
    ): Boolean {
        val start = from.coerceIn(0, history.size)
        val end = to.coerceIn(start, history.size)
        if (end <= start || !ep.usable) return false
        if (!busy.compareAndSet(false, true)) return false
        val myGen = AiMemory.generation()
        try {
            var mem = AiMemory.load(ctx)
            var i = start
            while (i < end) {
                if (cancel.cancelled || myGen != AiMemory.generation()) return false
                // 单块同时限制条数和字符数，避免某几条超长消息又把摘要请求撑爆
                var next = i
                var chars = 0
                while (next < end && next - i < CHUNK && (next == i || chars < 6000)) {
                    chars += history[next].second.length
                    next++
                }
                val chunk = history.subList(i, next)
                val msgs = listOf(
                    "system" to "你是 FRPHI 的记忆整理器。把【已有记忆】和【对话片段】合并成一份长期记忆：" +
                        "保留用户偏好、项目/谱面设定、已经做过的决定、尚未完成的事；删掉寒暄和重复内容。" +
                        "用 Markdown 小标题和短条目，不超过 1200 字。只输出记忆正文，不要解释。",
                    "user" to "【已有记忆】\n" + mem.ifBlank { "（空）" } +
                        "\n\n【对话片段】\n" + format(chunk) +
                        "\n\n请输出合并后的长期记忆。"
                )
                val out = AiClient.chat(
                    ep, msgs, cancel,
                    maxTokens = 1300, temperature = 0.3
                ).trim()
                if (out.isBlank()) return false
                mem = out
                i = next
            }
            if (myGen != AiMemory.generation()) return false
            AiMemory.save(ctx, mem)
            AiMemory.setCompressedCount(ctx, end)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            busy.set(false)
        }
    }

    private fun format(msgs: List<Pair<Boolean, String>>): String {
        val sb = StringBuilder()
        for ((me, t) in msgs) {
            val s = t.trim()
            if (s.isEmpty()) continue
            sb.append(if (me) "用户：" else "AI：").append(s).append('\n')
        }
        return sb.toString()
    }
}
