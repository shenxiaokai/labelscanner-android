package com.example.labelscanner

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一条字段解析规则：显示名 + 正则（第 1 个括号就是要取的值）+ 是否启用 */
data class FieldRule(val name: String, val pattern: String, val enabled: Boolean = true)

/**
 * 字段解析配置：存在手机本地 SharedPreferences，存成 JSON。
 * 改配置不用改代码，改完下次识别就生效；配置损坏/被清空时自动恢复默认。
 */
object ConfigStore {
    private const val PREFS = "label_scanner"
    private const val KEY_RULES = "field_rules"

    fun defaults(): List<FieldRule> = listOf(
        FieldRule("EXP Date", """EXP\s*Date:?\s*([0-9A-Z]+)"""),
        FieldRule("Lot No.", """Lot\s*no\.?:?\s*([0-9A-Z]+)"""),
        FieldRule("Qty", """Qty:?\s*Q?(\d+)"""),
        FieldRule("Serial No.", """Serial\s*No\.?:?\s*([0-9A-Z\-]+)"""),
        FieldRule("Cust PN", """Cust\s*PN:?\s*([0-9A-Z\-]+)"""),
        FieldRule("Bau No.", """Bau\s*No\.?:?\s*([0-9A-Z]+)"""),
        FieldRule("DESC", """DESC:?\s*(.+)""")
    )

    fun load(context: Context): List<FieldRule> {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RULES, null) ?: return defaults()
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<FieldRule>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name", "").trim()
                val pattern = o.optString("pattern", "").trim()
                if (name.isEmpty() || pattern.isEmpty()) continue
                // 正则写错了就跳过这一条，不让整个配置失效
                try { Regex(pattern) } catch (e: Exception) { continue }
                list.add(FieldRule(name, pattern, o.optBoolean("enabled", true)))
            }
            if (list.isEmpty()) defaults() else list
        } catch (e: Exception) {
            defaults()
        }
    }

    fun save(context: Context, rules: List<FieldRule>) {
        val arr = JSONArray()
        for (r in rules) {
            arr.put(JSONObject().apply {
                put("name", r.name)
                put("pattern", r.pattern)
                put("enabled", r.enabled)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RULES, arr.toString()).apply()
    }

    /** 按当前配置解析全文，返回每行 "字段名: 值"，没取到写 未识别 */
    fun parse(text: String, rules: List<FieldRule>): String {
        return parseMap(text, rules).entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }

    /** 和 parse 同一套逻辑，返回字段名到值的 Map，日志按列写时用。 */
    fun parseMap(text: String, rules: List<FieldRule>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (rule in rules) {
            val value = if (!rule.enabled) {
                "已关闭"
            } else {
                try {
                    Regex(rule.pattern, RegexOption.IGNORE_CASE)
                        .find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "未识别"
                } catch (e: Exception) {
                    "表达式错误"
                }
            }
            result[rule.name] = value
        }
        return result
    }
}
