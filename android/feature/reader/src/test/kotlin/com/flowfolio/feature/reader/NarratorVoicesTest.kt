package com.flowfolio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class NarratorVoicesTest {
    @Test
    fun `an engine's voice name gives its code`() {
        assertEquals("aub", NarratorVoices.codeOf("en-au-x-aub-network"))
        assertEquals("", NarratorVoices.codeOf("en-AU-language"))
    }

    @Test
    fun `voices named by codes are numbered by their codes`() {
        val labels = NarratorVoices.labels(
            listOf("en-us-x-iom-network", "en-us-x-iob-local", "en-US-language", "en-us-x-iob-network")
        )
        assertEquals(VoiceLabel("1", numbered = true), labels["en-US-language"])
        assertEquals(VoiceLabel("2", numbered = true), labels["en-us-x-iob-local"])
        assertEquals(VoiceLabel("2", numbered = true), labels["en-us-x-iob-network"])
        assertEquals(VoiceLabel("3", numbered = true), labels["en-us-x-iom-network"])
    }

    @Test
    fun `voices with names are called by them, without what the language's names share`() {
        val labels = NarratorVoices.labels(
            listOf("pocket-en-alder", "pocket-en-captain_silas_blackwater", "pocket-en-jessica")
        )
        assertEquals(VoiceLabel("Alder", numbered = false), labels["pocket-en-alder"])
        assertEquals(
            VoiceLabel("Captain Silas Blackwater", numbered = false),
            labels["pocket-en-captain_silas_blackwater"]
        )
        assertEquals(VoiceLabel("Jessica", numbered = false), labels["pocket-en-jessica"])
    }

    @Test
    fun `joining words stay in lower case inside a name`() {
        val labels = NarratorVoices.labels(listOf("pocket-en-grub_the_ogre", "pocket-en-the_narrator"))
        assertEquals("Grub the Ogre", labels.getValue("pocket-en-grub_the_ogre").text)
        assertEquals("The Narrator", labels.getValue("pocket-en-the_narrator").text)
    }

    @Test
    fun `a shared start is cut only at a separator`() {
        val labels = NarratorVoices.labels(listOf("pocket-en-james", "pocket-en-jane"))
        assertEquals("James", labels.getValue("pocket-en-james").text)
        assertEquals("Jane", labels.getValue("pocket-en-jane").text)
    }

    @Test
    fun `a language's only named voice keeps the last part of its name`() {
        assertEquals("Jessica", NarratorVoices.labels(listOf("pocket-en-jessica")).getValue("pocket-en-jessica").text)
        assertEquals("Narrator", NarratorVoices.labels(listOf("Narrator")).getValue("Narrator").text)
    }
}
