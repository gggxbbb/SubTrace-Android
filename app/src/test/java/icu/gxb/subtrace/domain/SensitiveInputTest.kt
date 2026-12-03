package icu.gxb.subtrace.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveInputTest {
    @Test
    fun recognizesCredentialsInEditableTextAndLinks() {
        assertTrue(containsSuspectedCredential("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(containsSuspectedCredential("https://account:secret42@example.com"))
        assertTrue(containsSuspectedCredential("https://example.com/?access_token=alpha42-beta42"))
        assertTrue(containsSuspectedCredential("Authorization: Bearer opaque-test-value"))
        assertTrue(containsSuspectedCredential("https://opaque-test-value@example.com"))
        assertTrue(containsSuspectedCredential("https://rates.example/rates/{base}?key=exampleCredential42"))
        assertTrue(containsSuspectedCredential("example-secret-42", "API 密钥"))
        assertFalse(containsSuspectedCredential("https://example.com/control?region=hk"))
        assertFalse(containsSuspectedCredential("请定期更换 API 密钥"))
        assertFalse(containsSuspectedCredential("-----BEGIN PUBLIC KEY-----"))
        assertFalse(containsSuspectedCredential("ssh://git@example.com"))
        assertFalse(containsSuspectedCredential("配置项 key=region"))
    }

    @Test
    fun scansAuthorizationWithinDescriptionsAndEveryQueryParameter() {
        assertTrue(containsSuspectedCredential("新建订阅 Authorization: Bearer opaque-test-value"))
        assertTrue(containsSuspectedCredential("https://rates.example/rates/{base}?key=placeholder&sig=exampleCredential42"))
        assertFalse(containsSuspectedCredential("https://rates.example/rates/{base}?key=placeholder&sig={signature}"))
        assertFalse(containsSuspectedCredential("https://rates.example/#?sig=help-section"))
    }
}
