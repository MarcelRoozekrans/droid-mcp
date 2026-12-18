package io.github.droidmcp.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlPolicyTest {
    @Test fun ordinaryLinksAreAllowed() {
        assertEquals(UrlDecision.ALLOW, urlDecision("https"))
        assertEquals(UrlDecision.ALLOW, urlDecision("http"))
        assertEquals(UrlDecision.ALLOW, urlDecision("geo"))
        assertEquals(UrlDecision.ALLOW, urlDecision("myapp"))
    }

    @Test fun linksThatLeaveThePhoneOrCostMoneyNeedConfirmation() {
        listOf("tel", "sms", "smsto", "mms", "mmsto", "mailto")
            .forEach { assertEquals("$it:", UrlDecision.CONFIRM, urlDecision(it)) }
    }

    @Test fun schemesWithArbitraryTargetsAreBlocked() {
        assertEquals(UrlDecision.BLOCK, urlDecision("intent"))
        assertEquals(UrlDecision.BLOCK, urlDecision("file"))
        assertEquals(UrlDecision.BLOCK, urlDecision("content"))
    }

    @Test fun schemeMatchingIsCaseInsensitive() {
        assertEquals(UrlDecision.CONFIRM, urlDecision("TEL"))
        assertEquals(UrlDecision.BLOCK, urlDecision("Intent"))
    }

    @Test fun aMissingSchemeIsReportedSeparately() {
        assertEquals(UrlDecision.NO_SCHEME, urlDecision(null))
        assertEquals(UrlDecision.NO_SCHEME, urlDecision(""))
    }
}
