package com.hyuchia.orbit.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Each kind of picture as it leaves, both ways it can: from its file, as a
 * zip, a device or the room's browsers take it ([OutgoingMedia.of]), and
 * from its bytes, as a page or a drawing does ([OutgoingMedia.picture]).
 * What another app keeps in it goes either way, and the picture, its
 * animation included, comes out the same.
 */
class OutgoingPicturesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val place = "Taken at 38.7139 N, 9.1394 W, Lisbon"

    private fun resource(path: String): ByteArray = File("src/test/resources/$path").readBytes()

    private fun latin(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    /** How `bytes` leave from a file, and from memory, which have to agree. */
    private fun leaving(name: String, bytes: ByteArray): ByteArray? {
        val file = temporary.newFile(name).apply { writeBytes(bytes) }
        val fromFile = OutgoingMedia.of(file)?.let { outgoing -> ByteArrayOutputStream().also { outgoing.writeTo(it) }.toByteArray() }
        val fromMemory = OutgoingMedia.picture(bytes)

        assertArrayEquals(name, fromMemory, fromFile)
        // And what a file says it comes to is what it writes.
        OutgoingMedia.of(file)?.let { assertEquals(name, fromFile!!.size.toLong(), it.size) }
        return fromFile
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val typed = latin(type) + data
        return ByteBuffer.allocate(4).putInt(data.size).array() + typed + ByteBuffer.allocate(4).putInt(CRC32().apply { update(typed) }.value.toInt()).array()
    }

    /** `png` with `chunk` put before its first chunk of type `before`. */
    private fun withChunk(png: ByteArray, before: String, chunk: ByteArray): ByteArray {
        var position = 8

        while (String(png, position + 4, 4, Charsets.ISO_8859_1) != before) {
            position += 12 + ByteBuffer.wrap(png, position, 4).int
        }

        return png.copyOfRange(0, position) + chunk + png.copyOfRange(position, png.size)
    }

    private fun webPChunk(type: String, data: ByteArray): ByteArray =
        latin(type) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array() + data + (if (data.size % 2 == 1) byteArrayOf(0) else ByteArray(0))

    @Test
    fun `a PNG and an animated PNG leave without other apps' chunks, either way`() {
        val written = resource("outgoing/edited.png")
        val png = withChunk(withChunk(written, "IDAT", pngChunk("prVt", latin("Test editor's own, $place"))), "IEND", pngChunk("caBX", latin("c2pa $place")))
        val cleaned = leaving("edited.png", png)!!
        assertFalse(String(cleaned, Charsets.ISO_8859_1).contains("Lisbon"))
        assertEquals(written.size - (7 + 12) - 3 * 12 - (37 + 37 + 40), cleaned.size)

        val animation = resource("outgoing/animated.png")
        assertArrayEquals(animation, leaving("animated.png", withChunk(animation, "fdAT", pngChunk("prVt", latin("Test editor's own, $place")))))
    }

    @Test
    fun `an animated WebP leaves without other apps' chunks, either way`() {
        val animation = resource("animations/orbit.webp")
        // Content credentials after its last frame, in a chunk of 50 bytes, as the RIFF now says.
        val withCredentials = animation.copyOfRange(0, 4) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(animation.size - 8 + 50).array() +
            animation.copyOfRange(8, animation.size) + webPChunk("C2PA", latin("c2pa $place").copyOf(50 - 8))
        assertArrayEquals(animation, leaving("orbit.webp", withCredentials))
        assertArrayEquals(resource("animations/still-alpha.webp"), leaving("still-alpha.webp", resource("animations/still-alpha.webp")))
    }

    @Test
    fun `a HEIC motion photo and an animated AVIF leave as their pictures, either way`() {
        val photo = resource("live/google-motion-photo.heic")
        val heic = leaving("motion.heic", photo)!!
        assertEquals(3467, heic.size)
        assertArrayEquals(photo.copyOfRange(0, 2613), heic.copyOfRange(0, 2613))

        val avif = resource("outgoing/animated.avif")
        assertEquals(avif.size, leaving("animated.avif", avif)!!.size)
    }

    @Test
    fun `a drawing leaves passive, either way`() {
        val probe = resource("outgoing/drawings/active.svg")
        val drawing = String(leaving("active.svg", probe)!!, Charsets.UTF_8)

        for (word in listOf("tracker.example", "<script", "onload", "javascript:", "@import")) {
            assertFalse(word, drawing.contains(word))
        }

        assertNotNull(leaving("mermaid.svg", resource("outgoing/drawings/mermaid.svg")))
    }

    @Test
    fun `a picture that can't be read through doesn't leave, either way`() {
        val png = resource("outgoing/edited.png")
        // Apple's CgBI: a chunk it can't be read without, of a kind Orbit doesn't know.
        assertNull(leaving("crushed.png", png.copyOfRange(0, 8) + pngChunk("CgBI", ByteArray(4)) + png.copyOfRange(8, png.size)))
        // A WebP whose RIFF says it goes on past the file.
        val webP = resource("animations/still-alpha.webp")
        assertNull(leaving("cut.webp", webP.copyOfRange(0, webP.size - 20)))
    }

    /** A box of ISO's base media file format: its size, type and what it holds. */
    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val body = content.fold(ByteArray(0)) { all, part -> all + part }
        return ByteBuffer.allocate(8).putInt(8 + body.size).put(latin(type)).array() + body
    }

    private fun full(version: Int, vararg content: ByteArray, flags: Int = 0): ByteArray =
        byteArrayOf(version.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()) + content.fold(ByteArray(0)) { all, part -> all + part }

    private fun short(value: Int): ByteArray = ByteBuffer.allocate(2).putShort(value.toShort()).array()

    private fun int(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun ByteArray.says(text: String): Boolean = String(this, Charsets.ISO_8859_1).contains(text)

    /** What the pictures below keep beside their picture, in their media data, where a reader that shows them never looks. */
    private val hiddenNote = "Hidden note, $place"

    /** An address a picture's data references could give, a fake one on this device. */
    private val address = "http://127.0.0.1:18089/where?token=test-token"

    /** An item's entry of version 2: its id, its type, and its name. */
    private fun entry(id: Int, type: String, name: String = ""): ByteArray = box("infe", full(2, short(id), short(0), latin(type), latin("$name\u0000")))

    /** An item's entry of version 0 or 1, which has no type: its name, empty, and its content type. */
    private fun oldEntry(version: Int, id: Int, contentType: String): ByteArray = box("infe", full(version, short(id), short(0), latin("\u0000$contentType\u0000")))

    /** An item's location, in a box of item locations of version 0: in the data reference `reference` (0 for this file), `length` bytes from `at`. */
    private class Location(val id: Int, val at: Int, val length: Int, val reference: Int = 0)

    private fun locations(vararg places: Location): ByteArray =
        box("iloc", full(0, byteArrayOf(0x44, 0x00), short(places.size), *places.map { short(it.id) + short(it.reference) + short(1) + int(it.at) + int(it.length) }.toTypedArray()))

    /** Data references, each a `url ` entry with `flags` and an address, or none. */
    private fun references(vararg entries: Pair<Int, String?>): ByteArray =
        box("dinf", box("dref", full(0, int(entries.size), *entries.map { (flags, address) -> box("url ", full(0, address?.let { latin("$it\u0000") } ?: ByteArray(0), flags = flags)) }.toTypedArray())))

    /**
     * ffmpeg's AVIF (`plain.avif`) made again as an app that writes odd
     * item tables might: `entries` as its item information (none when
     * null), the locations `located` gives, where its coded picture and
     * [hiddenNote] after it in its media data land (none when it gives null),
     * then `more` in its `meta` box, and `after` after its media data.
     */
    private fun avif(entries: List<ByteArray>?, more: List<ByteArray> = emptyList(), after: ByteArray = ByteArray(0), located: (Int, Int) -> ByteArray?): ByteArray {
        val plain = resource("outgoing/plain.avif")
        val bytes = ArrayBytes(plain)
        val (top, _) = IsoBoxes.top(bytes)
        val parts = IsoBoxes.children(bytes, top.single { it.type == "meta" }, skip = 4)!!
        val of = { box: IsoBox -> plain.copyOfRange(box.start.toInt(), box.end.toInt()) }
        val part = { type: String -> of(parts.single { it.type == type }) }
        val media = top.single { it.type == "mdat" }
        val picture = plain.copyOfRange(media.body.toInt(), media.end.toInt())
        val type = of(top.first())

        val meta = { imageAt: Int, hiddenAt: Int ->
            val information = entries?.let { box("iinf", full(0, short(it.size), *it.toTypedArray())) } ?: ByteArray(0)
            box("meta", full(0, part("hdlr"), part("pitm"), located(imageAt, hiddenAt) ?: ByteArray(0), information, part("iprp"), *more.toTypedArray()))
        }

        val imageAt = type.size + meta(0, 0).size + 8
        return type + meta(imageAt, imageAt + picture.size) + box("mdat", picture, latin(hiddenNote)) + after
    }

    /** ffmpeg's coded picture in [avif]'s, which has to leave as it was, where it was. */
    private val codedPicture: ByteArray by lazy {
        val plain = resource("outgoing/plain.avif")
        val media = IsoBoxes.top(ArrayBytes(plain)).first.single { it.type == "mdat" }
        plain.copyOfRange(media.body.toInt(), media.end.toInt())
    }

    private fun ByteArray.indexOf(part: ByteArray): Int = (0..size - part.size).firstOrNull { at -> part.indices.all { this[at + it] == part[it] } } ?: -1

    /** That `picture` leaves clean either way, as long as it was, its coded picture where it was, saying neither [hiddenNote] nor [address]. */
    private fun assertLeavesClean(name: String, picture: ByteArray) {
        assertTrue(name, picture.says(hiddenNote) || picture.says(address))
        val cleaned = leaving(name, picture) ?: throw AssertionError("$name doesn't leave")

        assertFalse(name, cleaned.says(hiddenNote))
        assertFalse(name, cleaned.says(address))
        assertEquals(name, picture.size, cleaned.size)
        assertEquals(name, picture.indexOf(codedPicture), cleaned.indexOf(codedPicture))
    }

    /** That `picture` doesn't leave clean either way, and is one the person sharing is asked about, to share as it is if they choose. */
    private fun assertAsked(name: String, picture: ByteArray) {
        assertNull(name, leaving(name, picture))
        assertNotNull(name, OutgoingMedia.uncleanable(temporary.newFile("asked-$name").apply { writeBytes(picture) }))
    }

    @Test
    fun `an AVIF picture whose items are all told leaves without what's beside its picture, either way`() {
        // Its EXIF item after the picture, as cameras keep it; and an entry of version 0 or 1, which has no type but a content type, as XMP's.
        assertLeavesClean("exif.avif", avif(listOf(entry(1, "av01", "Color"), entry(2, "Exif"))) { imageAt, hiddenAt -> locations(Location(1, imageAt, codedPicture.size), Location(2, hiddenAt, hiddenNote.length)) })

        for (version in listOf(0, 1)) {
            val picture = avif(listOf(entry(1, "av01", "Color"), oldEntry(version, 2, "application/rdf+xml"))) { imageAt, hiddenAt -> locations(Location(1, imageAt, codedPicture.size), Location(2, hiddenAt, hiddenNote.length)) }
            assertLeavesClean("old-$version.avif", picture)
        }

        // What's in its media data that no item says is its own, which no reader shows.
        assertLeavesClean("unowned.avif", avif(listOf(entry(1, "av01", "Color"))) { image, _ -> locations(Location(1, image, codedPicture.size)) })
        // XML in its `meta` box, beside what says what the picture is.
        val xml = box("xml ", full(0, latin("<x:xmpmeta>$hiddenNote</x:xmpmeta>\u0000")))
        assertLeavesClean("xml.avif", avif(listOf(entry(1, "av01", "Color")), more = listOf(xml)) { image, _ -> locations(Location(1, image, codedPicture.size)) })
        // Data references that say nothing, as every writer leaves them: this file, by its flag, which an item may name.
        val here = references(1 to null)
        assertLeavesClean("here.avif", avif(listOf(entry(1, "av01", "Color")), more = listOf(here)) { image, _ -> locations(Location(1, image, codedPicture.size, reference = 1)) })
    }

    /** `file` with `extra` at the end of its last media data box, which says it's that much longer: bytes no track or item says are its own. */
    private fun withMediaLonger(file: ByteArray, extra: ByteArray): ByteArray {
        val media = IsoBoxes.top(ArrayBytes(file)).first.last { it.type == "mdat" }
        val longer = file.copyOfRange(0, media.end.toInt()) + extra + file.copyOfRange(media.end.toInt(), file.size)
        return longer.also { ByteBuffer.wrap(it).putInt(media.start.toInt(), (media.end - media.start).toInt() + extra.size) }
    }

    @Test
    fun `an animated AVIF leaves without what's in its media data beside its frames, every frame where it was`() {
        val animation = resource("outgoing/animated.avif")
        val media = IsoBoxes.top(ArrayBytes(animation)).first.last { it.type == "mdat" }
        val hiding = withMediaLonger(animation, latin("$hiddenNote $address"))
        val cleaned = leaving("hiding.avif", hiding)!!

        assertFalse(cleaned.says(hiddenNote))
        assertFalse(cleaned.says(address))
        assertEquals(hiding.size, cleaned.size)
        // Its frames, and its still, byte for byte where they were, as an animation without anything hidden leaves.
        assertArrayEquals(animation.copyOfRange(media.body.toInt(), media.end.toInt()), cleaned.copyOfRange(media.body.toInt(), media.end.toInt()))
        val plain = leaving("animated.avif", animation)!!
        assertArrayEquals(plain.copyOfRange(0, media.start.toInt()), cleaned.copyOfRange(0, media.start.toInt()))
        assertArrayEquals(plain.copyOfRange(media.start.toInt() + 4, media.end.toInt()), cleaned.copyOfRange(media.start.toInt() + 4, media.end.toInt()))
    }

    @Test
    fun `a still AVIF's EXIF leaves saying nothing, as EXIF a reader can still read`() {
        val exif = int(6) + latin("Exif\u0000\u0000") + latin("MM\u0000*") + int(8) + latin(hiddenNote)
        // Its EXIF item at the end of its media data, after what no item says is its own.
        val located = { imageAt: Int, hiddenAt: Int -> locations(Location(1, imageAt, codedPicture.size), Location(2, hiddenAt + hiddenNote.length, exif.size)) }
        val picture = withMediaLonger(avif(listOf(entry(1, "av01", "Color"), entry(2, "Exif")), located = located), exif)
        val cleaned = leaving("exif.avif", picture)!!
        val at = picture.size - exif.size

        assertFalse(cleaned.says(hiddenNote))
        assertArrayEquals(byteArrayOf(0, 0, 0, 0) + latin("MM\u0000*") + int(8) + ByteArray(6), cleaned.copyOfRange(at, at + 18))
        assertTrue(cleaned.copyOfRange(at + 18, cleaned.size).all { it == 0.toByte() })
    }

    @Test
    fun `an AVIF picture whose items can't all be told, or that points elsewhere, doesn't leave clean, and is asked about`() {
        val picture = { image: Int -> Location(1, image, codedPicture.size) }
        val both = listOf(entry(1, "av01", "Color"), entry(2, "Exif"))

        // A location for an item with no entry, which no reader shows: what it is can't be told.
        assertAsked("orphan.avif", avif(listOf(entry(1, "av01", "Color"))) { imageAt, hiddenAt -> locations(picture(imageAt), Location(2, hiddenAt, hiddenNote.length)) })
        // Two locations for one item, or two entries, of which readers could take either.
        assertAsked("twice-located.avif", avif(both) { imageAt, hiddenAt -> locations(picture(imageAt), Location(1, hiddenAt, hiddenNote.length)) })
        assertAsked("twice-entered.avif", avif(both + entry(2, "av01")) { imageAt, hiddenAt -> locations(picture(imageAt), Location(2, hiddenAt, hiddenNote.length)) })
        assertAsked("two-tables.avif", avif(both, more = listOf(box("iinf", full(0, short(1), entry(2, "av01"))))) { imageAt, hiddenAt -> locations(picture(imageAt), Location(2, hiddenAt, hiddenNote.length)) })
        // No item information, or no item locations.
        assertAsked("no-information.avif", avif(null) { imageAt, hiddenAt -> locations(picture(imageAt), Location(2, hiddenAt, hiddenNote.length)) })
        assertAsked("no-locations.avif", avif(both) { _, _ -> null })
        // A second `meta` box after the media data, which readers don't look at.
        val second = box("meta", full(0, box("hdlr", full(0, int(0), latin("pict"), ByteArray(12), byteArrayOf(0))), box("xml ", full(0, latin("$hiddenNote\u0000")))))
        assertAsked("second-meta.avif", avif(listOf(entry(1, "av01", "Color")), after = second) { image, _ -> locations(picture(image)) })

        // An item in a file elsewhere, at an address or a path: what's there can't be told, and the address would go with it.
        for ((index, elsewhere) in listOf(address, "file:///storage/emulated/0/DCIM/note.xmp?token=test-token").withIndex()) {
            val located = { imageAt: Int, hiddenAt: Int -> locations(Location(1, imageAt, codedPicture.size, reference = 1), Location(2, hiddenAt, hiddenNote.length, reference = 2)) }
            assertAsked("external-$index.avif", avif(listOf(entry(1, "av01", "Color"), entry(2, "mime")), more = listOf(references(1 to null, 0 to elsewhere)), located = located))
            // An address no item is in says where it was all the same.
            assertAsked("address-$index.avif", avif(listOf(entry(1, "av01", "Color")), more = listOf(references(1 to null, 0 to elsewhere))) { image, _ -> locations(picture(image)) })
            // Nor is a self-contained reference one that may say anything.
            assertAsked("said-$index.avif", avif(listOf(entry(1, "av01", "Color")), more = listOf(references(1 to elsewhere))) { image, _ -> locations(picture(image)) })
        }

        // An item in a data reference that isn't there.
        assertAsked("no-reference.avif", avif(listOf(entry(1, "av01", "Color"))) { image, _ -> locations(Location(1, image, codedPicture.size, reference = 1)) })
    }
}
