package com.example.android_logininternet.portal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalAutofillTest {
    @Test fun allowsCampusAuthenticationAndCas() {
        listOf(
            "https://zz.xtu.edu.cn/portal/entry/pc/authenticate",
            "https://ZZ.XTU.EDU.CN:443/cas-sso/login?service=abc#login",
            "https://zz.xtu.edu.cn/pc/center?flowSessionId=123"
        ).forEach { assertTrue(it, PortalAutofill.isTrustedPage(it)) }
    }

    @Test fun rejectsOtherOriginsAndAmbiguousUrls() {
        listOf(null, "", "about:blank", "https://[", "http://zz.xtu.edu.cn/",
            "https://zz.xtu.edu.cn:444/", "https://zz.xtu.edu.cn.example.org/",
            "https://zz.xtu.edu.cn@example.org/", "https://user@zz.xtu.edu.cn/",
            "https://example.org/?next=https://zz.xtu.edu.cn/",
            "https://other.xtu.edu.cn/"
        ).forEach { assertFalse(it, PortalAutofill.isTrustedPage(it)) }
    }
}
