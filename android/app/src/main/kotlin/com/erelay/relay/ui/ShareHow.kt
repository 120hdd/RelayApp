package com.erelay.relay.ui

/** A field on the other device: what it is called there, and what goes in it. */
data class ShareRow(val label: String, val holds: Holds, val text: String = "") {
    /** [ON] is a switch over there; [ASK] is a line between fields, not one of them. */
    enum class Holds { ADDRESS, PORT, USER, PASSWORD, ON, ASK }
}

/** The name an HTTP client has to give: LANProxyUser in mobile/core/lanproxy.go. */
const val SHARE_USER = "relay"

/** What the Wi-Fi share asks of a password: enough that a café's Wi-Fi cannot guess it. */
fun sharePasswordProblem(p: String): String? = when {
    p.length < 6 -> "At least 6 characters."
    p.length > 64 -> "At most 64 characters."
    p.any { it.isWhitespace() } -> "No spaces."
    else -> null
}

/**
 * A password to be read out and typed on another phone: one case, and no
 * characters that pass for each other (0/o, 1/l/i).
 */
fun suggestSharePassword(): String {
    val abc = "abcdefghjkmnpqrstuvwxyz23456789"
    val r = java.security.SecureRandom()
    return String(CharArray(10) { abc[r.nextInt(abc.length)] })
}

private const val ASKED = "Then the browser asks, on the first page:"
private val LOGIN = arrayOf(ShareRow("Username", ShareRow.Holds.USER), ShareRow("Password", ShareRow.Holds.PASSWORD))

/**
 * What to do on the other device, in that device's own words, so nothing has
 * to be translated on the way. The desktop says the same (HOW in app.js).
 */
enum class ShareHow(val label: String, val path: List<String>, val rows: List<ShareRow>, val then: String) {
    IPHONE("iPhone",
        listOf("Settings", "Wi-Fi", "(i) beside this network", "Configure Proxy", "Manual"),
        listOf(ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT),
            ShareRow("Authentication", ShareRow.Holds.ON), *LOGIN),
        "Save, and it is through. When you stop sharing, set Configure Proxy back to Off: until then that " +
            "iPhone has no internet on this Wi-Fi."),
    ANDROID("Android",
        listOf("Settings", "Wi-Fi", "this network", "the pencil", "Advanced options", "Proxy", "Manual"),
        listOf(ShareRow("Proxy hostname", ShareRow.Holds.ADDRESS), ShareRow("Proxy port", ShareRow.Holds.PORT),
            ShareRow(ASKED, ShareRow.Holds.ASK), *LOGIN),
        "Android has no box for the password, so only browsers get through this way. For every app on that " +
            "phone, install Relay on it instead. The menu is worded a little differently from one make to the next."),
    WINDOWS("Windows",
        listOf("Settings", "Network & internet", "Proxy", "Manual proxy setup", "Set up"),
        listOf(ShareRow("Use a proxy server", ShareRow.Holds.ON), ShareRow("Proxy IP address", ShareRow.Holds.ADDRESS),
            ShareRow("Port", ShareRow.Holds.PORT), ShareRow(ASKED, ShareRow.Holds.ASK), *LOGIN),
        "When you stop sharing, turn Use a proxy server off again on that PC."),
    MAC("Mac",
        listOf("System Settings", "Wi-Fi", "Details beside this network", "Proxies"),
        listOf(ShareRow("Web proxy (HTTP)", ShareRow.Holds.ON), ShareRow("Secure web proxy (HTTPS)", ShareRow.Holds.ON),
            ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT),
            ShareRow("Proxy server requires password", ShareRow.Holds.ON), *LOGIN),
        "The same server, port and password go in both. Turn both off again when you stop sharing."),
    TELEGRAM("Telegram",
        listOf("Settings", "Data and Storage", "Proxy", "Add Proxy", "SOCKS5"),
        listOf(ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT), *LOGIN),
        "Any app with a proxy setting of its own takes the same four, as SOCKS5 or HTTP."),
}
