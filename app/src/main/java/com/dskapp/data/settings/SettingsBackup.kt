package com.dskapp.data.settings

/** Which stored settings a backup may hold, and how one value is written down. */
object SettingsBackup {

    private val NAMES = setOf(
        "provider_base_url", "provider_model", "custom_instructions", "theme_mode", "font_scale",
        "price_input_per_million", "price_output_per_million", "known_models", "auto_read_links",
        "web_search", "search_provider", "reasoning_effort", "max_output_tokens", "auto_continue",
        "custom_servers", "routing"
    )
    private val SERVER_NAME = Regex("^srv_(.+)_(url|type|models|extra|plan)$")

    /** An allow list: a setting added later stays out until someone decides it is harmless. */
    fun mayLeave(name: String): Boolean = name in NAMES || SERVER_NAME.matches(name)

    /** False for a value that seems to hold a key: an address with a login, or extra fields naming one. */
    fun isHarmless(value: Any): Boolean = value !is String || !SECRET.containsMatchIn(value)

    private val SECRET = Regex("://[^/?#\\s\"]*@|\"[^\"]*(?:api[-_ ]?key|authorization|secret|password|passwd|access[-_ ]?token|auth[-_ ]?token)[^\"]*\"\\s*:|\\bbearer\\s+[A-Za-z0-9]", RegexOption.IGNORE_CASE)

    /** For a server address, the name under which that server's key is stored; else null. */
    fun keyFor(name: String): String? {
        if (name == "provider_base_url") return "provider_api_key_enc"
        val match = SERVER_NAME.matchEntire(name) ?: return null
        return if (match.groupValues[2] == "url") "srv_${match.groupValues[1]}_key_enc" else null
    }

    fun encode(value: Any): String? = when (value) {
        is String -> "s:$value"
        is Boolean -> "b:$value"
        is Int -> "i:$value"
        is Long -> "l:$value"
        is Float -> "f:$value"
        else -> null
    }

    fun decode(text: String): Any? {
        val value = text.drop(2)
        return when (text.take(2)) {
            "s:" -> value
            "b:" -> value.toBooleanStrictOrNull()
            "i:" -> value.toIntOrNull()
            "l:" -> value.toLongOrNull()
            "f:" -> value.toFloatOrNull()
            else -> null
        }
    }
}
