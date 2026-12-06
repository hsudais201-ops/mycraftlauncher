package com.mf.minecraftlauncher.core

import com.google.gson.JsonArray
import java.util.regex.PatternSyntaxException

/**
 * What the launcher tells Mojang's `rules` about this device.
 *
 * @param osNames names a rule's `os.name` may match; Mojang uses `linux`, `windows`, `osx`. An engine that runs
 *   the Linux build of the game on Android says `linux`.
 * @param osArch value matched against a rule's `os.arch` regular expression (Java's `os.arch` spelling, for example
 *   `aarch64`; the 32-bit PC rule `x86` therefore never matches)
 * @param features the launcher features that are switched on, for example `has_custom_resolution`
 */
data class RuleContext(
    val osNames: Set<String> = setOf("linux"),
    val osArch: String = "aarch64",
    val osVersion: String = "",
    val features: Map<String, Boolean> = emptyMap()
)

/** One entry of a Mojang `rules` array. */
data class Rule(
    val allow: Boolean,
    val osName: String?,
    val osArch: String?,
    val osVersion: String?,
    val features: Map<String, Boolean>
)

object Rules {
    private const val MAX_PATTERN_LENGTH = 100

    /** Reads a `rules` array. Entries that are not objects or whose action is neither allow nor disallow are skipped. */
    fun parse(array: JsonArray?): List<Rule> {
        if (array == null) return emptyList()
        val result = ArrayList<Rule>(array.size())
        for (element in array) {
            if (!element.isJsonObject) continue
            val json = element.asJsonObject
            val allow = when (json.string("action")) {
                "allow" -> true
                "disallow" -> false
                else -> continue
            }
            val os = json.obj("os")
            val features = LinkedHashMap<String, Boolean>()
            json.obj("features")?.entrySet()?.forEach { (key, value) ->
                if (value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) features[key] = value.asBoolean
            }
            result.add(Rule(allow, os?.string("name"), os?.string("arch"), os?.string("version"), features))
        }
        return result
    }

    /**
     * Mojang's rule algorithm: without rules the item applies; with rules it starts as "not allowed" and every rule
     * that matches this device, in order, overrides the result with its own action.
     */
    fun allows(rules: List<Rule>, context: RuleContext): Boolean {
        if (rules.isEmpty()) return true
        var allowed = false
        for (rule in rules) {
            if (matches(rule, context)) allowed = rule.allow
        }
        return allowed
    }

    private fun matches(rule: Rule, context: RuleContext): Boolean {
        if (rule.osName != null && rule.osName !in context.osNames) return false
        if (rule.osArch != null && !regexMatches(rule.osArch, context.osArch)) return false
        if (rule.osVersion != null && !regexMatches(rule.osVersion, context.osVersion)) return false
        for ((feature, wanted) in rule.features) {
            if ((context.features[feature] ?: false) != wanted) return false
        }
        return true
    }

    private fun regexMatches(pattern: String, value: String): Boolean {
        if (pattern.length > MAX_PATTERN_LENGTH) return false
        return try {
            Regex(pattern).matches(value)
        } catch (_: PatternSyntaxException) {
            false
        }
    }
}
