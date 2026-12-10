package com.noteatoranges.skipad.db

import android.content.Context
import android.content.res.Configuration
import android.graphics.RectF
import com.noteatoranges.skipad.core.EngineTrace
import com.noteatoranges.skipad.core.SkipRule
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import androidx.core.content.edit

/**
 * 用户自建跳过规则（GKD 式）：App + 可选页面 + 匹配条件，JSON 落盘 filesDir/rules.json。
 * kind=node（按控件 viewId/文本匹配后动作）| point（按坐标或相对某控件偏移动作）。
 * version 单调递增，服务据此感知规则变化重建扫描器。
 *
 * 0.10.0 起规则按包名和页面隔离（此前 node 规则不看 app 字段，一条淘宝规则会在所有
 * App 里生效），并补齐冷却/次数上限/动作类型/相对坐标四组参数。
 */
data class SkipAppRule(
    val id: String,
    val app: String,
    val appLabel: String,
    val kind: String,
    val viewId: String? = null,
    val textContains: String? = null,
    val xRatio: Float? = null,
    val yRatio: Float? = null,
    val delayMs: Long = 900L,
    val enabled: Boolean = true,
    val createdAt: Long,
    /** 限定页面（Activity 类名，允许只写后缀）；null = 该 App 全部页面 */
    val activity: String? = null,
    /** 命中后的动作：click / back / none */
    val action: String = SkipRule.ACTION_CLICK,
    /** 同一条规则两次动作的最小间隔，0 = 不限 */
    val cooldownMs: Long = 1000L,
    /** 同一页面内累计动作次数上限，0 = 不限 */
    val maxCount: Int = 0,
    /** 相对坐标：锚点控件 id；命中后以锚点矩形为基准计算落点 */
    val anchorVid: String? = null,
    /** 相对坐标：锚点文字（无 id 时用） */
    val anchorText: String? = null,
    /** 相对锚点中心的水平偏移（dp） */
    val dxDp: Int? = null,
    /** 相对锚点底边的垂直偏移（dp） */
    val dyDp: Int? = null,
    /** 结构路径锚点（如 "0/3/1"）：纯图标按钮没有 vid/文字时的定位手段 */
    val nodePath: String? = null,
    /** 路径锚点所属窗口 id（抓取时记录，对不上就让路） */
    val nodeWinId: Int = 0,
    /** 路径锚点记录时的控件类名：回放时类名不符就不点（防页面变动后路径指向别的控件） */
    val nodeCls: String? = null,
    /**
     * 点选时锁定的父容器类名（短名，如 `FrameLayout`）。
     *
     * 只在用户选了「锁父容器」时才有值。用途是解决单看节点分不出归属的问题：
     * 同一个「关闭」文案、甚至同一个含 close 的资源 id，可能既是淘宝 3D 试穿的业务控件，
     * 又是广告 SDK 的开屏退出按钮（design.md 第 13 条）。加上父容器就能分开。
     *
     * 代价是 App 改版换了容器类名会失配（表现为漏跳，不会乱点），
     * 所以默认不加，由用户在确认框里按需勾选。
     */
    val parentCls: String? = null,
    /** 路径锚点记录时的大致尺寸（dp）：偏差超 40% 视为已不是同一个控件 */
    val nodeWDp: Int? = null,
    val nodeHDp: Int? = null,
    /** 屏幕中心偏移（dp）：自由取点的存储方式，换分辨率不偏 */
    val dpX: Float? = null,
    val dpY: Float? = null,
    /**
     * 用户点选时那个控件在屏幕上的位置（四边比例 0..1）。
     *
     * 文字匹配的规则只在这个位置附近才动手：同一个词在页面别处出现时点不动，
     * 而在屏幕中央的真按钮却能点（它取代了「正中一律算正文」的粗闸）。
     */
    val zoneL: Float? = null,
    val zoneT: Float? = null,
    val zoneR: Float? = null,
    val zoneB: Float? = null,
    /**
     * 记录 zone 时屏幕是不是横的。
     *
     * zone 是「四边占屏比例」，比例只在同一方向上可比：竖屏时按钮在右上角
     * （宽 85%–98%、高 40%–53%），转成横屏后同一物理位置换算出来是
     * 宽 39%–46%、高 87%–98%，用竖屏的比例去校验必然失配 —— 规则看起来「已启用」，
     * 实际一次都不会命中。存下方向，回放时方向不一致就不拿它当证据，退回
     * 「只按文字/控件匹配」的旧行为，宁可少一层约束，也不要拿错的约束误杀。
     */
    val zoneLand: Boolean? = null,
    /**
     * 记账三件套：最近命中时间、累计次数、命中时的节点证据。
     *
     * 加这三个字段，是因为规则库最大的问题不是「写得不全」而是「不知道哪条已经死了」——
     * 一条规则可以安静地失效半年，界面上它和刚建的那条长得一模一样。
     * 有 lastHitAt 之后，列表能直接显示「已 92 天未命中」，判死权仍然留给人。
     *
     * lastEvidence 记的是命中节点当时的形态（类名 + 尺寸 + 原文），
     * 用来区分「点对了关闭钮」和「点到了一段含关键字的正文」。
     */
    val lastHitAt: Long = 0L,
    val hitCount: Int = 0,
    val lastEvidence: String? = null,
) {
    val hasAnchor: Boolean get() = !anchorVid.isNullOrBlank() || !anchorText.isNullOrBlank()
    val hasPath: Boolean get() = !nodePath.isNullOrBlank()

    /** 位置区间（四边齐了才算） */
    val zone: RectF?
        get() = if (zoneL != null && zoneT != null && zoneR != null && zoneB != null) {
            RectF(zoneL, zoneT, zoneR, zoneB)
        } else null

    /** 动作的中文名，UI 与日志共用 */
    val actionLabel: String
        get() = when (action) {
            SkipRule.ACTION_BACK -> "按返回键"
            SkipRule.ACTION_NONE -> "只看不动"
            else -> "点一下"
        }
}

