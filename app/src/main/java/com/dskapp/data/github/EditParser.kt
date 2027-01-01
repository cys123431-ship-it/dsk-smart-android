package com.dskapp.data.github

/** What a model wants to do with one file. */
sealed interface FileEdit {
    val path: String

    data class Write(override val path: String, val text: String) : FileEdit
    data class Delete(override val path: String) : FileEdit

    /** Exact pieces of the present file and what replaces them. */
    data class Replace(override val path: String, val parts: List<Pair<String, String>>) : FileEdit
}

/** Reads the edit format described in [FORMAT] and applies it strictly. */
object EditParser {

    const val FORMAT = """바꿀 파일마다 아래 형식으로만 답하세요. 설명은 맨 앞 <summary>…</summary> 안에 두세 문장으로 씁니다.

기존 파일을 고칠 때(찾을 부분은 지금 파일과 글자·들여쓰기까지 똑같이, 그 파일에서 한 번만 나오는 만큼 길게):
=== EDIT 경로/파일
<<<<<<< SEARCH
지금 있는 줄들
=======
바뀐 줄들
>>>>>>> REPLACE

새 파일:
=== NEW 경로/파일
파일 내용 전체
=== END

지울 파일:
=== DELETE 경로/파일"""

    fun summary(answer: String): String =
        Regex("<summary>(.*?)</summary>", RegexOption.DOT_MATCHES_ALL).find(answer)?.groupValues?.get(1)?.trim().orEmpty()

    fun parse(answer: String): List<FileEdit> {
        val lines = answer.replace("\r\n", "\n").split('\n')
        val edits = mutableListOf<FileEdit>()
        var index = 0
        while (index < lines.size) {
            val header = HEADER.matchEntire(lines[index].trim())
            if (header == null) {
                index++
                continue
            }
            val (kind, rawPath) = header.destructured
            val path = rawPath.trim().trim('`').removePrefix("./")
            index++
            when (kind) {
                "DELETE" -> edits += FileEdit.Delete(path)
                "NEW" -> {
                    val body = mutableListOf<String>()
                    while (index < lines.size && lines[index].trim() != "=== END" && HEADER.matchEntire(lines[index].trim()) == null) {
                        body += lines[index++]
                    }
                    require(index < lines.size && lines[index].trim() == "=== END") { "새 파일 $path 의 내용이 끝까지 오지 않았습니다." }
                    edits += FileEdit.Write(path, unfenced(body).joinToString("\n").trimEnd('\n') + "\n")
                }
                else -> {
                    val parts = mutableListOf<Pair<String, String>>()
                    while (index < lines.size && HEADER.matchEntire(lines[index].trim()) == null) {
                        if (!lines[index].startsWith("<<<<<<<")) {
                            index++
                            continue
                        }
                        val middle = find(lines, index) { it.trim() == "=======" }
                        val end = find(lines, middle) { it.startsWith(">>>>>>>") }
                        require(middle > 0 && end > 0) { "$path 를 고치는 내용이 끝까지 오지 않았습니다." }
                        parts += lines.subList(index + 1, middle).joinToString("\n") to lines.subList(middle + 1, end).joinToString("\n")
                        index = end + 1
                    }
                    if (parts.isNotEmpty()) edits += FileEdit.Replace(path, parts)
                }
            }
        }
        return edits
    }

    /** The new text of the file. Throws when a piece is not there exactly once. */
    fun apply(old: String, edit: FileEdit.Replace): String {
        val windows = "\r\n" in old
        var text = old.replace("\r\n", "\n")
        for ((search, replacement) in edit.parts) {
            require(search.isNotBlank()) { "${edit.path}: 찾을 내용이 비어 있습니다." }
            val first = text.indexOf(search)
            require(first >= 0) { "${edit.path}: 바꿀 부분을 지금 파일에서 찾지 못했습니다: ${search.lines().first().trim().take(60)}" }
            require(text.indexOf(search, first + 1) < 0) { "${edit.path}: 바꿀 부분이 여러 군데에 있습니다: ${search.lines().first().trim().take(60)}" }
            text = text.substring(0, first) + replacement + text.substring(first + search.length)
        }
        return if (windows) text.replace("\n", "\r\n") else text
    }

    private fun find(lines: List<String>, from: Int, test: (String) -> Boolean): Int {
        if (from < 0) return -1
        for (i in from + 1 until lines.size) if (test(lines[i])) return i
        return -1
    }

    private fun unfenced(body: List<String>): List<String> {
        val first = body.indexOfFirst { it.isNotBlank() }
        val last = body.indexOfLast { it.isNotBlank() }
        val fenced = first >= 0 && last > first && body[first].startsWith("```") && body[last].trim() == "```"
        return if (fenced) body.subList(first + 1, last) else body
    }

    private val HEADER = Regex("=== (EDIT|NEW|DELETE) (.+)")
}
