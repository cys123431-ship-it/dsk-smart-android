package com.dskapp.data.log

/** Result of asking one configured server for its model list. */
data class ServerCheck(
    val serverId: String,
    val name: String,
    val ok: Boolean,
    val detail: String,
    val tookMs: Long?,
    val models: Int,
)

/** Creates shareable diagnostics without credentials or private contact details. */
object DiagnosticReport {

    private val GITHUB_TOKEN = Regex("\\bgh[a-z]_[A-Za-z0-9]{20,}\\b", RegexOption.IGNORE_CASE)
    private val GITHUB_FINE_GRAINED_TOKEN =
        Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}\\b", RegexOption.IGNORE_CASE)
    private val AUTHORIZATION =
        Regex("(Authorization\\s*:\\s*)([^\\r\\n]+)", setOf(RegexOption.IGNORE_CASE))
    private val EMAIL =
        Regex("\\b[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+\\b")
    private val KOREAN_MOBILE = Regex(
        "(?<![\\d+])(?:(?:\\+82[- .]?10)|01[016789])[- .]?\\d{3,4}[- .]?\\d{4}(?!\\d)"
    )
    private val IPV4_CANDIDATE =
        Regex("(?<![A-Za-z0-9_.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![A-Za-z0-9_.])")
    private val BRACKETED_IPV6 = Regex("\\[(?=[0-9A-Fa-f:]*:)[0-9A-Fa-f:]+\\]")
    // "::" or at least five groups; a time such as 12:34:56 has fewer.
    private val BARE_IPV6 =
        Regex("(?<![\\w:.])(?=[0-9A-Fa-f:]*(?:::|(?:[0-9A-Fa-f]{1,4}:){5}))(?=[:]*[0-9A-Fa-f])[0-9A-Fa-f:]{3,}(?![\\w:])")
    private val PRIVATE_HOST =
        Regex("\\b(?:[A-Za-z0-9-]+\\.)+(?:ts\\.net|local)\\b", RegexOption.IGNORE_CASE)

    /**
     * Removes keys, tokens, e-mail addresses, phone numbers, IP addresses and host names of
     * private networks (*.ts.net, *.local, localhost stays) from any text.
     */
    fun redact(text: String): String {
        var result = ErrorLog.redact(text)
        result = result.replace(AUTHORIZATION, "$1***")
        result = result.replace(GITHUB_TOKEN, "***")
        result = result.replace(GITHUB_FINE_GRAINED_TOKEN, "***")
        result = result.replace(EMAIL, "(이메일)")
        result = result.replace(KOREAN_MOBILE, "(전화번호)")
        result = IPV4_CANDIDATE.replace(result) { match ->
            val valid = match.value.split('.').all { part ->
                part.toIntOrNull()?.let { it in 0..255 } == true
            }
            if (valid) "(IP)" else match.value
        }
        result = result.replace(BRACKETED_IPV6, "(IP)").replace(BARE_IPV6, "(IP)")
        result = result.replace(PRIVATE_HOST, "(내 기기)")
        return result
    }

    /** The whole report as plain text, already redacted. [sections] are title to body. */
    fun build(sections: List<Pair<String, String>>): String =
        sections.joinToString("\n\n") { (title, body) ->
            "== ${redact(title)} ==\n${redact(body).trim()}"
        }.trimEnd()
}
