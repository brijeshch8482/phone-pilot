package dev.phonepilot.app

import dev.phonepilot.core.Approval
import dev.phonepilot.core.AskKind

/** Words a question the way a person would ask it, short enough to be spoken. */
fun approvalText(a: Approval, hindi: Boolean): String {
    val message = a.message.replace('\n', ' ').let { if (it.length > 160) it.take(160) + "…" else it }
    val label = a.label.take(60)
    return if (hindi) {
        val to = if (a.to.isNotBlank()) "${a.to} को " else ""
        val quoted = if (message.isNotBlank()) "“$message” " else ""
        when (a.kind) {
            AskKind.SEND -> "${a.app}: $to${quoted}भेजूँ?"
            AskKind.ENTER -> "${a.app}: $to${quoted}भेजूँ? मैं Enter दबाऊँगा।"
            AskKind.POST -> "${a.app}: ${quoted}पोस्ट या शेयर करूँ? बटन: “$label”"
            AskKind.CALL -> "${a.app}: ${to}कॉल करूँ? बटन: “$label”"
            AskKind.DELETE -> "${a.app}: हटा दूँ? बटन: “$label”"
            AskKind.BUY -> "${a.app}: इसमें पैसे लग सकते हैं। “$label” दबाऊँ?"
            AskKind.TYPE -> "${a.app}: “$label” लिखूँ?"
            AskKind.SURFACE -> "${a.app}: इसके बटन मैं पढ़ नहीं सकता। इस काम के लिए जहाँ ज़रूरी हो वहाँ दबाऊँ?"
            AskKind.MOVE -> if (label.isBlank()) "${a.app}: स्क्रीन पर उँगली चलाऊँ?" else "${a.app}: “$label” को स्लाइड करूँ?"
            AskKind.UNNAMED -> "${a.app}: बिना नाम वाला बटन दबाऊँ?"
            AskKind.OTHER -> "${a.app}: “$label” दबाऊँ?"
        }
    } else {
        val to = if (a.to.isNotBlank()) " to ${a.to}" else ""
        val quoted = if (message.isNotBlank()) " “$message”" else ""
        when (a.kind) {
            AskKind.SEND -> "${a.app}: shall I send$quoted$to?"
            AskKind.ENTER -> "${a.app}: shall I press Enter? It may send$quoted$to."
            AskKind.POST -> "${a.app}: shall I post or share$quoted? Button: “$label”"
            AskKind.CALL -> "${a.app}: shall I call${if (a.to.isNotBlank()) " ${a.to}" else ""}? Button: “$label”"
            AskKind.DELETE -> "${a.app}: shall I delete it? Button: “$label”"
            AskKind.BUY -> "${a.app}: this may cost money. Shall I tap “$label”?"
            AskKind.TYPE -> "${a.app}: shall I type “$label”?"
            AskKind.SURFACE -> "${a.app}: I can't read its buttons. Shall I tap where needed for this task?"
            AskKind.MOVE -> if (label.isBlank()) "${a.app}: shall I move a finger across the screen?" else "${a.app}: shall I slide “$label”?"
            AskKind.UNNAMED -> "${a.app}: shall I tap a button that has no name?"
            AskKind.OTHER -> "${a.app}: shall I tap “$label”?"
        }
    }
}
