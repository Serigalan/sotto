// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    private fun links(text: String) = findLinks(text).map { text.substring(it.start, it.end) }

    @Test fun linksEndWhereTheSentenceGoesOn() {
        assertEquals(listOf("https://example.org/a?b=c"), links("Sieh mal: https://example.org/a?b=c."))
        assertEquals(listOf("https://de.wikipedia.org/wiki/Kompakt_(Telefon)"), links("(https://de.wikipedia.org/wiki/Kompakt_(Telefon))"))
        assertEquals(listOf("www.example.org", "http://example.com"), links("www.example.org, http://example.com!"))
        assertEquals("https://www.example.org", findLinks("www.example.org").single().url)
        assertEquals(emptyList<String>(), links("Kein Link: example, https://, ada@example.org"))
    }

    @Test fun aCallIsFoundInItsLink() {
        assertEquals("https://signal.link/call/#key=crbn-mxzp", findCallLink("Komm dazu: https://signal.link/call/#key=crbn-mxzp."))
        assertNull(findCallLink("https://signal.link/call/ und https://signal.group/#abc"))
        assertNull(findCallLink("Ruf an"))
    }

    @Test fun placesAreFoundInTheLinksOfMaps() {
        val berlin = Place(52.52, 13.405)
        for (link in listOf(
            "Hier: https://www.openstreetmap.org/?mlat=52.52&mlon=13.405#map=17/52.52/13.405", "https://www.openstreetmap.org/#map=12/52.52/13.405",
            "https://maps.google.com/maps?q=52.52%2C13.405", "https://www.google.de/maps/@52.52,13.405,15z", "https://maps.apple.com/?ll=52.52,13.405", "geo:52.52,13.405", "geo:0,0?q=52.52,13.405",
        )) assertEquals(link, berlin, findPlace(link))
        assertNull(findPlace("Um 52.52 Uhr in 13.405"))
        assertNull(findPlace("geo:152.0,13.0"))
        // What we send can be read again.
        assertEquals(berlin, findPlace(berlin.link()))
        assertEquals("geo:52.520000,13.405000?q=52.520000,13.405000", berlin.geo())
    }

    private fun spoilers(text: String, vararg spans: Span) = spoilersOf(TextUi(text, spans.toList())).map { text.substring(it) }

    @Test fun spoilersAreJoinedAndTakeTheirFullStopAlong() {
        assertEquals(listOf("der Gärtner."), spoilers("Es war der Gärtner. Ja.", Span(7, 18, Mark.SPOILER)))
        assertEquals(listOf("eins zwei"), spoilers("eins zwei drei", Span(0, 5, Mark.SPOILER), Span(4, 9, Mark.SPOILER)))
        assertEquals(emptyList<String>(), spoilers("offen", Span(0, 5, Mark.BOLD)))
        // A span that reaches beyond the text, as a careless sender may write it.
        assertEquals(listOf("kurz"), spoilers("kurz", Span(0, 99, Mark.SPOILER)))
    }

    private val ada = PersonUi(1, "Ada Lovelace")
    private val people = listOf(ada, PersonUi(2, "Bernhard Riemann"), PersonUi(3, "Ada"))

    @Test fun namesKeepTheirPlaceWhileTheTextChanges() {
        val text = "Hallo @Ada Lovelace, na?"
        val named = listOf(NamedUi(6, 19, 1))
        fun after(new: String, cursor: Int) = moved(named, text, new, cursor).map { new.substring(it.start, it.end) }
        assertEquals(listOf("@Ada Lovelace"), after("Oh, hallo @Ada Lovelace, na?".replace("hallo", "Hallo"), 4))
        assertEquals(listOf("@Ada Lovelace"), after("Hallo @Ada Lovelace, na gut?", 27))
        assertEquals(emptyList<String>(), after("Hallo @Ada Lovelac, na?", 18))
        assertEquals(emptyList<String>(), after("", 0))
        // The same letter twice: only the cursor tells which one was typed.
        assertEquals(listOf("@Ada Lovelace"), after("Halloo @Ada Lovelace, na?", 6))
    }

    @Test fun someoneIsLookedForAfterAnAt() {
        assertEquals("Ad", asked("Hallo @Ad", 9, emptyList())?.name)
        assertEquals("", asked("@", 1, emptyList())?.name)
        assertNull(asked("ada@example", 11, emptyList()))
        assertNull(asked("@Ada Lovelace", 5, listOf(NamedUi(0, 13, 1))))
        assertNull(asked("@Ada\nund", 8, emptyList()))
        assertEquals(listOf(1L, 3L), matching(people, "ada").map { it.id })
        assertEquals(listOf(2L), matching(people, "Rie").map { it.id })
        assertTrue(matching(people, "x").isEmpty())
    }

    @Test fun aNameWrittenOutCountsToo() {
        val text = "@Ada Lovelace und @Ada, aber nicht post@Ada oder @Adam"
        assertEquals(listOf(NamedUi(0, 13, 1), NamedUi(18, 22, 3)), withWrittenOut(text, emptyList(), people))
        assertEquals(listOf(NamedUi(0, 13, 1)), withWrittenOut("@Ada Lovelace", listOf(NamedUi(0, 13, 1)), people))
    }

    @Test fun pickingANamePutsItInPlace() {
        val state = ComposerState("Hallo @ad")
        state.name(ada, state.asked!!)
        assertEquals("Hallo @Ada Lovelace ", state.text)
        assertEquals(listOf(NamedUi(6, 19, 1)), state.named)
        assertNull(state.asked)
    }
}
