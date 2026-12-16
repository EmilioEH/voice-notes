package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.ai.Summarizer

/** How the language model is asked to name a suggested new folder. No Android parts, so it's unit tested. */
object FolderNaming {
    const val SYSTEM = "You sort a person's voice notes, recordings and saved articles into folders by subject."

    /** [items] are titles with a little of what each says; [taken] are the folder names already in use. */
    fun prompt(items: List<Pair<String, String>>, taken: List<String>): String = buildString {
        append("These items seem to be about the same subject:\n\n")
        items.take(FolderMatch.GROUP_MAX).forEachIndexed { i, (title, gist) ->
            append(i + 1).append(". ").append(title.trim())
            if (gist.isNotBlank()) append(": ").append(gist.trim())
            append('\n')
        }
        append("\nSuggest a name for a folder to keep them in: 1 to 3 words that name the shared subject, ")
        append("like a folder on a phone (for example Family, Sleep, Home repairs). ")
        if (taken.isNotEmpty()) append("Don't use any of these folder names, they exist already: ").append(taken.joinToString(", ")).append(". ")
        append("Reply with the name only.")
    }

    /** The model's reply as a folder name, or null when it isn't one (too long, vague, or taken). */
    fun tidy(raw: String, taken: List<String>): String? {
        var t = Summarizer.tidyTitle(Summarizer.cleanOutput(raw)) ?: return null
        t = t.replace(Regex("^(folder( name)?|name)\\s*:\\s*", RegexOption.IGNORE_CASE), "").trim().trimEnd('.', '!', ':')
        if (t.isEmpty() || t.length > 30 || t.split(Regex("\\s+")).size > 4) return null
        t = t.replaceFirstChar { it.uppercase() }
        if (FolderMatch.vagueName(t)) return null
        if (taken.any { it.equals(t, ignoreCase = true) }) return null
        return t
    }
}
