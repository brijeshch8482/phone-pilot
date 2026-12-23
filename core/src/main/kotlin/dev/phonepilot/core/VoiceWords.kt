package dev.phonepilot.core

/** Spoken phrases that the app handles itself. */
object VoiceWords {
    private val end = setOf(
        "stop listening", "stop voice mode", "turn off voice mode", "exit voice mode", "voice mode off", "voice mode band karo", "voice band karo",
        "वॉइस मोड बंद करो", "वॉइस मोड बंद कर दो", "वॉइस बंद करो", "वॉयस मोड बंद करो", "वॉयस मोड बंद कर दो", "वॉयस बंद करो", "सुनना बंद करो",
    )

    /** Only the exact phrase counts, so "stop listening to this song" is still a task. */
    fun endsVoiceMode(heard: String) = heard.trim().trimEnd('.', '।', '!').lowercase() in end
}
