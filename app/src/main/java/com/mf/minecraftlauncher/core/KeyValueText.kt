package com.mf.minecraftlauncher.core

/**
 * The format of the launcher's tiny state files: one `key=value` per line, nothing else. A file that is not exactly of
 * the expected shape is treated as not there at all, so a half-written or tampered file can never be misread.
 */
internal object KeyValueText {
    fun format(values: List<Pair<String, String>>): String {
        val out = StringBuilder()
        for ((key, value) in values) {
            require(key.isNotEmpty() && key.none { it == '=' || it == '\n' }) { "bad key" }
            require(value.none { it == '\n' }) { "a value must be one line" }
            out.append(key).append('=').append(value).append('\n')
        }
        return out.toString()
    }

    /** The values by key, or null unless [text] has exactly the keys in [keys], each once. */
    fun parse(text: String, keys: Set<String>): Map<String, String>? {
        val values = HashMap<String, String>()
        for (line in text.split('\n')) {
            if (line.isEmpty()) continue
            val at = line.indexOf('=')
            if (at <= 0) return null
            if (values.put(line.substring(0, at), line.substring(at + 1)) != null) return null
        }
        return if (values.keys == keys) values else null
    }
}
