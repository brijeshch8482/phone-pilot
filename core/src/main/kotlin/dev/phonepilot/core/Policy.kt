package dev.phonepilot.core

sealed interface Decision {
    data object Allow : Decision
    data class Ask(val question: String) : Decision
    data class Deny(val reason: String) : Decision
}

/**
 * Safety rules. They run in the app, not in the prompt, so text on a screen
 * cannot talk the model out of them.
 */
class Policy(
    private val ownPackage: String,
    private val userBlocked: () -> Set<String> = { emptySet() },
    private val confirmEverything: () -> Boolean = { false },
) {
    fun isBlocked(pkg: String, name: String = "") = isAlwaysBlocked(pkg, name) || pkg.lowercase() in userBlocked()

    /** Blocked by the built-in rules, whatever the user's own list says. */
    fun isAlwaysBlocked(pkg: String, name: String = ""): Boolean {
        val p = pkg.lowercase()
        return p == ownPackage || p in blockedPackages || blockedNames.containsMatchIn(name) ||
            p.split('.', '_').any { part -> blockedParts.any { part.contains(it) } || part in blockedExactParts }
    }

    fun app(pkg: String, name: String = ""): Decision =
        if (isBlocked(pkg, name)) Decision.Deny("$pkg is blocked: Phone Pilot never reads or controls banking, payment, password, settings or terminal apps.")
        else Decision.Allow

    /** Checks the open app and, in a browser, the address of the open page. */
    fun screen(screen: Screen): Decision {
        val base = app(screen.packageName, screen.appName)
        if (base != Decision.Allow) return base
        val address = screen.elements.firstOrNull { e -> addressFields.any { e.viewId.endsWith(it) } }?.label ?: return Decision.Allow
        val host = address.trim().substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
        // Without a dot it is a search, not an address.
        return if ('.' in host && ' ' !in host && moneySites.containsMatchIn(host)) {
            Decision.Deny("The page $host is blocked: Phone Pilot never reads or controls banking and payment pages.")
        } else Decision.Allow
    }

    fun tap(screen: Screen, target: Element?): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        val where = screen.appName
        if (target == null) return Decision.Ask("$where: tap a spot with no known button?")
        val label = Redactor.redact(target.label).take(80)
        if (target.editable) return if (confirmEverything()) Decision.Ask("$where: tap \"$label\"?") else Decision.Allow
        val id = target.viewId.substringAfterLast('/')
        if (label.isBlank() && id.isBlank()) return Decision.Ask("$where: tap a button that has no name?")
        val risky = isRisky(target.label) || isRisky(id.replace('_', ' ').replace(camel, " "))
        return if (risky || confirmEverything()) Decision.Ask("$where: tap \"${label.ifBlank { id }}\"?") else Decision.Allow
    }

    fun type(screen: Screen, target: Element?, text: String): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        if (target?.password == true) return Decision.Deny("Password fields must be filled in by the user.")
        return if (confirmEverything()) Decision.Ask("${screen.appName}: type \"${text.take(120)}\"?") else Decision.Allow
    }

    /** Enter submits a form or sends a message unless the field is clearly for searching. */
    fun enter(screen: Screen): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        val field = screen.focusedField()
        val hint = "${field?.viewId?.substringAfterLast('/')} ${field?.role}".lowercase()
        val isSearch = field != null && ("search" in hint || "url" in hint || "query" in hint)
        return if (isSearch && !confirmEverything()) Decision.Allow
        else Decision.Ask("${screen.appName}: press Enter? This may send or submit.")
    }

    private fun isRisky(text: String) = riskyWords.containsMatchIn(text)

    companion object {
        private val camel = Regex("(?<=[a-z])(?=[A-Z])")

        private val blockedPackages = setOf(
            "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
            "com.google.android.apps.walletnfcrel",
            "net.one97.paytm",
            "com.phonepe.app",
            "in.org.npci.upiapp",
            "com.dreamplug.androidapp", // CRED
            "com.mobikwik_new",
            "com.naviapp",
            "com.fampay.in",
            "com.csam.icici.bank.imobile",
            "com.sbi.lotusintouch",
            "com.sbi.upi",
            "com.msf.kbank.mobile",
            "com.axis.mobile",
            "com.zerodha.kite3",
            "com.nextbillion.groww",
            "com.paypal.android.p2pmobile",
            "in.amazon.mshop.android.shopping", // Amazon Pay is part of the shopping app
            "com.amazon.mshop.android.shopping",
            "com.freecharge.android",
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "com.onepassword.android",
            "com.google.android.apps.authenticator2",
            "com.azure.authenticator",
            "com.authy.authy",
            "com.android.settings",
            "com.android.vending", // Play Store: installs and purchases
            "com.termux",
            "com.android.shell",
        )
        private val blockedParts = listOf(
            "bank", "wallet", "paytm", "phonepe", "authenticator", "packageinstaller", "permissioncontroller",
            "password", "bitwarden", "lastpass", "keepass", "dashlane", "securitycenter", "termux", "netbanking",
        )
        private val blockedExactParts = setOf("upi", "bhim", "yono", "imobile", "hdfc", "icici", "sbi", "kotak", "axis", "pnb", "settings")

        /** Catches payment and bank apps whose package name says nothing. */
        private val blockedNames = Regex(
            "\\b(bank|banking|netbanking|upi|bhim|yono|wallet|paytm|phonepe|bharatpe|mobikwik|freecharge|cred|" +
                "loan|loans|credit card|trading|demat|mutual funds?|authenticator|password manager)\\b|pay\\b|\\bpayments?\\b|बैंक|भुगतान|पेमेंट",
            RegexOption.IGNORE_CASE,
        )

        private val addressFields = listOf(
            ":id/url_bar", // Chrome, Brave, Edge
            ":id/location_bar_edit_text", // Samsung Internet
            ":id/mozac_browser_toolbar_url_view", // Firefox
            ":id/url_field", // Opera
            ":id/omnibarTextInput", // DuckDuckGo
        )

        private val moneySites = Regex(
            "bank|paytm|phonepe|razorpay|billdesk|ccavenue|cashfree|payu|paypal|stripe|juspay|bhim|npci|mobikwik|freecharge|instamojo|" +
                "(^|[.-])(pay|payments?|checkout|upi|sbi|onlinesbi|hdfc|icici|axis|kotak|pnb|yono|wallet|cred|zerodha|groww)([.-]|\$)",
        )

        private val riskyWords = Regex(
            "\\b(send|post|publish|share|reply|submit|comment|delete|remove|erase|clear|discard|uninstall|install|" +
                "pay|payment|buy|purchase|order|checkout|subscribe|donate|transfer|recharge|book|" +
                "call|dial|video call|voice call|allow|grant|accept|agree|confirm|authorize|continue|proceed|ok|yes|" +
                "log ?out|sign ?out|log ?in|sign ?in|block|report|unfriend|leave|download|save|follow|invite|add)\\b|" +
                "भेज|हटा|मिटा|डिलीट|डिलिट|खरीद|ख़रीद|पेमेंट|भुगतान|ऑर्डर|कॉल|अनुमति|सेंड|पोस्ट|शेयर|इंस्टॉल|सबमिट|स्वीकार|ठीक है|जारी रखें|लॉग",
            RegexOption.IGNORE_CASE,
        )
    }
}
