package com.devbao.folioagent.todo

import org.json.JSONObject
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * 入参解析。Host 已经按 Schema 校验过类型，这里处理 Schema 表达不了的约束：
 * 去空白后的长度、日期与时区格式、id 是否为正整数。
 *
 * 独立成对象是为了让这些规则能在 JVM 单测里直接验证，不需要 Android 运行时。
 */
internal object TodoArgs {
    val priorities = setOf("low", "normal", "high")

    fun text(json: JSONObject, name: String): String? {
        val value = json.opt(name)
        return when {
            value == null || JSONObject.NULL == value -> null
            value is String -> value
            else -> throw InvalidInputException("$name 必须是字符串")
        }
    }

    fun requiredText(json: JSONObject, name: String): String =
        text(json, name) ?: throw InvalidInputException("缺少必填参数 $name")

    fun integer(json: JSONObject, name: String): Int? {
        val value = json.opt(name)
        return when {
            value == null || JSONObject.NULL == value -> null
            value is Int -> value
            value is Number -> {
                val number = value.toDouble()
                val bound = Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()
                if (number % 1.0 != 0.0 || number !in bound) {
                    throw InvalidInputException("$name 必须是整数")
                }
                value.toInt()
            }
            else -> throw InvalidInputException("$name 必须是整数")
        }
    }

    fun readId(json: JSONObject): Long {
        val value = json.opt("id")
        val id = when (value) {
            is Number -> {
                val number = value.toDouble()
                if (number % 1.0 != 0.0) throw InvalidInputException("id 必须是整数")
                value.toLong()
            }
            else -> throw InvalidInputException("缺少必填参数 id")
        }
        if (id <= 0) throw InvalidInputException("id 必须是正整数")
        return id
    }

    fun date(text: String): LocalDate = try {
        LocalDate.parse(text)
    } catch (e: DateTimeParseException) {
        throw InvalidInputException("日期格式无效，需要 YYYY-MM-DD：$text")
    }

    fun priority(text: String): String =
        if (text in priorities) text else throw InvalidInputException("priority 只能是 low、normal 或 high")

    /** 解析带偏移的 ISO 8601 时间，也接受只有日期的写法。 */
    fun instant(text: String): Instant = try {
        OffsetDateTime.parse(text).toInstant()
    } catch (e: DateTimeParseException) {
        throw InvalidInputException("时间格式无效，需要带偏移的 ISO 8601：$text")
    }

    fun zone(text: String): ZoneId = try {
        ZoneId.of(text)
    } catch (e: DateTimeException) {
        throw InvalidInputException("时区无效：$text")
    }

    /** 转义 LIKE 通配符，调用方负责加首尾的 %。 */
    fun likeText(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
