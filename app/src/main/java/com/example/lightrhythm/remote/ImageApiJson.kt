package com.example.lightrhythm.remote

/**
 * Narrow JSON helpers shared by the provider protocols.
 *
 * Requests are assembled as strings and responses are read with narrow extraction instead of a
 * full parser: the fields involved are flat strings and booleans, and a JSON dependency would
 * outlive the temporary module.
 */
internal object ImageApiJson {

    fun escape(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

    fun quoted(value: String): String = "\"" + escape(value) + "\""

    /** Returns the value of the first `"name":"value"` occurrence, or null when absent. */
    fun stringField(json: String, name: String): String? {
        val keyIndex = json.indexOf("\"$name\"")
        if (keyIndex < 0) return null
        val colon = json.indexOf(':', keyIndex + name.length + 2)
        if (colon < 0) return null
        var index = colon + 1
        while (index < json.length && json[index].isWhitespace()) index++
        if (index >= json.length || json[index] != '"') return null
        index++

        val value = StringBuilder()
        while (index < json.length) {
            val ch = json[index]
            when {
                ch == '"' -> return value.toString()
                ch == '\\' && index + 1 < json.length -> {
                    when (val next = json[index + 1]) {
                        'n' -> value.append('\n')
                        't' -> value.append('\t')
                        'r' -> value.append('\r')
                        'u' -> {
                            if (index + 5 < json.length) {
                                val code = json.substring(index + 2, index + 6).toIntOrNull(16)
                                if (code != null) value.append(code.toChar())
                                index += 4
                            }
                        }
                        else -> value.append(next)
                    }
                    index += 2
                }
                else -> {
                    value.append(ch)
                    index++
                }
            }
        }
        return null
    }
}
