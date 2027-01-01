package com.dskapp.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretGuardTest {

    @Test
    fun secretFileNamesAreRecognised() {
        assertTrue(SecretGuard.isSecretFile(".env"))
        assertTrue(SecretGuard.isSecretFile(".env.local"))
        assertFalse(SecretGuard.isSecretFile(".env.example"))
        assertTrue(SecretGuard.isSecretFile("app/keystore.properties"))
        assertTrue(SecretGuard.isSecretFile("id_rsa"))
        assertFalse(SecretGuard.isSecretFile("Main.kt"))
    }

    @Test
    fun findSecretRecognisesEveryKind() {
        assertEquals(
            "개인 키",
            SecretGuard.findSecret("-----BEGIN " + "RSA PRIVATE KEY" + "-----")
        )
        assertEquals(
            "GitHub 토큰",
            SecretGuard.findSecret("token " + "gh" + "p_" + "A".repeat(30))
        )
        assertEquals(
            "AWS 키",
            SecretGuard.findSecret("key " + "AKIA" + "A".repeat(16))
        )
        assertEquals(
            "Google 키",
            SecretGuard.findSecret("key " + "AIza" + "a".repeat(35))
        )
        assertEquals(
            "Slack 토큰",
            SecretGuard.findSecret("xox" + "b-" + "a".repeat(20))
        )
        assertEquals(
            "API 키",
            SecretGuard.findSecret("token " + "s" + "k-" + "a".repeat(24))
        )
        assertEquals(
            "비밀번호",
            SecretGuard.findSecret("pass" + "word = \"" + "x".repeat(12) + "\"")
        )
    }

    @Test
    fun ordinaryCodeIsNotASecret() {
        assertNull(SecretGuard.findSecret("val token = store.token(id)"))
        assertNull(SecretGuard.findSecret("password = \"\${env}\""))
    }

    @Test
    fun redactHidesTheValue() {
        val value = "x".repeat(16)
        val text = "pass" + "word = \"" + value + "\""
        val redacted = SecretGuard.redact(text)
        assertFalse(redacted.contains(value))
        assertTrue(redacted.contains("(비밀번호 숨김)"))
    }
}
