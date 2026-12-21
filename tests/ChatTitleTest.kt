package com.pocketnas

// Compile with ChatTitle.kt and run the resulting jar. No Android framework is needed.
fun main() {
    val whatsapp = "com.whatsapp"
    val instagram = "com.instagram.android"
    val snapchat = "com.snapchat.android"
    check(ChatTitle.resolve(whatsapp, "\u200eRaju (2 messages)", "") == "Raju")
    check(ChatTitle.resolve(whatsapp, " Raju (3 new messages) ", "") == "Raju")
    check(ChatTitle.resolve(whatsapp, "Team (East)", "") == "Team (East)")
    check(ChatTitle.resolve(instagram, "[my_account] Raju", "") == "Raju")
    check(ChatTitle.resolve(instagram, "Ravi", "") == "Ravi")
    check(ChatTitle.resolve(snapchat, "New Snap from Raju", "") == "Raju")
    check(ChatTitle.resolve(snapchat, "Snapchat", "New Chat from Raju") == "Raju")
    check(ChatTitle.resolve(snapchat, "New message from Ravi", "") == "Ravi")
    check(ChatTitle.resolve(whatsapp, "", "Hidden preview") == "Notification")
    println("Conversation title checks passed")
}
