package io.github.droidmcp.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which labels trigger a confirmation prompt. Getting this wrong is the difference between an agent asking and acting. */
class SensitivePolicyTest {
    private val default = Prefs.regexFor(Prefs.DEFAULT_PATTERN)

    @Test fun englishVerbsMatch() {
        listOf("Send", "Send message", "Pay €12", "Buy now", "Delete chat", "Call Anna", "Post", "Publish", "Install", "Subscribe")
            .forEach { assertTrue("should match: $it", isSensitiveLabel(it, default)) }
    }

    @Test fun dutchVerbsMatch() {
        listOf("Verstuur", "Verzend", "Stuur", "Betaal", "Afrekenen", "Overmaken", "Verwijder", "Bel", "Plaats", "Publiceer")
            .forEach { assertTrue("should match: $it", isSensitiveLabel(it, default)) }
    }

    @Test fun ordinaryLabelsDoNotMatch() {
        listOf("Search", "Cancel", "Annuleren", "Settings", "Sender name", "Belangrijk", "Play", "New chat", "Back")
            .forEach { assertFalse("should not match: $it", isSensitiveLabel(it, default)) }
    }

    @Test fun matchingIgnoresCase() {
        assertTrue(isSensitiveLabel("SEND", default))
        assertTrue(isSensitiveLabel("vErStUuR", default))
    }

    @Test fun emptyAndBlankLabelsNeverMatch() {
        assertFalse(isSensitiveLabel(null, default))
        assertFalse(isSensitiveLabel("", default))
        assertFalse(isSensitiveLabel("   ", default))
    }

    @Test fun invalidOwnerPatternFallsBackToTheDefault() {
        val broken = Prefs.regexFor("([")
        assertTrue(isSensitiveLabel("Send", broken))
        assertFalse(isSensitiveLabel("Search", broken))
    }

    @Test fun ownerPatternReplacesTheDefaultInsteadOfExtendingIt() {
        val custom = Prefs.regexFor("confirm|akkoord")
        assertTrue(isSensitiveLabel("Confirm payment", custom))
        assertTrue(isSensitiveLabel("Akkoord", custom))
        assertFalse(isSensitiveLabel("Send", custom))
    }
}
