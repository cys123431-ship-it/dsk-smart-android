package com.dskapp.data.github

/** Keeps keys and passwords in a repository away from AI servers and out of commits. */
object SecretGuard {

    private val NAMES = listOf(
        Regex("(^|/)\\.env(\\..+)?$"),
        Regex("\\.(pem|p12|pfx|jks|keystore|key|ppk|kdbx)$"),
        Regex("(^|/)id_(rsa|dsa|ecdsa|ed25519)$"),
        Regex("(^|/)(keystore|signing|secrets?|credentials?|local)\\.(properties|json|ya?ml|toml|txt)$"),
        Regex("(^|/)(google-services\\.json|service-?account[^/]*\\.json|\\.netrc|\\.npmrc|\\.pypirc)$")
    )
    private val SAMPLE = Regex("\\.(example|sample|template|dist)$")

    private val CONTENTS = listOf(
        "개인 키" to Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        "GitHub 토큰" to Regex("\\b(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,})"),
        "AWS 키" to Regex("\\b(AKIA|ASIA)[A-Z0-9]{16}\\b"),
        "Google 키" to Regex("\\bAIza[A-Za-z0-9_-]{35}\\b"),
        "Slack 토큰" to Regex("\\bxox[abprs]-[A-Za-z0-9-]{20,}"),
        "API 키" to Regex("\\b(sk|rv|pk)[-_](?:[a-z]+[-_])*[A-Za-z0-9_-]{24,}"),
        "비밀번호" to Regex("(?i)\\b(password|passwd|secret|api[_-]?key|access[_-]?token)\\b[\"']?\\s*[:=]\\s*[\"'][^\"'\\s\${}<>]{12,}[\"']")
    )

    /** Files that usually hold secrets, by name. */
    fun isSecretFile(path: String): Boolean {
        val name = path.lowercase()
        return !SAMPLE.containsMatchIn(name) && NAMES.any { it.containsMatchIn(name) }
    }

    /** What kind of secret the text seems to contain; never the secret itself. */
    fun findSecret(text: String): String? = CONTENTS.firstOrNull { it.second.containsMatchIn(text) }?.first

    fun redact(text: String): String = CONTENTS.fold(text) { current, (name, regex) -> regex.replace(current, "($name 숨김)") }
}
