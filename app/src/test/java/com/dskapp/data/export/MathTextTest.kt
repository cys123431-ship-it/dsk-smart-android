package com.dskapp.data.export

import org.junit.Assert.assertEquals
import org.junit.Test

class MathTextTest {

    @Test
    fun commonFormulasBecomeReadable() {
        assertEquals("x² + y² = z²", MathText.convert("x^2 + y^2 = z^2"))
        assertEquals("a₁₂", MathText.convert("a_{12}"))
        assertEquals("1/2", MathText.convert("\\frac{1}{2}"))
        assertEquals("(a+b)/(c-d)", MathText.convert("\\frac{a+b}{c-d}"))
        assertEquals("x = (-b ± √(b²-4ac))/(2a)", MathText.convert("x = \\frac{-b \\pm \\sqrt{b^2-4ac}}{2a}"))
        assertEquals("∛8", MathText.convert("\\sqrt[3]{8}"))
        assertEquals("∑ᵢ₌₁ⁿ i", MathText.convert("\\sum_{i=1}^{n} i"))
        assertEquals("α ≤ β → ∞", MathText.convert("\\alpha \\leq \\beta \\to \\infty"))
        assertEquals("속도 = 거리/시간", MathText.convert("\\text{속도} = \\frac{\\text{거리}}{\\text{시간}}"))
        assertEquals("90°", MathText.convert("90^\\circ"))
        assertEquals("x ∈ ℝ", MathText.convert("x \\in \\mathbb{R}"))
        assertEquals("(a/b)", MathText.convert("\\left( \\frac{a}{b} \\right)").replace(" ", ""))
        assertEquals("e^(iπ)", MathText.convert("e^{i\\pi}"))
    }

    @Test
    fun onlyFormulasInATextAreChanged() {
        assertEquals("넓이는 πr² 입니다.", MathText.inText("넓이는 $\\pi r^2$ 입니다.").replace("π r", "πr"))
        assertEquals("값 x²", MathText.inText("값 \\(x^2\\)"))
        assertEquals("E = mc²", MathText.inText("$\$E = mc^2$$"))
    }

    @Test
    fun pricesShellVariablesAndCodeStay() {
        for (text in listOf("$5 에서 $10 사이", "가격은 $5, 배송은 $3 입니다", "`echo \$HOME \$PATH`", "환경변수 \$HOME 을 봅니다", "a_b 와 x^2 는 그대로", "`\$x^2\$`")) {
            assertEquals(text, MathText.inText(text))
        }
    }

    @Test
    fun brokenFormulasDoNotThrow() {
        for (text in listOf("\\frac{1", "\\", "{{{", "}}}", "x^", "\\sqrt[3", "_", "\\begin{matrix} a & b \\\\ c \\end{matrix}")) MathText.convert(text)
    }
}
