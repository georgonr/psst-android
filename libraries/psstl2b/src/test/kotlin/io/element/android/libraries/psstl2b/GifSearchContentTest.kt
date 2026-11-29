/*
 * PSST (R-2612): GIF proxy parsing (iOS fixture), local search normalisation / matching / filters (iOS mock data), round
 * video marker, voice trim range and the Ogg/Opus trimmer.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2b.content.OggOpusTrimmer
import io.element.android.libraries.psstl2b.content.PsstRoundVideo
import io.element.android.libraries.psstl2b.content.PsstTrimRange
import io.element.android.libraries.psstl2b.gif.CommonsGifApi
import io.element.android.libraries.psstl2b.search.InMemoryMessageSearchStore
import io.element.android.libraries.psstl2b.search.IndexedMessage
import io.element.android.libraries.psstl2b.search.IndexedMessageKind
import io.element.android.libraries.psstl2b.search.SearchCategory
import io.element.android.libraries.psstl2b.search.SearchFilter
import io.element.android.libraries.psstl2b.search.SearchIndexFeeder
import io.element.android.libraries.psstl2b.search.SearchQueryBuilder
import io.element.android.libraries.psstl2b.search.TextNormalizer
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.TimeZone

private val COMMONS_FIXTURE = """
{"batchcomplete":"","continue":{"gsroffset":20,"continue":"gsroffset||"},"query":{"pages":{
 "200":{"pageid":200,"ns":6,"title":"File:Dancing cat.gif","index":2,"imagerepository":"local","imageinfo":[{"url":"https://app.psst.pro/gif/media/wikipedia/commons/a/ab/Dancing_cat.gif","descriptionurl":"https://commons.wikimedia.org/wiki/File:Dancing_cat.gif","size":345678,"width":480,"height":360,"mime":"image/gif","thumburl":"https://app.psst.pro/gif/media/wikipedia/commons/thumb/a/ab/Dancing_cat.gif/220px-Dancing_cat.gif","thumbwidth":220,"thumbheight":165,"extmetadata":{"Artist":{"value":"<a href=\"//commons.wikimedia.org/wiki/User:Jana\">Jana &amp; Co</a>","source":"commons-desc-page"},"LicenseShortName":{"value":"CC BY-SA 4.0"}}}]},
 "100":{"pageid":100,"ns":6,"title":"File:Fireworks.gif","index":1,"imageinfo":[{"url":"https://upload.wikimedia.org/wikipedia/commons/1/1a/Fireworks.gif","size":1000,"width":200,"height":200,"mime":"image/gif","thumburl":"https://upload.wikimedia.org/wikipedia/commons/thumb/1/1a/Fireworks.gif/220px-Fireworks.gif","thumbwidth":220,"thumbheight":220}]},
 "300":{"pageid":300,"ns":6,"title":"File:Evil.gif","index":3,"imageinfo":[{"url":"https://evil.example.com/x.gif","size":10,"width":1,"height":1,"mime":"image/gif"}]},
 "400":{"pageid":400,"ns":6,"title":"File:Still.png","index":4,"imageinfo":[{"url":"https://app.psst.pro/gif/media/x.png","size":10,"width":1,"height":1,"mime":"image/png"}]},
 "500":{"pageid":500,"ns":6,"title":"File:Huge.gif","index":5,"imageinfo":[{"url":"https://app.psst.pro/gif/media/huge.gif","size":99000000,"width":4000,"height":3000,"mime":"image/gif"}]}
}}}
"""

class GifTest {
    @Test
    fun parsesInSearchOrderAndKeepsEverythingOnTheProxy() {
        val items = CommonsGifApi.parseSearch(COMMONS_FIXTURE)!!
        assertThat(items.map { it.id }).containsExactly(100L, 200L).inOrder()
        val fireworks = items[0]
        assertThat(fireworks.mediaUrl).isEqualTo("https://app.psst.pro/gif/media/wikipedia/commons/1/1a/Fireworks.gif")
        assertThat(fireworks.thumbnailUrl).isEqualTo("https://app.psst.pro/gif/media/wikipedia/commons/thumb/1/1a/Fireworks.gif/220px-Fireworks.gif")
        val cat = items[1]
        assertThat(cat.fileName).isEqualTo("Dancing cat.gif")
        assertThat(listOf(cat.width, cat.height)).containsExactly(480, 360).inOrder()
        assertThat(cat.size).isEqualTo(345_678)
        assertThat(cat.thumbnailWidth).isEqualTo(220)
        assertThat(cat.artist).isEqualTo("Jana & Co")
        assertThat(cat.license).isEqualTo("CC BY-SA 4.0")
        assertThat(cat.attribution("Wikimedia Commons")).isEqualTo("Wikimedia Commons · CC BY-SA 4.0 · Jana & Co")
        assertThat(fireworks.attribution("Wikimedia Commons")).isEqualTo("Wikimedia Commons")
        assertThat(items.all { it.mediaUrl.startsWith("https://app.psst.pro/") && it.thumbnailUrl.startsWith("https://app.psst.pro/") }).isTrue()
    }

    @Test
    fun formatVersion2AndEmptyAnswers() {
        val v2 = """{"query":{"pages":[{"pageid":7,"title":"File:A","index":1,"imageinfo":[{"url":"https://app.psst.pro/gif/media/a.gif","size":5,"width":2,"height":3,"mime":"image/gif"}]}]}}"""
        val items = CommonsGifApi.parseSearch(v2)!!
        assertThat(items.map { it.fileName }).containsExactly("A.gif")
        assertThat(items[0].thumbnailUrl).isEqualTo(items[0].mediaUrl)
        assertThat(CommonsGifApi.parseSearch("""{"batchcomplete":""}""")).isEmpty()
        assertThat(CommonsGifApi.parseSearch("<html>")).isNull()
    }

    @Test
    fun urlRewritingAndRequests() {
        assertThat(CommonsGifApi.proxied("https://upload.wikimedia.org/wikipedia/commons/x/y/Z%C3%A1.gif"))
            .isEqualTo("https://app.psst.pro/gif/media/wikipedia/commons/x/y/Z%C3%A1.gif")
        assertThat(CommonsGifApi.proxied("https://app.psst.pro/gif/media/a.gif")).isEqualTo("https://app.psst.pro/gif/media/a.gif")
        assertThat(CommonsGifApi.proxied("https://commons.wikimedia.org/wiki/File:A.gif")).isNull()
        assertThat(CommonsGifApi.proxied("http://upload.wikimedia.org/a.gif")).isNull()
        assertThat(CommonsGifApi.proxied(null)).isNull()
        assertThat(CommonsGifApi.searchUrl(" mačka & pes ")).isEqualTo("https://app.psst.pro/gif/search?q=ma%C4%8Dka%20%26%20pes")
        assertThat(CommonsGifApi.searchUrl("cat", offset = 20)).isEqualTo("https://app.psst.pro/gif/search?q=cat&offset=20")
        assertThat(CommonsGifApi.searchUrl("  ")).isNull()
        assertThat(CommonsGifApi.isProxyMediaUrl("https://app.psst.pro/gif/media/a.gif")).isTrue()
        assertThat(CommonsGifApi.isProxyMediaUrl("https://upload.wikimedia.org/a.gif")).isFalse()
    }
}

private fun mockMessages(): List<IndexedMessage> {
    val now = 1_800_000_000_000L
    fun m(id: Int, room: Pair<String, String>, sender: Pair<String, String>, minutesAgo: Long, kind: IndexedMessageKind, body: String) =
        IndexedMessage("\$e$id", room.first, room.second, sender.first, sender.second, now - minutesAgo * 60_000, kind, body)
    val rodina = "!rodina:psst.pro" to "Rodina"
    val praca = "!praca:psst.pro" to "Práca"
    val lubo = "!lubo:psst.pro" to "Ľuboš"
    val mama = "@mama:psst.pro" to "Mama"
    val lubos = "@lubos:psst.pro" to "Ľuboš Kováč"
    val ja = "@ja:psst.pro" to "Ja"
    val sefka = "@zuzana:psst.pro" to "Zuzana"
    return listOf(
        m(1, rodina, mama, 12, IndexedMessageKind.TEXT, "Čakám ťa pred domom o piatej, nezabudni kľúče."),
        m(2, lubo, lubos, 40, IndexedMessageKind.TEXT, "Čakám na teba v kaviarni Ďatelinka, máš ešte čas?"),
        m(3, praca, sefka, 90, IndexedMessageKind.TEXT, "Prezentácia je tu: https://docs.psst.pro/prezentacia — pozrite si ju do piatku."),
        m(4, rodina, ja, 200, IndexedMessageKind.IMAGE, "výlet-tatry.jpg"),
        m(5, rodina, mama, 260, IndexedMessageKind.IMAGE, "Ďalšia fotka z chaty"),
        m(6, praca, sefka, 1_000, IndexedMessageKind.FILE, "rozpočet-2027.xlsx"),
        m(7, lubo, ja, 1_440, IndexedMessageKind.TEXT, "Už nečakám, idem domov."),
        m(8, praca, ja, 3_000, IndexedMessageKind.TEXT, "Odkaz na stretnutie: www.psst.pro/stretnutie"),
        m(9, rodina, lubos, 5_000, IndexedMessageKind.VIDEO, "Ohňostroj nad Dunajom"),
    )
}

class SearchNormalizationTest {
    @Test
    fun foldingIsCaseAndDiacriticsInsensitive() {
        assertThat(TextNormalizer.fold("Čakám na Ľuboša v Ďatelinke")).isEqualTo("cakam na lubosa v datelinke")
        assertThat(TextNormalizer.fold("ÄÔŔĹ äôŕĺ ŇŤŽ")).isEqualTo("aorl aorl ntz")
        assertThat(TextNormalizer.fold("čierna")).isEqualTo(TextNormalizer.fold("cierna"))
        assertThat(TextNormalizer.tokens("  Čo, ty?! 2027 ")).containsExactly("co", "ty", "2027").inOrder()
        assertThat(TextNormalizer.likePatterns("Čakám \"x\" lub")).containsExactly("% cakam%", "% x%", "% lub%").inOrder()
        assertThat(TextNormalizer.likePatterns(" .,! ")).isNull()
        assertThat(TextNormalizer.likePatterns("50%_off")).containsExactly("% 50%", "% off%").inOrder()
    }

    @Test
    fun cierneAndCiernaMatchBothWays() {
        val column = TextNormalizer.indexColumn("Mám čiernu mačku")
        assertThat(TextNormalizer.matchesIndex(column, "cier")).isTrue()
        assertThat(TextNormalizer.matchesIndex(column, "ČIERNU")).isTrue()
        assertThat(TextNormalizer.matchesIndex(TextNormalizer.indexColumn("cierna"), "čierna")).isTrue()
        assertThat(TextNormalizer.matchesIndex(column, "ierna")).isFalse() // word prefixes only
    }

    @Test
    fun linkDetection() {
        assertThat(TextNormalizer.containsLink("pozri https://psst.pro/x")).isTrue()
        assertThat(TextNormalizer.containsLink("www.psst.pro")).isTrue()
        assertThat(TextNormalizer.containsLink("httpsnot a link")).isFalse()
    }

    @Test
    fun snippetHighlightsOriginalTextWithDiacritics() {
        val snippet = TextNormalizer.snippet("Ahoj, čakám ťa pred domom. Čakám dlho!", "cakam")
        assertThat(snippet.text).isEqualTo("Ahoj, čakám ťa pred domom. Čakám dlho!")
        assertThat(snippet.highlights).containsExactly(6..10, 27..31).inOrder()
        assertThat(snippet.text.substring(6, 11)).isEqualTo("čakám")
        assertThat(snippet.text.substring(27, 32)).isEqualTo("Čakám")
        assertThat(TextNormalizer.snippet("čakám", "kam").highlights).isEmpty()
    }

    @Test
    fun longSnippetIsCutAroundTheMatch() {
        val body = "slovo ".repeat(40) + "Ďatelinka " + "koniec ".repeat(40)
        val snippet = TextNormalizer.snippet(body, "datel", radius = 30)
        assertThat(snippet.text).startsWith("…")
        assertThat(snippet.text).endsWith("…")
        val h = snippet.highlights.first()
        assertThat(snippet.text.substring(h.first, h.last + 1)).isEqualTo("Ďatel")
    }

    @Test
    fun sqlIsParameterisedAndFiltered() {
        val sql = SearchQueryBuilder.build("'; DROP TABLE messages; --", SearchFilter(roomId = "!r", category = SearchCategory.LINKS), 50, 0)!!
        assertThat(sql.sql).isEqualTo(
            "SELECT event_id, room_id, room_name, sender_id, sender_name, ts, kind, body FROM messages WHERE norm LIKE ? ESCAPE '\\' AND " +
                "norm LIKE ? ESCAPE '\\' AND norm LIKE ? ESCAPE '\\' AND room_id = ? AND has_link = 1 ORDER BY ts DESC LIMIT ? OFFSET ?"
        )
        assertThat(sql.args).containsExactly("% drop%", "% table%", "% messages%", "!r", 50L, 0L).inOrder()
        val photos = SearchQueryBuilder.build("", SearchFilter(category = SearchCategory.PHOTOS), 1, 1)!!
        assertThat(photos.sql).contains("kind IN (?,?,?)")
        assertThat(SearchQueryBuilder.build("", SearchFilter(), 50, 0)).isNull()
    }
}

class SearchIndexTest {
    private fun index() = InMemoryMessageSearchStore().apply { upsert(mockMessages()) }

    private fun ids(query: String, filter: SearchFilter = SearchFilter(), limit: Int = 50, offset: Int = 0) =
        index().search(query, filter, limit, offset).map { it.message.eventId }

    @Test
    fun diacriticsInsensitivePrefixSearch() {
        assertThat(ids("cakam")).containsExactly("\$e1", "\$e2").inOrder()
        assertThat(ids("ČAKÁM")).hasSize(2)
        assertThat(ids("datelin")).containsExactly("\$e2")
        assertThat(ids("nezab klu")).containsExactly("\$e1")
        assertThat(ids("necakam")).containsExactly("\$e7")
        assertThat(ids("xyz")).isEmpty()
        assertThat(ids("")).isEmpty()
    }

    @Test
    fun filters() {
        assertThat(ids("cakam", SearchFilter(roomId = "!lubo:psst.pro"))).containsExactly("\$e2")
        assertThat(ids("cakam", SearchFilter(senderId = "@mama:psst.pro"))).containsExactly("\$e1")
        assertThat(ids("", SearchFilter(category = SearchCategory.PHOTOS))).containsExactly("\$e4", "\$e5", "\$e9").inOrder()
        assertThat(ids("", SearchFilter(roomId = "!rodina:psst.pro", category = SearchCategory.PHOTOS))).hasSize(3)
        assertThat(ids("", SearchFilter(category = SearchCategory.FILES))).containsExactly("\$e6")
        assertThat(ids("", SearchFilter(category = SearchCategory.LINKS))).containsExactly("\$e3", "\$e8").inOrder()
        assertThat(ids("prezent", SearchFilter(category = SearchCategory.LINKS))).containsExactly("\$e3")
        assertThat(ids("tatry", SearchFilter(category = SearchCategory.PHOTOS))).containsExactly("\$e4")
        assertThat(ids("", SearchFilter(category = SearchCategory.ALL))).isEmpty()
        assertThat(ids("", SearchFilter(category = SearchCategory.PHOTOS), limit = 1, offset = 1)).containsExactly("\$e5")
    }

    @Test
    fun facets() {
        val index = index()
        assertThat(index.count()).isEqualTo(9)
        assertThat(index.rooms().map { it.first }).containsExactly("!rodina:psst.pro", "!lubo:psst.pro", "!praca:psst.pro").inOrder()
        assertThat(index.senders("!lubo:psst.pro").map { it.second }).containsExactly("Ja", "Ľuboš Kováč").inOrder()
        assertThat(index.senders(null)).hasSize(4)
    }

    @Test
    fun editsRedactionsAndClearHistory() {
        val index = index()
        index.upsert(listOf(mockMessages().first().copy(body = "Prídem neskôr, prepáč.")))
        assertThat(index.count()).isEqualTo(9)
        assertThat(index.search("nezabudni", SearchFilter())).isEmpty()
        assertThat(index.search("pridem", SearchFilter()).map { it.message.eventId }).containsExactly("\$e1")
        index.remove(listOf("\$e1", "\$unknown"))
        assertThat(index.contains("\$e1")).isFalse()
        index.removeRoom("!praca:psst.pro")
        assertThat(index.count()).isEqualTo(5)
        index.removeRoom("!rodina:psst.pro", upToMs = 1_800_000_000_000L - 200 * 60_000)
        assertThat(index.contains("\$e4")).isFalse() // at the cutoff
        assertThat(index.contains("\$e9")).isFalse()
        assertThat(index.contains("\$e2")).isTrue() // other room
        index.wipe()
        assertThat(index.count()).isEqualTo(0)
    }

    @Test
    fun feederDedupesAndRemoves() {
        val store = InMemoryMessageSearchStore()
        var writes = 0
        val counting = object : io.element.android.libraries.psstl2b.search.MessageSearchStore by store {
            override fun upsert(messages: List<IndexedMessage>) {
                writes += messages.size
                store.upsert(messages)
            }
        }
        val feeder = SearchIndexFeeder { counting }
        feeder.feed(mockMessages().map { SearchIndexFeeder.Item.Message(it) })
        feeder.feed(mockMessages().map { SearchIndexFeeder.Item.Message(it) })
        assertThat(writes).isEqualTo(9)
        feeder.feed(listOf(SearchIndexFeeder.Item.Removed("\$e2")))
        assertThat(store.count()).isEqualTo(8)
        feeder.removeRoom("!rodina:psst.pro")
        assertThat(store.count()).isEqualTo(4)
        feeder.feed(mockMessages().map { SearchIndexFeeder.Item.Message(it) })
        assertThat(store.count()).isEqualTo(9)
    }
}

class RoundVideoAndTrimTest {
    @Test
    fun markerRoundTrip() {
        assertThat(PsstRoundVideo.EXTRA_CONTENT_JSON).isEqualTo("""{"eu.macet.psst.round_video":true}""")
        assertThat(PsstRoundVideo.isRoundVideo("""{"msgtype":"m.video","body":"psst-round-video.mp4","info":{"w":384,"h":384}}""")).isFalse()
        assertThat(PsstRoundVideo.isRoundVideo("""{"msgtype":"m.video","eu.macet.psst.round_video":true}""")).isTrue()
        assertThat(PsstRoundVideo.isRoundVideo("""{"type":"m.room.message","content":{"msgtype":"m.video","eu.macet.psst.round_video":true}}""")).isTrue()
        assertThat(PsstRoundVideo.isRoundVideo("""{"content":{"msgtype":"m.video","info":{"circle":true}}}""")).isTrue()
        assertThat(PsstRoundVideo.isRoundVideo("""{"content":{"msgtype":"m.video","info":{"org.matrix.msc4546.circle":true}}}""")).isTrue()
        assertThat(PsstRoundVideo.isRoundVideo("""{"content":{"msgtype":"m.video","info":{"circle":false}}}""")).isFalse()
        assertThat(PsstRoundVideo.isRoundVideo(null)).isFalse()
        assertThat(PsstRoundVideo.isRoundVideo("garbage")).isFalse()
    }

    @Test
    fun limits() {
        assertThat(PsstRoundVideo.estimatedMaxFileSize).isLessThan(9_000_000)
        assertThat(PsstRoundVideo.fits(8_000_000, 50_000_000)).isTrue()
        assertThat(PsstRoundVideo.fits(8_000_000, 5_000_000)).isFalse()
        assertThat(PsstRoundVideo.fits(8_000_000, null)).isTrue()
        assertThat(PsstRoundVideo.filename(Date(0), TimeZone.getTimeZone("UTC"))).isEqualTo("psst-round-video-19700101-000000.mp4")
    }

    @Test
    fun trimRangeClamps() {
        val range = PsstTrimRange(10_000)
        assertThat(range.isFullRange).isTrue()
        range.setStart(9_500)
        assertThat(range.startMs).isEqualTo(9_000) // at least 1 s stays
        range.setEnd(0)
        assertThat(range.endMs).isEqualTo(10_000)
        range.setStart(2_000)
        range.setEnd(5_000)
        assertThat(range.lengthMs).isEqualTo(3_000)
        assertThat(range.slice((0 until 100).map { it.toFloat() }).first()).isEqualTo(20f)
        assertThat(range.slice((0 until 100).map { it.toFloat() })).hasSize(30)
        val short = PsstTrimRange(600)
        assertThat(short.canTrim).isFalse()
        assertThat(short.lengthMs).isEqualTo(600)
    }

    private fun opusFile(packets: Int): ByteArray {
        val head = ByteArray(19).also {
            "OpusHead".toByteArray().copyInto(it)
            it[8] = 1
            it[9] = 1
            it[10] = 0x38 // pre-skip 312
            it[11] = 0x01
            it[12] = 0x80.toByte(); it[13] = 0xBB.toByte() // 48000
        }
        val tags = "OpusTags".toByteArray() + ByteArray(8)
        val out = ByteArrayOutputStream()
        OggOpusTrimmer.writePage(out, 0x02, 0, 7, 0, listOf(head))
        OggOpusTrimmer.writePage(out, 0, 0, 7, 1, listOf(tags))
        // config 9 = SILK WB 20 ms (960 samples), code 0 = one frame
        val audio = (0 until packets).map { i -> byteArrayOf((9 shl 3).toByte(), i.toByte(), 1, 2, 3) }
        var granule = 312L
        audio.chunked(25).forEachIndexed { index, chunk ->
            granule += chunk.size * 960L
            OggOpusTrimmer.writePage(out, if (index == (packets - 1) / 25) 0x04 else 0, granule, 7, 2 + index, chunk)
        }
        return out.toByteArray()
    }

    @Test
    fun oggOpusTrimKeepsTheRangeAndValidPages() {
        val file = opusFile(packets = 250) // 5 s
        assertThat(OggOpusTrimmer.durationMs(file)).isEqualTo(4_993) // 5000 ms - 312 samples pre-skip
        val result = OggOpusTrimmer.trim(file, startMs = 1_000, endMs = 3_000)
        assertThat(result.durationMs).isIn(1_980L..2_020L)
        val (serial, packets) = OggOpusTrimmer.readPackets(result.data)
        assertThat(serial).isEqualTo(7)
        assertThat(String(packets[0], 0, 8)).isEqualTo("OpusHead")
        assertThat(String(packets[1], 0, 8)).isEqualTo("OpusTags")
        assertThat(packets.size - 2).isEqualTo(100)
        // Every page has a valid CRC and the last one is flagged end-of-stream.
        var offset = 0
        var lastType = 0
        while (offset < result.data.size) {
            val segments = result.data[offset + 26].toInt() and 0xFF
            val bodySize = (0 until segments).sumOf { result.data[offset + 27 + it].toInt() and 0xFF }
            val page = result.data.copyOfRange(offset, offset + 27 + segments + bodySize)
            val stored = page.copyOfRange(22, 26)
            for (i in 22 until 26) page[i] = 0
            val crc = OggOpusTrimmer.crc(page)
            assertThat(stored).isEqualTo(byteArrayOf(crc.toByte(), (crc shr 8).toByte(), (crc shr 16).toByte(), (crc shr 24).toByte()))
            lastType = page[5].toInt()
            offset += page.size
        }
        assertThat(lastType and 0x04).isEqualTo(0x04)
    }

    @Test
    fun oggCrcKnownVector() {
        // CRC-32 (Ogg polynomial 0x04C11DB7, no reflection) of "123456789" is 0x89A1897F.
        assertThat(OggOpusTrimmer.crc("123456789".toByteArray())).isEqualTo(0x89A1897F.toInt())
    }

    @Test(expected = io.element.android.libraries.psstl2b.content.OggFormatException::class)
    fun garbageIsRejected() {
        OggOpusTrimmer.trim("not ogg".toByteArray() + ByteArray(40), 0, 1000)
    }
}
