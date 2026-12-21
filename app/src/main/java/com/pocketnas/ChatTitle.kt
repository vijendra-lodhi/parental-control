package com.pocketnas

/** Remove display decorations without splitting real contact names or group titles on punctuation. */
internal object ChatTitle {
    private val count = Regex("""\s*\(\d+\s+(?:new\s+)?messages?\)$""", RegexOption.IGNORE_CASE)
    private val marks = Regex("""[\u200e\u200f\u202a-\u202e\u2066-\u2069]""")
    private val snap = Regex("""(?:new\s+)?(?:snap|chat|message) from (.+)""", RegexOption.IGNORE_CASE)
    private val account = Regex("""^\[[^\]]+]\s+""")

    fun resolve(pkg: String, raw: String, text: String): String {
        val title = raw.replace(marks, "").trim().replace(count, "").trim()
        val sender = when (pkg) {
            "com.instagram.android" -> title.replace(account, "")
            "com.snapchat.android" -> {
                val candidate = if (title.isBlank() || title.equals("Snapchat", true)) text else title
                snap.matchEntire(candidate)?.groupValues?.get(1) ?: title
            }
            else -> title
        }
        return sender.trim().ifBlank { "Notification" }
    }
}
