package com.dskapp.data.export

/** The .txt form of a document. */
object PlainText {

    fun of(title: String, blocks: List<MdBlock>): String = buildString {
        appendLine(title)
        appendLine("=".repeat(title.length.coerceAtMost(60)))
        appendLine()
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    appendLine()
                    appendLine(MarkdownParser.stripInline(block.text).uppercase())
                    appendLine("-".repeat(40))
                }
                is MdBlock.Paragraph -> {
                    appendLine(MarkdownParser.stripInline(block.text))
                    appendLine()
                }
                is MdBlock.Quote -> {
                    appendLine("  “${MarkdownParser.stripInline(block.text)}”")
                    appendLine()
                }
                is MdBlock.Bullet -> {
                    block.items.forEachIndexed { index, item ->
                        val marker = if (block.ordered) "${block.start + index}." else "-"
                        append("  ".repeat(block.level)).appendLine("$marker ${MarkdownParser.stripInline(item)}")
                    }
                    appendLine()
                }
                is MdBlock.Code -> {
                    appendLine(block.code)
                    appendLine()
                }
                is MdBlock.Table -> {
                    appendLine(block.header.joinToString(" | "))
                    appendLine("-".repeat(40))
                    block.rows.forEach { appendLine(it.joinToString(" | ")) }
                    appendLine()
                }
                is MdBlock.Image -> {
                    appendLine("[그림: ${block.alt}]")
                    appendLine()
                }
                is MdBlock.Chart -> {
                    val table = block.chart.asTable()
                    appendLine(table.header.joinToString(" | "))
                    table.rows.forEach { appendLine(it.joinToString(" | ")) }
                    appendLine()
                }
                MdBlock.Rule -> appendLine("-".repeat(40))
            }
        }
    }
}