object RuleStore {

    private const val FILE = "rules.json"

    private fun file(context: Context): File = File(context.filesDir, FILE)

    /**
     * 解析单条规则。返回 null 表示该条目残缺到无法归类。
     *
     * 为什么不用 getString 硬取：以前只要有一条缺 id/app/kind，就会抛异常被外层
     * catch 吞掉，整份文件读成空列表 —— 界面上看起来「规则全没了」，此后用户随手点
     * 一下开关（setEnabled 会 write(read().filter{})）就把空列表写回磁盘，原数据真丢。
     * 现在逐条兜：缺 app 或 kind 的丢（不知道该作用于哪个 App，留着反而会变成全局规则），
     * 缺 id 的现场补一个由位置+创建时间构成的稳定 id（同一份文件反复读结果一致）。
     */
    private fun parseOne(j: JSONObject, fallbackId: String): SkipAppRule? {
        val app = j.optString("app").takeIf { it.isNotBlank() } ?: return null
        val kind = j.optString("kind").takeIf { it.isNotBlank() } ?: return null
        return SkipAppRule(
            id = j.optString("id").takeIf { it.isNotBlank() } ?: fallbackId,
            app = app,
            appLabel = j.optString("appLabel").takeIf { it.isNotBlank() } ?: app,
            kind = kind,
            viewId = j.optString("viewId").takeIf { it.isNotEmpty() },
            textContains = j.optString("textContains").takeIf { it.isNotEmpty() },
            xRatio = if (j.has("xRatio")) j.optDouble("xRatio").toFloat() else null,
            yRatio = if (j.has("yRatio")) j.optDouble("yRatio").toFloat() else null,
            delayMs = j.optLong("delayMs", 900L),
            enabled = j.optBoolean("enabled", true),
            createdAt = j.optLong("createdAt", 0L),
            activity = j.optString("activity").takeIf { it.isNotEmpty() },
            action = j.optString("action").takeIf { it.isNotEmpty() } ?: SkipRule.ACTION_CLICK,
            cooldownMs = j.optLong("cooldownMs", 1000L),
            maxCount = j.optInt("maxCount", 0),
            anchorVid = j.optString("anchorVid").takeIf { it.isNotEmpty() },
            anchorText = j.optString("anchorText").takeIf { it.isNotEmpty() },
            dxDp = if (j.has("dxDp")) j.optInt("dxDp") else null,
            dyDp = if (j.has("dyDp")) j.optInt("dyDp") else null,
            nodePath = j.optString("nodePath").takeIf { it.isNotEmpty() },
            nodeWinId = j.optInt("nodeWinId", 0),
            nodeCls = j.optString("nodeCls").takeIf { it.isNotEmpty() },
            parentCls = j.optString("parentCls").takeIf { it.isNotEmpty() },
            nodeWDp = if (j.has("nodeWDp")) j.optInt("nodeWDp") else null,
            nodeHDp = if (j.has("nodeHDp")) j.optInt("nodeHDp") else null,
            dpX = if (j.has("dpX")) j.optDouble("dpX").toFloat() else null,
            dpY = if (j.has("dpY")) j.optDouble("dpY").toFloat() else null,
            zoneL = if (j.has("zoneL")) j.optDouble("zoneL").toFloat() else null,
            zoneT = if (j.has("zoneT")) j.optDouble("zoneT").toFloat() else null,
            zoneR = if (j.has("zoneR")) j.optDouble("zoneR").toFloat() else null,
            zoneB = if (j.has("zoneB")) j.optDouble("zoneB").toFloat() else null,
            // 旧规则没有这个字段：当作「不知道方向」，回放时按不校验处理（见 zoneFor）
            zoneLand = if (j.has("zoneLand")) j.optBoolean("zoneLand") else null,
            lastHitAt = j.optLong("lastHitAt", 0L),
            hitCount = j.optInt("hitCount", 0),
            lastEvidence = j.optString("lastEvidence").takeIf { it.isNotEmpty() },
        )
    }

