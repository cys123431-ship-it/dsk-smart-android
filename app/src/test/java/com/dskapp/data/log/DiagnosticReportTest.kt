package com.dskapp.data.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {

    @Test
    fun `redact removes github tokens and authorization values`() {
        val input = "ghp_abcdefghijklmnopqrstuvwxyz123456 " +
            "github_pat_11ABCDEFGHIJ_abcdefghijklmnopqrstuvwxyz0123456789 " +
            "Authorization: Bearer very-secret-value\nAuthorization: another-secret"

        val result = DiagnosticReport.redact(input)

        assertFalse(result.contains("ghp_"))
        assertFalse(result.contains("github_pat_"))
        assertFalse(result.contains("very-secret-value"))
        assertFalse(result.contains("another-secret"))
        assertTrue(result.contains("Authorization: ***"))
    }

    @Test
    fun `redact keeps error log secret rules`() {
        val result = DiagnosticReport.redact("key=abcdef123&token=secretvalue sk-abcdefghijklmno")

        assertFalse(result.contains("abcdef123"))
        assertFalse(result.contains("secretvalue"))
        assertFalse(result.contains("sk-abcdefghijklmno"))
        assertTrue(result.contains("key=***"))
        assertTrue(result.contains("token=***"))
    }

    @Test
    fun `redact removes email addresses and Korean mobile numbers`() {
        val input = "mail: person@example.com, 010-1234-5678, " +
            "011 123 4567, +82 10-9876-5432, 01012345678"

        val result = DiagnosticReport.redact(input)

        assertFalse(result.contains("person@example.com"))
        assertFalse(result.contains("010-1234-5678"))
        assertFalse(result.contains("011 123 4567"))
        assertFalse(result.contains("+82 10-9876-5432"))
        assertFalse(result.contains("01012345678"))
        assertEquals(5, result.split("(이메일)", "(전화번호)").size - 1)
    }

    @Test
    fun `redact removes valid IPv4 but leaves three-part versions`() {
        val result = DiagnosticReport.redact(
            "server 192.168.0.12, version 1.14.0, invalid 999.1.2.3"
        )

        assertTrue(result.contains("server (IP)"))
        assertTrue(result.contains("version 1.14.0"))
        assertTrue(result.contains("invalid 999.1.2.3"))
        assertFalse(result.contains("192.168.0.12"))
    }

    @Test
    fun `redact removes bracketed IPv6 and keeps following port`() {
        val result = DiagnosticReport.redact("address [2001:db8::1]:8080")

        assertEquals("address (IP):8080", result)
    }

    @Test
    fun `redact removes private hostnames but leaves localhost`() {
        val result = DiagnosticReport.redact(
            "phone.ts.net printer.office.local localhost localhost:8080 example.com"
        )

        assertFalse(result.contains("phone.ts.net"))
        assertFalse(result.contains("printer.office.local"))
        assertTrue(result.contains("(내 기기)"))
        assertTrue(result.contains("localhost"))
        assertTrue(result.contains("localhost:8080"))
        assertTrue(result.contains("example.com"))
    }

    @Test
    fun `build redacts every title and body and keeps section content`() {
        val report = DiagnosticReport.build(
            listOf(
                "서버 10.0.0.4" to "연결했습니다.",
                "오류" to "person@example.com\nAuthorization: secret-value",
            )
        )

        assertTrue(report.contains("== 서버 (IP) =="))
        assertTrue(report.contains("연결했습니다."))
        assertTrue(report.contains("== 오류 =="))
        assertTrue(report.contains("(이메일)"))
        assertFalse(report.contains("10.0.0.4"))
        assertFalse(report.contains("person@example.com"))
        assertFalse(report.contains("secret-value"))
    }

    @Test
    fun `redact removes bare IPv6 but keeps times and code names`() {
        assertEquals("to (IP) failed", DiagnosticReport.redact("to fd00::1234 failed"))
        assertEquals("to (IP) failed", DiagnosticReport.redact("to 2001:db8:0:0:0:0:0:1 failed"))
        assertEquals("at 12:34:56 in Foo::bar", DiagnosticReport.redact("at 12:34:56 in Foo::bar"))
    }
}
