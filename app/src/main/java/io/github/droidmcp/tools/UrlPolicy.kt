package io.github.droidmcp.tools

/** What `open_url` may do with a URI's scheme. */
internal enum class UrlDecision { ALLOW, CONFIRM, BLOCK, NO_SCHEME }

/**
 * Scheme policy for `open_url`. `intent:`, `file:` and `content:` can reach arbitrary components or
 * local files, so they are refused; `tel:`, `sms:` and `mailto:` leave the phone or cost money, so
 * they need the owner's OK.
 */
internal fun urlDecision(scheme: String?): UrlDecision = when (scheme?.lowercase()) {
    null, "" -> UrlDecision.NO_SCHEME
    "intent", "file", "content" -> UrlDecision.BLOCK
    "tel", "sms", "smsto", "mms", "mmsto", "mailto" -> UrlDecision.CONFIRM
    else -> UrlDecision.ALLOW
}