    /** 逐条解析整份数组，坏条目跳过并计数，绝不因一条坏全盘归零 */
    private fun parseAll(arr: JSONArray): Pair<MutableList<SkipAppRule>, Int> {
        val out = ArrayList<SkipAppRule>(arr.length())
        var skipped = 0
        for (i in 0 until arr.length()) {
            val j = runCatching { arr.getJSONObject(i) }.getOrNull()
            if (j == null) { skipped++; continue }
            val rule = parseOne(j, "legacy-$i-${j.optLong("createdAt", 0L)}")
            if (rule == null) skipped++ else out.add(rule)
        }
        return out to skipped
    }

    /**
     * 内存缓存：版本号 + 解析结果。
     *
     * 规则查询在无障碍回调里是热路径（每个事件都要取一次路径规则、页面规则），
     * 而 read() 是「读盘 + 解析 JSON」。信息流滑动时事件一秒十几个，每次都来一遍
     * 就是在主线程上反复卡顿。每次 write 都会让 version 自增，所以缓存失效是精确的。
     */
    @Volatile
    private var cache: List<SkipAppRule> = emptyList()

    @Volatile
    private var cacheVer: Int = -1

    private fun read(context: Context): MutableList<SkipAppRule> {
        val v = version(context)
        if (v == cacheVer) return cache.toMutableList()
        val f = file(context)
        val parsed: MutableList<SkipAppRule> = if (!f.exists()) {
            mutableListOf()
        } else try {
            val text = f.readText().trim()
            if (text.isEmpty()) mutableListOf() else parseAll(JSONArray(text)).first
        } catch (e: Exception) {
            // 整份不是合法 JSON 数组：只能当作没有，但不再连带其它逻辑出错
            mutableListOf()
        }
        cache = parsed
        cacheVer = v
        return parsed.toMutableList()
    }

