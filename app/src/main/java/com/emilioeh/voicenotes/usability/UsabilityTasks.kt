package com.emilioeh.voicenotes.usability

/** A feature is one thing the app does. A flow is a real path that uses several features in a row. */
enum class ItemKind(val label: String) { FEATURE("Feature"), FLOW("Flow") }

/**
 * One thing to review in a usability test, written the way a person would be asked it:
 * the goal, not the buttons. [doneWhen] says what counts as finished, so the person knows when to stop.
 */
data class UsabilityTask(
    val id: String,
    val kind: ItemKind,
    val title: String,
    val prompt: String,
    val doneWhen: String,
    /** For a flow: the features it goes through, by id. */
    val uses: List<String> = emptyList(),
    /** Start from the home screen, so every attempt begins in the same place. */
    val startAtHome: Boolean = true,
)

object UsabilityTasks {

    private fun feature(id: String, title: String, prompt: String, doneWhen: String, startAtHome: Boolean = true) =
        UsabilityTask(id, ItemKind.FEATURE, title, prompt, doneWhen, startAtHome = startAtHome)

    private fun flow(id: String, title: String, prompt: String, doneWhen: String, uses: List<String>, startAtHome: Boolean = true) =
        UsabilityTask(id, ItemKind.FLOW, title, prompt, doneWhen, uses, startAtHome)

    val features: List<UsabilityTask> = listOf(
        feature("record", "Record a note",
            "Record about 20 seconds of talking, then stop and save it.",
            "The new note is open on your screen."),
        feature("mark", "Mark a moment while recording",
            "Start a recording and mark one moment while it records. Then stop and save.",
            "The note shows your marked moment."),
        feature("quick-record", "Record without opening the app",
            "Start a recording from outside the app: the home screen widget, the quick settings tile, or a long press on the app icon. Stop it however you like.",
            "A recording started without you opening Voice Notes first.", startAtHome = false),
        feature("import", "Bring in an audio file",
            "Bring an audio file that's already on your phone into Voice Notes (any voice memo or song works).",
            "The file shows up as a note in the app."),
        feature("make-notes", "Make notes from a recording",
            "Pick a note that has no transcript yet (an imported file works) and get its transcript and summary made.",
            "The note shows a transcript and a summary."),
        feature("gist", "Get the gist of a note",
            "Open a note and find out what it was about, who talked, and how long it was.",
            "You could say those three things out loud."),
        feature("player", "Play, pause and skip",
            "Open a note, play it, skip ahead 10 seconds, go back 10 seconds, then pause.",
            "The audio is paused after you skipped both ways."),
        feature("jump-mark", "Play from a marked moment",
            "Open a note with a marked moment and play it from that moment.",
            "You hear the audio from the marked moment."),
        feature("follow", "Follow the transcript while it plays",
            "Play a note and have the transcript keep up with the audio as you listen.",
            "The transcript moves along with what you hear."),
        feature("edit", "Fix a word in the transcript",
            "In any note, find a word the transcript got wrong (or any word) and change it. Keep your change.",
            "Your edit is saved and shows in the transcript."),
        feature("find-speakers", "Find who said what",
            "In a note with more than one voice, get the app to work out who said each part.",
            "The transcript shows different speakers."),
        feature("speaker-name", "Give a speaker a real name",
            "In a note where more than one person talks, change Speaker 1 to that person's real name.",
            "The name shows in the transcript instead of Speaker 1."),
        feature("agreements", "Find what was agreed",
            "Pick a meeting or call and find what was agreed, who agreed to it, and by when.",
            "You could repeat one agreement with its who and when."),
        feature("todos", "See everything still to do",
            "See everything still to do across all your notes, then mark one item as done.",
            "One item is ticked off."),
        feature("ask", "Ask a question about a note",
            "Open a note and ask the app a question about what was said in it.",
            "You got an answer to your question."),
        feature("redo", "Make a summary again",
            "In a note that already has a summary, get a new summary made.",
            "A new summary shows in the note."),
        feature("search", "Search all recordings",
            "Think of a word someone said in one of your notes. Find that note by searching for the word, and open it.",
            "The right note is open."),
        feature("folders", "Put a note in a folder",
            "Make a folder called Test and move one note into it.",
            "The note shows inside the Test folder."),
        feature("share", "Share a note as text",
            "Find how to share a note's summary and transcript as a text file. You can back out of the share screen without sending anything.",
            "You reached the share screen for the text file."),
        feature("delete", "Delete a note",
            "Delete a note you don't need (the Test recordings work).",
            "The note is gone from the list."),
        feature("unfold", "Keep listening while you unfold",
            "Play a note, then fold or unfold your phone (or turn it sideways) while it plays.",
            "The note is still playing from the same spot."),
        feature("dark", "Use the app in dark mode",
            "Switch your phone to dark mode, look around the app, then switch back to light mode.",
            "You've seen the app in both looks.", startAtHome = false),
        feature("models", "Check which models write your notes",
            "Find which speech model and which summary model the app uses, and where you would change them.",
            "You could name both models."),
        feature("storage", "Keep a copy of recordings in a folder",
            "Find where to have the app keep a copy of every recording in a folder you choose. You don't have to pick one.",
            "You found the setting."),
    )

