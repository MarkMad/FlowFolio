package com.flowfolio.feature.reader

import java.util.Locale

/**
 * A voice of the phone's speech engine as the voice picker shows it (ADR-0059), with the engine's own name alongside
 * the language, what the picker calls it within that language, and whether it is online.
 */
internal data class NarratorVoice(
    /** The engine's own name, which is what is saved and set. */
    val name: String,
    /** The language and country: "English (Australia)". */
    val language: String,
    /**
     * What the picker calls the voice within its language: its number ("2", shown as "Voice 2") when [numbered], the
     * same for its online and offline forms; otherwise its own name ("Captain Silas Blackwater").
     */
    val label: String,
    /** True when it needs a connection. */
    val online: Boolean,
    /** True when [label] is a number rather than a name. */
    val numbered: Boolean = true
)

/** What the picker calls a voice: a number when [numbered], else the voice's own name. */
internal data class VoiceLabel(val text: String, val numbered: Boolean)

internal object NarratorVoices {
    /**
     * The voices worth offering from [all]: those in [languages] (the phone's languages, its own country first),
     * each language's voices labelled by [labels], and the online and offline forms of one voice side by side.
     */
    fun of(all: List<android.speech.tts.Voice>, languages: List<Locale>): List<NarratorVoice> {
        val wanted = languages.map { it.language }.distinct()
        val kept = all.filter { it.locale.language in wanted }

        // The phone's own language and country first ("English (United States)" for an American phone), then the
        // same language elsewhere, alphabetically.
        fun rank(locale: Locale): Int {
            val exact = languages.indexOfFirst { it.language == locale.language && it.country == locale.country }
            return if (exact >= 0) exact else languages.size + wanted.indexOf(locale.language)
        }
        return kept.groupBy { it.locale }
            .toSortedMap(compareBy<Locale>({ rank(it) }, { languageName(it) }))
            .flatMap { (locale, voices) ->
                val codes = voices.map { codeOf(it.name) }.distinct().sorted()
                val labels = labels(voices.map { it.name })
                voices.sortedWith(compareBy({ codes.indexOf(codeOf(it.name)) }, { it.isNetworkConnectionRequired }))
                    .map { v ->
                        val label = labels.getValue(v.name)
                        NarratorVoice(
                            name = v.name,
                            language = languageName(locale),
                            label = label.text,
                            online = v.isNetworkConnectionRequired,
                            numbered = label.numbered
                        )
                    }
            }
    }

    /**
     * Labels for one language's voices, by engine name. Google's engine names its voices by codes
     * ("en-us-x-iob-network"), which mean nothing to a reader, so those are numbered in the order of their codes, a
     * voice keeping its number from one day to the next. Other engines give their voices names
     * ("pocket-en-captain_silas_blackwater"), shown without what the language's names all share ("Captain Silas
     * Blackwater").
     */
    internal fun labels(names: List<String>): Map<String, VoiceLabel> {
        val coded = names.filter { codeOf(it) != it }.toSet()
        val codes = coded.map(::codeOf).distinct().sorted()
        val shared = sharedPrefix(names.filter { it !in coded })
        return names.associateWith { name ->
            if (name in coded) {
                VoiceLabel("${codes.indexOf(codeOf(name)) + 1}", numbered = true)
            } else {
                VoiceLabel(readable(name.removePrefix(shared)).ifEmpty { name }, numbered = false)
            }
        }
    }

    /**
     * What every one of [names] starts with, up to and including a separator: "pocket-en-" for "pocket-en-alder" and
     * "pocket-en-ivy"; for one name, everything up to its last "-".
     */
    private fun sharedPrefix(names: List<String>): String {
        val prefix = when (names.size) {
            0 -> return ""
            1 -> names[0]
            else -> names.reduce { a, b -> a.commonPrefixWith(b) }
        }
        val cut = prefix.dropLast(if (names.size == 1) 1 else 0).lastIndexOfAny(charArrayOf('-', '_'))
        return if (cut < 0) "" else prefix.substring(0, cut + 1)
    }

    /** "captain_silas_blackwater" as "Captain Silas Blackwater", "grub_the_ogre" as "Grub the Ogre". */
    private fun readable(part: String): String = part.split('-', '_').filter { it.isNotEmpty() }
        .mapIndexed { i, word ->
            if (i > 0 && word in JOINING) word else word.replaceFirstChar { it.titlecase(Locale.getDefault()) }
        }
        .joinToString(" ")

    /** Words a name keeps in lower case after its first word. */
    private val JOINING = setOf("a", "an", "and", "of", "the")

    /** "English (Australia)", in the phone's own language. */
    private fun languageName(locale: Locale): String =
        locale.getDisplayName(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    /**
     * The part of an engine's voice name that tells one voice from another: "aub" in "en-au-x-aub-network", the
     * whole name otherwise ("en-AU-language", the engine's default voice for the language, sorts first as "").
     */
    internal fun codeOf(name: String): String {
        val parts = name.split('-')
        val x = parts.indexOf("x")
        return when {
            x >= 0 && x + 1 < parts.size -> parts[x + 1]
            name.endsWith("-language") -> ""
            else -> name
        }
    }
}