    /**
     * 整份规则落盘。
     *
     * **必须加锁**：调用方来自两个线程——界面（主线程，切开关/换动作/删规则）与服务侧记账
     * （`flushHits`），备份恢复还会从 Io 线程直接进来（`importFrom`）。以前这里没有锁，
     * 加上固定的 `rules.json.tmp` 文件名和「改名失败就 f.delete()」的回退，最坏的交错是：
     * 线程 A 已把 tmp 改名成正式文件，线程 B 的 renameTo 失败 → 删掉刚写好的正式文件，
     * 而它自己的 tmp 也没了 → **rules.json 整个消失**，界面「规则全没了」且不可恢复。
     *
     * 现在：同一把锁（`flushHits` 也是 `@Synchronized`，重入安全）、tmp 名带随机后缀、
     * 回退改成「覆盖写」而不是先删原文件。
     */
    @Synchronized
    fun write(context: Context, rules: List<SkipAppRule>, bump: Boolean = true) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("app", r.app)
                put("appLabel", r.appLabel)
                put("kind", r.kind)
                r.viewId?.let { put("viewId", it) }
                r.textContains?.let { put("textContains", it) }
                r.xRatio?.let { put("xRatio", it.toDouble()) }
                r.yRatio?.let { put("yRatio", it.toDouble()) }
                put("delayMs", r.delayMs)
                put("enabled", r.enabled)
                put("createdAt", r.createdAt)
                r.activity?.let { put("activity", it) }
                put("action", r.action)
                put("cooldownMs", r.cooldownMs)
                put("maxCount", r.maxCount)
                r.anchorVid?.let { put("anchorVid", it) }
                r.anchorText?.let { put("anchorText", it) }
                r.dxDp?.let { put("dxDp", it) }
                r.dyDp?.let { put("dyDp", it) }
                r.nodePath?.let { put("nodePath", it) }
                if (r.nodeWinId != 0) put("nodeWinId", r.nodeWinId)
                r.nodeCls?.let { put("nodeCls", it) }
                r.parentCls?.let { put("parentCls", it) }
                r.nodeWDp?.let { put("nodeWDp", it) }
                r.nodeHDp?.let { put("nodeHDp", it) }
                r.dpX?.let { put("dpX", it.toDouble()) }
                r.dpY?.let { put("dpY", it.toDouble()) }
                r.zoneL?.let { put("zoneL", it.toDouble()) }
                r.zoneT?.let { put("zoneT", it.toDouble()) }
                r.zoneR?.let { put("zoneR", it.toDouble()) }
                r.zoneB?.let { put("zoneB", it.toDouble()) }
                r.zoneLand?.let { put("zoneLand", it) }
                if (r.lastHitAt > 0L) put("lastHitAt", r.lastHitAt)
                if (r.hitCount > 0) put("hitCount", r.hitCount)
                r.lastEvidence?.let { put("lastEvidence", it) }
            })
        }
        // 原子写：先落临时文件再改名。直接 writeText 若中途被杀，会留下半截 JSON，
        // 那份文件连「合法数组」都不是，等于规则全丢且无从恢复。
        // tmp 名必须唯一：固定名字在两个线程同时写时会被互相截断。
        val f = file(context)
        val tmp = File(f.parentFile, "$FILE.${UUID.randomUUID()}.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(f)) {
            // 回退绝不先删原文件：删了又没改成名，等于把用户数据清空
            runCatching { tmp.copyTo(f, overwrite = true) }
            tmp.delete()
        }
        if (bump) bumpVersion(context)
    }

    fun all(context: Context): List<SkipAppRule> = read(context).sortedByDescending { it.createdAt }

    // ———————— 命中记账 ————————

    private data class PendingHit(val at: Long, val evidence: String, val count: Int)

    /**
     * 攒着待落盘的命中记录。
     *
     * 不直接写盘：命中发生在无障碍回调里，一次开屏跳转会连着来好几个事件，
     * 每次都 read+write 整个 rules.json 是主线程上的灾难（几百条规则序列化）。
     * 先攒着，由服务延迟几秒合并刷一次。
     *
     * count 要累加而不是覆盖：同一条规则在 5 秒窗口里连中两次（比如两页开屏）
     * 只留最后一次，hitCount 就成了「刷盘次数」而不是「命中次数」。
     */
    private val pendingHits = java.util.concurrent.ConcurrentHashMap<String, PendingHit>()

    /** 记一次命中（只记用户规则，内置规则不进来） */
    fun noteHit(ruleId: String, evidence: String) {
        val hit = PendingHit(System.currentTimeMillis(), evidence.take(80), 1)
        pendingHits.merge(ruleId, hit) { old, new -> PendingHit(new.at, new.evidence, old.count + 1) }
    }

    fun hasPendingHits(): Boolean = pendingHits.isNotEmpty()

    /**
     * 把攒下的命中写回规则文件。
     *
     * bump=false：记账不改匹配条件，没必要让服务重建扫描器——重建要重新编译正则，
     * 还会打断当前窗口的冷却状态。但写完必须同步更新内存缓存，否则下一次 flush
     * 会拿着旧的 hitCount 再写一遍，累加就丢了。
     */
    @Synchronized
    fun flushHits(context: Context) {
        if (pendingHits.isEmpty()) return
        val snap = HashMap<String, PendingHit>()
        for (k in pendingHits.keys.toList()) {
            pendingHits.remove(k)?.let { snap[k] = it }
        }
        if (snap.isEmpty()) return
        val rules = read(context)
        var changed = false
        val out = rules.map { r ->
            val h = snap[r.id] ?: return@map r
            changed = true
            r.copy(hitCount = r.hitCount + h.count, lastHitAt = h.at, lastEvidence = h.evidence)
        }
        if (!changed) return
        write(context, out, bump = false)
        cache = out
    }

    /** 只保留一条：同 App 同匹配条件的重复规则没有意义 */
    fun add(context: Context, rule: SkipAppRule) {
        val rules = read(context)
        rules.removeAll { sameMatcher(it, rule) }
        rules.add(rule)
        write(context, rules)
    }

    /**
     * 两条规则是不是「同一个匹配条件」。
     *
     * 以前只比 app/kind/viewId/textContains/activity，而坐标规则和层级规则这几个字段
     * 都是空的，于是在同一页建第二条时会被当成重复，把前一条覆盖掉——用户在同一页
     * 给两个按钮建规则，最后只剩后建的那一个。锚点、偏移、路径、落点都要参与比较。
     */
    private fun sameMatcher(a: SkipAppRule, b: SkipAppRule): Boolean =
        a.app == b.app && a.kind == b.kind && a.activity == b.activity &&
            a.viewId == b.viewId && a.textContains == b.textContains &&
            a.nodePath == b.nodePath &&
            // 父容器也是匹配条件的一部分：同词同页但锁的容器不同，是两条规则
            a.parentCls == b.parentCls &&
            a.anchorVid == b.anchorVid && a.anchorText == b.anchorText &&
            a.dxDp == b.dxDp && a.dyDp == b.dyDp &&
            a.dpX == b.dpX && a.dpY == b.dpY &&
            a.zoneL == b.zoneL && a.zoneT == b.zoneT &&
            a.zoneR == b.zoneR && a.zoneB == b.zoneB &&
            a.xRatio == b.xRatio && a.yRatio == b.yRatio

    fun remove(context: Context, id: String) {
        write(context, read(context).filter { it.id != id })
    }

    /** 导入结果：可用条数 + 被跳过的坏条目数 */
    data class ImportOutcome(val ok: Int, val skipped: Int)

    /**
     * 从备份恢复：解析后按当前格式规范化落盘，返回真实可用条数。
     *
     * 以前是「校验是 JSON 数组就原样写回」，于是残缺条目能骗过校验：提示恢复 5 条，
     * 实际读出来 0 条。现在先解析成对象再 write，坏条目当场丢掉并计数告诉用户，
     * 下一次读到的就是干净数据。
     */
    fun importFrom(context: Context, bytes: ByteArray): ImportOutcome {
        val text = String(bytes, Charsets.UTF_8).trim()
        val arr = JSONArray(text)
        val (parsed, skipped) = parseAll(arr)
        write(context, parsed)
        return ImportOutcome(parsed.size, skipped)
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        write(context, read(context).map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    /** 切换动作（点击 → 返回键 → 只匹配 → 点击） */
    fun cycleAction(context: Context, id: String): SkipAppRule? {
        var updated: SkipAppRule? = null
        val rules = read(context).map { r ->
            if (r.id != id) r else {
                val next = when (r.action) {
                    SkipRule.ACTION_CLICK -> SkipRule.ACTION_BACK
                    SkipRule.ACTION_BACK -> SkipRule.ACTION_NONE
                    else -> SkipRule.ACTION_CLICK
                }
                r.copy(action = next).also { updated = it }
            }
        }
        if (updated != null) write(context, rules)
        return updated
    }

    /** 切换作用范围：本页面 ↔ 全应用（需要一个 Activity 值才能设成"本页面"） */
    fun setScope(context: Context, id: String, activity: String?): SkipAppRule? {
        var updated: SkipAppRule? = null
        val rules = read(context).map { r ->
            if (r.id != id) r else r.copy(activity = activity).also { updated = it }
        }
        if (updated != null) write(context, rules)
        return updated
    }

    /**
     * 页面匹配：规则没写页面即全应用生效；写了就按类名后缀比，
     * 这样「.MainActivity」「SplashActivity」这种写法都能对上完整类名。
     */
    fun activityMatches(ruleActivity: String?, currentActivity: String?): Boolean {
        if (ruleActivity.isNullOrBlank()) return true
        if (currentActivity.isNullOrBlank()) return false
        return currentActivity == ruleActivity ||
            currentActivity.endsWith(ruleActivity) ||
            currentActivity.endsWith(".$ruleActivity")
    }

    /** 某 App（某页面）下生效的规则 */
    fun forApp(context: Context, app: String, activity: String?): List<SkipAppRule> =
        read(context).filter { it.enabled && it.app == app && activityMatches(it.activity, activity) }

    /** 节点类规则转内置扫描规则（引擎复用 NodeScanner），已按包名与页面过滤。
     *  带结构路径的规则由服务单独按路径解析，不交给扫描器
     */
    fun nodeRulesAsScannerRules(context: Context, app: String, activity: String?): List<SkipRule> =
        read(context)
            .filter {
                it.enabled && it.kind == "node" && it.app == app &&
                    it.nodePath.isNullOrBlank() &&
                    activityMatches(it.activity, activity)
            }
            .map { r ->
                SkipRule(
                    // 没绑定页面的规则单独打标：这类规则在全应用生效，主界面同位置也可能命中，
                    // 执行前必须看到广告迹象才允许点（见 scanAndAct）
                    id = if (r.activity.isNullOrBlank()) "userfree:${r.id}" else "user:${r.id}",
                    patterns = listOfNotNull(r.textContains),
                    viewIds = listOfNotNull(r.viewId?.lowercase(java.util.Locale.ROOT)),
                    maxAreaRatio = 0.3f,
                    action = r.action,
                    cooldownMs = r.cooldownMs,
                    maxCount = r.maxCount,
                    // 只给文字规则加位置约束：viewId / 结构路径已经精确指向控件本身，
                    // 再加位置反而会在布局微调后把规则判死
                    zone = if (r.textContains != null) zoneFor(context, r) else null,
                    // 父容器锁定只在用户手动选过时生效；空列表 = 不校验，与旧版本行为一致
                    parentNames = listOfNotNull(r.parentCls),
                )
            }

    /**
     * 回放时的位置证据：只有「跟记录时同一屏幕方向」才算数。
     *
     * 比例只在同一方向下可比。竖屏记录时按钮在右上（宽 85%–98%、高 40%–53%），
     * 横屏回放算出来是宽 39%–46%、高 87%–98%，拿旧比例去校验会使整条规则静默失配。
     * 与其用错的约束去误杀，不如在这一层放弃约束 —— 文字/控件匹配本身还在生效。
     *
     * 旧规则（0.17.24 及以前）没有方向字段：没有证据说它错，沿用原行为不动，
     * 免得升级本身变成一次行为回归。
     */
    private fun zoneFor(context: Context, r: SkipAppRule): RectF? {
        val z = r.zone ?: return null
        val recorded = r.zoneLand ?: return z
        val now = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (recorded == now) return z
        EngineTrace.add(
            "zone-skip ${r.id} 记录时${if (recorded) "横屏" else "竖屏"}、当前" +
                "${if (now) "横屏" else "竖屏"}，位置校验不参与本轮"
        )
        return null
    }

    /**
     * 坐标类规则已停用（0.17.72）。
     *
     * `pointRules()` 原来在这里，全项目没有调用点——引擎不执行坐标规则，
     * 这个查询只是「看着像是还在用」。旧规则数据仍留在库里，是为了让用户在
     * 规则页看得见、删得掉；读取靠 [read]，不需要单独的查询入口。
     * dpX/dpY 字段本身保留在 [SkipAppRule] 里，旧备份照样能反序列化。
     */

    /** 带结构路径的节点规则：服务按「窗口根 → 子索引」直接定位，不靠文字/ID */
    fun pathRules(context: Context, app: String, activity: String?): List<SkipAppRule> =
        read(context).filter {
            it.enabled && it.kind == "node" && it.app == app &&
                !it.nodePath.isNullOrBlank() &&
                activityMatches(it.activity, activity)
        }

    @Volatile
    private var ver: Int = 0

    private fun bumpVersion(context: Context) {
        ver = context.getSharedPreferences("rulever", Context.MODE_PRIVATE)
            .getInt("v", 0) + 1
        context.getSharedPreferences("rulever", Context.MODE_PRIVATE)
            .edit { putInt("v", ver) }
    }

    /**
     * 规则版本号。每个界面事件都会问一次，所以先走内存。
     *
     * 以前直接读 SharedPreferences：虽然它本身有内存缓存不落盘，但每次都要过一次
     * 同步锁，而这里 @Volatile 的 ver 字段明明已经维护着同一个值却没被用上。
     * ver 初值 0 = 「还没读过盘」，读一次填上之后就一直走内存。
     */
    fun version(context: Context): Int {
        if (ver != 0) return ver
        ver = context.getSharedPreferences("rulever", Context.MODE_PRIVATE).getInt("v", 0)
        return ver
    }
}