    val flows: List<UsabilityTask> = listOf(
        flow("flow-meeting", "Capture a meeting and see what's next",
            "Pretend a short meeting is starting. Record it, mark the moment someone makes a decision, stop, then find what you need to do next.",
            "You can see the to-dos from that recording.",
            listOf("record", "mark", "make-notes", "gist", "todos")),
        flow("flow-call", "Check what was agreed on a call, and with whom",
            "Open a call or meeting with two people, give both speakers their real names, then find what each person agreed to.",
            "You could say who agreed to what, by name.",
            listOf("gist", "find-speakers", "speaker-name", "agreements")),
        flow("flow-recall", "Find what someone promised",
            "Think of something someone said they'd do in one of your notes. Find the note by searching, then play the exact moment they said it.",
            "You hear the moment they said it.",
            listOf("search", "gist", "follow", "player")),
        flow("flow-old-recording", "Bring in an old recording and file it",
            "Bring in an audio file from your phone, get notes made from it, and put it in a folder.",
            "The new note has a summary and sits in a folder.",
            listOf("import", "make-notes", "folders")),
        flow("flow-quick", "Grab a thought on the go, then come back to it",
            "Without opening the app first, record a 10 second idea. Later, open the app and find what you said.",
            "You can read your idea in the app.",
            listOf("quick-record", "make-notes", "gist"), startAtHome = false),
        flow("flow-clear-todos", "Work through your to-dos",
            "Go to everything still to do, open the note behind one item to check the context, then tick that item off.",
            "The item is ticked and you've seen where it came from.",
            listOf("todos", "gist", "jump-mark")),
        flow("flow-fix-share", "Clean up a note and pass it on",
            "Pick a note, fix a word in its transcript, name a speaker, then get to the screen that shares it as a text file. Back out without sending.",
            "You reached the share screen after making both fixes.",
            listOf("edit", "speaker-name", "share")),
        flow("flow-listen", "Listen to a note on the go",
            "Play a note, unfold or fold your phone while it plays, then jump to a marked moment.",
            "The audio kept playing and you heard the marked moment.",
            listOf("player", "unfold", "jump-mark")),
    )

    val all: List<UsabilityTask> = features + flows

    fun byId(id: String): UsabilityTask? = all.firstOrNull { it.id == id }

    /** Flows that go through a feature. */
    fun flowsUsing(featureId: String): List<UsabilityTask> = flows.filter { featureId in it.uses }

    /** Single Ease Question, asked after every task (1 to 7). */
    const val SEQ_QUESTION = "Overall, how difficult or easy was this task?"

    /** System Usability Scale, the standard ten statements with "app" for "system" (1 to 5). */
    val susStatements: List<String> = listOf(
        "I think that I would like to use this app frequently.",
        "I found the app unnecessarily complex.",
        "I thought the app was easy to use.",
        "I think that I would need the support of a technical person to be able to use this app.",
        "I found the various functions in this app were well integrated.",
        "I thought there was too much inconsistency in this app.",
        "I would imagine that most people would learn to use this app very quickly.",
        "I found the app very cumbersome to use.",
        "I felt very confident using the app.",
        "I needed to learn a lot of things before I could get going with this app.",
    )
}
