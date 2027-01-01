package com.dskapp.data.export

/** Writes LaTeX formulas as readable text with Unicode signs: "\\frac{a}{b}" becomes "a/b", "x^2" becomes "x²". */
object MathText {

    private val FORMULA = Regex(
        "\\$\\$(.+?)\\$\\$|\\\\\\[(.+?)\\\\]|\\\\\\((.+?)\\\\\\)|(?<![\\w$\\\\])\\$(?![\\s\\d])([^$\\n]+?)(?<!\\s)\\$(?![\\w$])|(?<![\\w$\\\\])\\$(\\d[^$\\n]*[\\\\^_=][^$\\n]*?)\\$(?![\\w$])"
    )
    private const val UP = "0⁰1¹2²3³4⁴5⁵6⁶7⁷8⁸9⁹+⁺-⁻=⁼(⁽)⁾nⁿiⁱaᵃbᵇcᶜdᵈeᵉkᵏmᵐtᵗxˣyʸTᵀ"
    private const val DOWN = "0₀1₁2₂3₃4₄5₅6₆7₇8₈9₉+₊-₋=₌(₍)₎aₐeₑhₕiᵢjⱼkₖlₗmₘnₙoₒpₚrᵣsₛtₜuᵤvᵥxₓ"
    private val RAISED = UP.chunked(2).associate { it[0] to it[1] }
    private val LOWERED = DOWN.chunked(2).associate { it[0] to it[1] }

    private val SIGNS = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π", "rho" to "ρ",
        "sigma" to "σ", "tau" to "τ", "phi" to "φ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "times" to "×", "div" to "÷", "cdot" to "·", "pm" to "±", "mp" to "∓", "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "neq" to "≠", "ne" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "propto" to "∝", "infty" to "∞", "partial" to "∂", "nabla" to "∇",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "iint" to "∬", "oint" to "∮", "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆",
        "cup" to "∪", "cap" to "∩", "emptyset" to "∅", "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to "∧", "lor" to "∨",
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "Rightarrow" to "⇒", "Leftrightarrow" to "⇔", "implies" to "⇒", "iff" to "⇔", "mapsto" to "↦",
        "ldots" to "…", "cdots" to "⋯", "dots" to "…", "angle" to "∠", "circ" to "°", "degree" to "°", "perp" to "⊥", "parallel" to "∥", "therefore" to "∴", "because" to "∵",
        "quad" to "  ", "qquad" to "    ", "mid" to "|", "langle" to "⟨", "rangle" to "⟩", "hbar" to "ℏ", "ell" to "ℓ", "prime" to "′"
    )
    private val PLAIN_ARGUMENT = setOf("text", "mathrm", "mathbf", "mathit", "mathsf", "operatorname", "boldsymbol", "textbf", "boxed", "mathcal")
    private val ACCENTS = mapOf("vec" to "\u20D7", "hat" to "\u0302", "bar" to "\u0304", "overline" to "\u0305", "tilde" to "\u0303", "dot" to "\u0307", "ddot" to "\u0308")
    private val LETTER_SETS = mapOf("R" to "ℝ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ", "C" to "ℂ")

    /** Replaces the formulas in [text]; prices such as "$5" and code spans stay as they are. */
    fun inText(text: String): String {
        if ('$' !in text && "\\(" !in text && "\\[" !in text) return text
        // Code spans are at the odd positions.
        return text.split('`').mapIndexed { index, part ->
            if (index % 2 == 1) part else FORMULA.replace(part) { match -> convert(match.groupValues.drop(1).first { it.isNotEmpty() }) }
        }.joinToString("`")
    }

    fun convert(latex: String): String = Reader(latex.trim()).all().replace(Regex(" {3,}"), "  ").trim()

    private class Reader(private val source: String) {
        private var at = 0

        fun all(): String = buildString { while (at < source.length) append(next()) }

        private fun next(): String = when (val char = source[at]) {
            '\\' -> command()
            '{' -> group()
            '}' -> "".also { at++ }
            '^' -> { at++; script(RAISED, "^") }
            '_' -> { at++; script(LOWERED, "_") }
            '&' -> " ".also { at++ }
            else -> char.toString().also { at++ }
        }

        private fun group(): String {
            at++
            return buildString {
                while (at < source.length && source[at] != '}') append(next())
                at++
            }
        }

        /** The argument of a command: a group or a single sign. */
        private fun argument(): String {
            while (at < source.length && source[at] == ' ') at++
            return if (at >= source.length) "" else next()
        }

        private fun script(signs: Map<Char, Char>, marker: String): String {
            val value = argument()
            if (value.isNotEmpty() && value.all { it in signs }) return value.map { signs.getValue(it) }.joinToString("")
            return if (value.length == 1 && value != "°") "$marker$value" else if (value == "°") value else "$marker($value)"
        }

        private fun command(): String {
            at++
            if (at >= source.length) return "\\"
            val first = source[at]
            if (!first.isLetter()) {
                at++
                return when (first) { '\\' -> "\n"; ',', ';', ':', ' ' -> " "; '!' -> ""; else -> first.toString() }
            }
            val start = at
            while (at < source.length && source[at].isLetter()) at++
            val name = source.substring(start, at)
            SIGNS[name]?.let { return it }
            ACCENTS[name]?.let { mark -> return argument().let { if (it.length == 1) it + mark else it } }
            return when (name) {
                "frac", "dfrac", "tfrac" -> "${bracketed(argument())}/${bracketed(argument())}"
                "sqrt" -> {
                    val degree = if (source.getOrNull(at) == '[') source.substring(at + 1, source.indexOf(']', at).takeIf { it > 0 } ?: source.length).also { at += it.length + 2 } else ""
                    (when (degree) { "" -> "√"; "3" -> "∛"; "4" -> "∜"; else -> "$degree√" }) + bracketed(argument())
                }
                "mathbb" -> argument().let { LETTER_SETS[it] ?: it }
                in PLAIN_ARGUMENT -> argument()
                "left", "right", "big", "Big", "bigg", "Bigg", "displaystyle", "limits", "nolimits" -> "".also { if (source.getOrNull(at) == '.') at++ }
                "begin", "end" -> "".also { argument() }
                else -> name
            }
        }

        private fun bracketed(value: String): String = if (value.length <= 1 || value.all { it.isDigit() || it == '.' } || value.all { it.isLetter() }) value else "($value)"
    }
}
