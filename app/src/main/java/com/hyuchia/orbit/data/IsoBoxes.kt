package com.hyuchia.orbit.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** Where bytes come from, a few at a time: a file, bytes in memory, or a part of either. */
internal interface Bytes {
    val size: Long

    /** `count` bytes from `at`, or fewer at the end. */
    fun read(at: Long, count: Int): ByteArray
}

internal class FileBytes(private val file: RandomAccessFile) : Bytes {
    override val size: Long = file.length()

    override fun read(at: Long, count: Int): ByteArray {
        val wanted = minOf(count.toLong(), (size - at).coerceAtLeast(0)).toInt()
        val bytes = ByteArray(wanted)
        file.seek(at)
        file.readFully(bytes)
        return bytes
    }
}

internal class ArrayBytes(private val array: ByteArray) : Bytes {
    override val size: Long = array.size.toLong()

    override fun read(at: Long, count: Int): ByteArray {
        val from = at.coerceIn(0, size).toInt()
        return array.copyOfRange(from, minOf(array.size, from + count))
    }
}

/** `size` bytes of `source` from `from`, as if they were all there is: an MP4 inside a picture's file, say. */
internal class SliceBytes(private val source: Bytes, private val from: Long, override val size: Long) : Bytes {
    override fun read(at: Long, count: Int): ByteArray = source.read(from + at, minOf(count.toLong(), (size - at).coerceAtLeast(0)).toInt())
}

/**
 * `source` read a chunk at a time, for reading a file through a few bytes
 * at a time, as a sound's frames are, forwards or backwards: a read the
 * chunk it keeps has comes from it, rather than from the file each time.
 */
internal class ReadAhead(private val source: Bytes, private val chunk: Int = READ_AHEAD) : Bytes {
    override val size: Long get() = source.size

    /** The chunk it keeps. */
    private var kept = ByteArray(0)

    /** Where that chunk starts in `source`. */
    private var start = 0L

    override fun read(at: Long, count: Int): ByteArray {
        if (count > chunk) {
            return source.read(at, count)
        }

        if (at < start || at + count > start + kept.size) {
            // Read backwards, as the tags a file ends with are, the chunk ends where this read does, so the reads before it come from it too.
            start = if (at < start) maxOf(0L, at + count - chunk) else at
            kept = source.read(start, chunk)
        }

        val from = (at - start).toInt()
        return kept.copyOfRange(from, minOf(kept.size, from + count))
    }

    private companion object {
        const val READ_AHEAD = 64 * 1024
    }
}

/** A box of ISO's base media file format (MP4, QuickTime, HEIF and AVIF): its type, and where it starts and ends. */
internal class IsoBox(val type: String, val start: Long, val header: Int, val end: Long) {
    /** Where what's inside begins. */
    val body: Long get() = start + header

    /** How long the size and type are at its start, without a `uuid`'s own type after them. */
    val sizeHeader: Int get() = if (type == "uuid") header - 16 else header
}

/**
 * An item of a HEIF or AVIF picture: its id and type (`Exif`, `mime` with
 * its content type, `hvc1`), and where its bytes are, or null when that
 * can't be told.
 */
internal class HeifItem(val id: Long, val type: String, val contentType: String, val ranges: List<Pair<Long, Long>>?)

/**
 * Where an item of a HEIF or AVIF picture is named in its entry: from `at`
 * to the end of the entry, at `end`, its name, the zero that ends it, and
 * what follows that, `after` (a `mime` item's content type and encoding,
 * a `uri ` item's type), as far as it's read.
 */
internal class ItemName(val at: Long, val end: Long, val after: ByteArray)

/**
 * Reads the boxes of ISO's base media file format, only as far as a file
 * needs to be read: see [OutgoingMedia] and [LivePhotos].
 */
internal object IsoBoxes {
    /** The boxes a file of this format starts with. */
    val FIRST_BOXES = setOf("ftyp", "moov", "mdat", "wide", "free", "skip")

    /** The brands of HEIF and AVIF pictures, whose `meta` box holds the picture itself. */
    val PICTURE_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "mif2", "msf1", "avif", "avis", "avio")

    /** The most boxes a file, or one box, holds as far as these are read. */
    private const val MOST_BOXES = 100_000

    /** The `uuid` box type XMP is stored under. */
    val XMP_UUID = byteArrayOf(
        0xBE.toByte(), 0x7A, 0xCF.toByte(), 0xCB.toByte(), 0x97.toByte(), 0xA9.toByte(), 0x42, 0xE8.toByte(),
        0x9C.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xE3.toByte(), 0xAF.toByte(), 0xAC.toByte(),
    )

    /** Whether the first bytes of a file start with a box of this format: its `ftyp`, or an old QuickTime file's first atom. */
    fun looksLikeOne(start: ByteArray): Boolean = start.size >= 8 && String(start, 4, 4, Charsets.ISO_8859_1) in FIRST_BOXES

    /**
     * The boxes that follow each other from the start of `bytes`, and where
     * the last whole one ends: anything after it isn't a box.
     */
    fun top(bytes: Bytes): Pair<List<IsoBox>, Long> {
        val boxes = mutableListOf<IsoBox>()
        var position = 0L

        // Past more boxes than any file has, the rest isn't read as boxes: it was put there to wear the reader out.
        while (position < bytes.size && boxes.size < MOST_BOXES) {
            val box = boxAt(bytes, position, bytes.size) ?: break
            boxes += box
            position = box.end
        }

        return boxes to position
    }

    /** The boxes inside `parent`, from `skip` bytes into it (a full box's version and flags), or null when they don't fill it. */
    fun children(bytes: Bytes, parent: IsoBox, skip: Int = 0): List<IsoBox>? {
        val boxes = mutableListOf<IsoBox>()
        var position = parent.body + skip

        while (position < parent.end) {
            val box = boxAt(bytes, position, parent.end) ?: return null

            if (boxes.size == MOST_BOXES) {
                return null
            }

            boxes += box
            position = box.end
        }

        return boxes
    }

    /** The box at `at`, if a whole one starts there before `limit`. */
    fun boxAt(bytes: Bytes, at: Long, limit: Long): IsoBox? {
        if (limit - at < 8) {
            return null
        }

        val head = bytes.read(at, 8)

        if (head.size < 8) {
            return null
        }

        val small = head.unsigned(0, 4)
        val typeBytes = head.copyOfRange(4, 8)

        // A type is four letters, digits, spaces or ©, as QuickTime writes its own.
        if (!typeBytes.all { (it.toInt() and 0xFF) in 0x20..0x7E || (it.toInt() and 0xFF) == 0xA9 }) {
            return null
        }

        val type = String(typeBytes, Charsets.ISO_8859_1)
        var header = 8

        val size = when (small) {
            0L -> limit - at
            1L -> {
                if (limit - at < 16) {
                    return null
                }

                header = 16
                bytes.read(at + 8, 8).unsigned(0, 8)
            }
            else -> small
        }

        if (type == "uuid") {
            header += 16
        }

        if (size < header || size > limit - at) {
            return null
        }

        return IsoBox(type, at, header, at + size)
    }

    /** The brands a file's `ftyp` names: its major brand and the compatible ones. */
    fun brands(bytes: Bytes, type: IsoBox): Set<String> {
        val content = bytes.read(type.body, minOf(type.end - type.body, 256L).toInt())
        return (0..content.size - 4 step 4).filter { it != 4 }.map { String(content, it, 4, Charsets.ISO_8859_1) }.toSet()
    }

    fun isXmp(bytes: Bytes, box: IsoBox): Boolean = bytes.read(box.start + box.sizeHeader, 16).contentEquals(XMP_UUID)

    /**
     * Whether every frame a movie's tracks keep is in the file before `end`:
     * each chunk of them starts before it, as its track's `stco` says, or
     * past 4 GB its `co64`. A track without a sample table says nothing
     * about where its frames are; one whose table can't be read can't be
     * told to have them.
     */
    fun chunksBefore(bytes: Bytes, movie: IsoBox, end: Long): Boolean {
        for (track in children(bytes, movie) ?: return false) {
            if (track.type != "trak") {
                continue
            }

            val table = child(bytes, track, "mdia")?.let { child(bytes, it, "minf") }?.let { child(bytes, it, "stbl") } ?: continue
            val offsets = (children(bytes, table) ?: return false).firstOrNull { it.type == "stco" || it.type == "co64" } ?: continue
            val size = if (offsets.type == "co64") 8 else 4
            val count = bytes.read(offsets.body + 4, 4).takeIf { it.size == 4 }?.unsigned(0, 4) ?: return false
            var at = offsets.body + 8
            val until = at + count * size

            if (until > offsets.end) {
                return false
            }

            while (at < until) {
                val entries = bytes.read(at, minOf(until - at, CHUNKS_READ).toInt())

                // An offset past 2⁶³ reads as less than nothing: it's past the end all the same.
                if (entries.size < size || (0 until entries.size / size).any { entries.unsigned(it * size, size).let { offset -> offset < 0 || offset >= end } }) {
                    return false
                }

                at += entries.size / size * size
            }
        }

        return true
    }

    /**
     * Whether the samples a movie's fragment (`moof`) holds start in the
     * file before `end`, wherever its media data is, before or after it:
     * each run of them (`trun`) at its offset from its track fragment's
     * base, which its header (`tfhd`) gives, or else the fragment's start.
     * A track fragment after the first with no base of its own starts after
     * the one before, so this finds where its runs start at the earliest.
     */
    fun fragmentBefore(bytes: Bytes, fragment: IsoBox, end: Long): Boolean {
        for (track in children(bytes, fragment) ?: return false) {
            if (track.type != "traf") {
                continue
            }

            val parts = children(bytes, track) ?: return false
            // Its version and flags, its track, and the base when its first flag says it's there.
            val header = parts.firstOrNull { it.type == "tfhd" }?.let { bytes.read(it.body, minOf(it.end - it.body, 16L).toInt()) }?.takeIf { it.size >= 8 } ?: return false
            val base = if ((header.byteAt(3) and 1) == 0) fragment.start else header.takeIf { it.size == 16 }?.unsigned(8, 8) ?: return false

            for (run in parts) {
                if (run.type != "trun") {
                    continue
                }

                // Its version and flags, how many samples, and their data's offset when its first flag says it's there, a signed 32 bits.
                val head = bytes.read(run.body, minOf(run.end - run.body, 12L).toInt())

                if (head.size < 8 || head.unsigned(4, 4) == 0L) {
                    continue
                }

                val offset = if ((head.byteAt(3) and 1) == 0) 0L else head.takeIf { it.size == 12 }?.unsigned(8, 4)?.toInt()?.toLong() ?: return false

                if (base < 0 || base + offset < 0 || base + offset >= end) {
                    return false
                }
            }
        }

        return true
    }

    /**
     * Where the frames of a movie's tracks and fragments are, as a file's
     * index says: each chunk of a track's samples, from where its `stco` or
     * `co64` says it starts, as long as the samples `stsc` puts in it are by
     * `stsz` or `stz2`; and each run of a fragment's samples (`trun`), from
     * its track fragment's base (`tfhd`'s, or the fragment's start, or where
     * the one before ended) and its own offset, as long as its samples are,
     * by the run, `tfhd` or the movie's defaults (`trex`). Nothing for a
     * file without a movie or fragments, or a track without a sample table.
     * Null when they can't be told: tables that don't agree with each other
     * or go past the file, a sample's size no table gives, auxiliary
     * information (`saio`), which may be anywhere in the media data, or more
     * places than [FRAME_PLACES_MOST].
     */
    fun framePlaces(bytes: Bytes, top: List<IsoBox>): Places? {
        val places = Places()
        val movie = top.firstOrNull { it.type == "moov" }
        val defaults = HashMap<Long, Long>()

        for (part in movie?.let { children(bytes, it) ?: return null }.orEmpty()) {
            when (part.type) {
                "trak" -> {
                    val table = child(bytes, part, "mdia")?.let { child(bytes, it, "minf") }?.let { child(bytes, it, "stbl") } ?: continue

                    if (!chunkPlaces(bytes, table, places)) {
                        return null
                    }
                }
                // Each track's default sample size, for its fragments' runs: its id, then its description, duration and size.
                "mvex" -> for (extends in children(bytes, part) ?: return null) {
                    if (extends.type == "trex") {
                        val content = bytes.read(extends.body, 24).takeIf { it.size == 24 } ?: return null
                        defaults[content.unsigned(4, 4)] = content.unsigned(16, 4)
                    }
                }
            }
        }

        for (fragment in top) {
            if (fragment.type == "moof" && !runPlaces(bytes, fragment, defaults, places)) {
                return null
            }
        }

        return places
    }

    /** A track's chunks, from its sample table, added to `places`: false when they can't be told ([framePlaces]). */
    private fun chunkPlaces(bytes: Bytes, table: IsoBox, places: Places): Boolean {
        val parts = children(bytes, table) ?: return false
        val offsets = parts.filter { it.type == "stco" || it.type == "co64" }
        val sizes = parts.filter { it.type == "stsz" || it.type == "stz2" }
        val chunking = parts.filter { it.type == "stsc" }

        if (parts.any { it.type == "saio" } || offsets.size > 1 || sizes.size > 1 || chunking.size > 1) {
            return false
        }

        // A track whose table says where no sample is, as a fragmented movie's, has none here.
        if (offsets.isEmpty() && sizes.isEmpty()) {
            return true
        }

        val chunkOffsets = offsets.singleOrNull()?.let { TableReader.of(bytes, it, if (it.type == "co64") 8 else 4) } ?: return false
        val sampleSizes = sizes.singleOrNull()?.let { SampleSizes.of(bytes, it) } ?: return false
        val chunks = chunkOffsets.count

        if (chunks == 0L) {
            return sampleSizes.count == 0L
        }

        // More chunks than there can be places is told from the table's count, before anything is kept of them.
        if (places.size + chunks > FRAME_PLACES_MOST) {
            return false
        }

        // Each run of chunks that hold as many samples: its first chunk, from 1, and how many each holds.
        val runs = chunking.singleOrNull()?.let { TableReader.of(bytes, it, 4, fields = 3) } ?: return false

        val runCount = runs.count / 3

        if (runCount == 0L || runCount > chunks) {
            return false
        }

        val firsts = LongArray(runCount.toInt())
        val each = LongArray(runCount.toInt())

        for (index in firsts.indices) {
            firsts[index] = runs.next()
            each[index] = runs.next()
            runs.next()

            val inOrder = if (index == 0) firsts[index] == 1L else firsts[index] > firsts[index - 1] && firsts[index] <= chunks

            if (!inOrder) {
                return false
            }
        }

        var run = 0
        var samples = 0L

        for (chunk in 1..chunks) {
            if (run + 1 < firsts.size && firsts[run + 1] == chunk) {
                run += 1
            }

            val at = chunkOffsets.next()
            samples += each[run]

            if (samples > sampleSizes.count || at < 0) {
                return false
            }

            val length = sampleSizes.next(each[run], bytes.size) ?: return false

            if (at + length > bytes.size || !places.add(at, length)) {
                return false
            }
        }

        // Every sample in a chunk: else the tables don't agree.
        return samples == sampleSizes.count
    }

    /** A fragment's runs of samples added to `places`: false when they can't be told ([framePlaces]). */
    private fun runPlaces(bytes: Bytes, fragment: IsoBox, defaults: Map<Long, Long>, places: Places): Boolean {
        // Where the track fragment before ended, which one without a base of its own starts from.
        var previous = fragment.start
        var first = true

        for (track in children(bytes, fragment) ?: return false) {
            if (track.type != "traf") {
                continue
            }

            val parts = children(bytes, track) ?: return false

            if (parts.any { it.type == "saio" }) {
                return false
            }

            // Its version and flags, its track, then each field its flags say it has: a base, a description, a duration, a size.
            val header = parts.singleOrNull { it.type == "tfhd" }?.let { bytes.read(it.body, minOf(it.end - it.body, 40L).toInt()) }?.takeIf { it.size >= 8 } ?: return false
            val flags = header.unsigned(1, 3)
            var at = 8
            val given = if (flags and 0x01 != 0L) header.takeIf { it.size >= at + 8 }?.unsigned(at, 8)?.also { at += 8 } ?: return false else null
            at += listOf(0x02L, 0x08L).count { flags and it != 0L } * 4
            val size = if (flags and 0x10 != 0L) header.takeIf { it.size >= at + 4 }?.unsigned(at, 4) ?: return false else defaults[header.unsigned(4, 4)]
            val base = given ?: if (flags and 0x20000 != 0L || first) fragment.start else previous
            var position = base
            first = false

            for (run in parts) {
                if (run.type != "trun") {
                    continue
                }

                // Its version and flags, how many samples, its data's offset from the base, a signed 32 bits, and its first sample's flags, when its flags say.
                val head = bytes.read(run.body, minOf(run.end - run.body, 12L).toInt()).takeIf { it.size >= 8 } ?: return false
                val runFlags = head.unsigned(1, 3)
                val count = head.unsigned(4, 4)

                if (runFlags and 0x01 != 0L) {
                    position = base + (head.takeIf { it.size >= 12 }?.unsigned(8, 4)?.toInt()?.toLong() ?: return false)
                }

                val entriesAt = 8L + listOf(0x01L, 0x04L).count { runFlags and it != 0L } * 4
                // Each sample's duration, size, flags and composition offset, as its flags say it has them.
                val fields = listOf(0x100L, 0x200L, 0x400L, 0x800L).filter { runFlags and it != 0L }
                val sizeField = fields.indexOf(0x200L)

                if (count * 4 * fields.size > run.end - run.body - entriesAt) {
                    return false
                }

                val length = when {
                    sizeField >= 0 -> {
                        val entries = TableReader(bytes, run.body + entriesAt, count * fields.size, 4)
                        var sum = 0L

                        for (sample in 0 until count) {
                            for (field in fields.indices) {
                                val value = entries.next()

                                if (field == sizeField) {
                                    sum += value
                                }
                            }

                            if (sum > bytes.size) {
                                return false
                            }
                        }

                        sum
                    }
                    count == 0L -> 0L
                    else -> (size ?: return false).let { if (it > 0 && count > bytes.size / it) return false else count * it }
                }

                if (position < 0 || position + length > bytes.size || !places.add(position, length)) {
                    return false
                }

                position += length
            }

            previous = position
        }

        return true
    }

    /** The first box of `type` in `parent`, or null when it has none, or they can't be read. */
    private fun child(bytes: Bytes, parent: IsoBox, type: String): IsoBox? = children(bytes, parent)?.firstOrNull { it.type == type }

    /** How much of a chunk table is read at a time: a whole number of entries of either size. */
    private const val CHUNKS_READ = 64L * 1024

    /**
     * A HEIF or AVIF picture's items, from its `meta` box's parts, or null
     * when they can't be read, or what each one is and where it is can't be
     * told: without its item information or locations (`iinf`, `iloc`), or
     * with two of either, or of its item data or data references (`idat`,
     * `dinf`), as readers may each take a different one; with two entries
     * or locations for one item; with a location for an item that has no
     * entry, which no reader shows and anything may be in; or with data
     * references that say anything ([referencesHere]), or an item in one
     * that isn't there. An entry of version 0 or 1, which has no type but a
     * content type, is a `mime` item's, as readers take it.
     */
    fun items(bytes: Bytes, parts: List<IsoBox>): List<HeifItem>? {
        if (ITEM_TABLES.any { table -> parts.count { it.type == table } > 1 }) {
            return null
        }

        val info = parts.firstOrNull { it.type == "iinf" } ?: return null
        val locations = parts.firstOrNull { it.type == "iloc" } ?: return null
        val types = itemTypes(bytes, info) ?: return null
        val data = parts.firstOrNull { it.type == "idat" }
        val references = parts.firstOrNull { it.type == "dinf" }?.let { referencesHere(bytes, it) ?: return null } ?: 0
        val placed = itemLocations(bytes, locations) ?: return null

        if (placed.distinctBy { it.id }.size != placed.size) {
            return null
        }

        return placed.map { location ->
            val (type, contentType) = types[location.id] ?: return null

            // Its data in this file, or in a reference to it, as data references that say nothing are.
            if (location.reference > references) {
                return null
            }

            HeifItem(location.id, type, contentType, places(bytes, location.method, location.ranges, data))
        }
    }

    /**
     * How many data references a `dinf` box holds (in its `dref`), when
     * none of them says anything past its version and flags: so each is
     * this very file, as its flag says, or no address at all. Null when one
     * says something, as an address or a path to another file, which would
     * go with the file and say where the data is instead, or when they
     * can't be read.
     */
    fun referencesHere(bytes: Bytes, information: IsoBox): Int? {
        val inside = children(bytes, information) ?: return null

        if (inside.any { it.type != "dref" } || inside.size > 1) {
            return null
        }

        val references = inside.firstOrNull() ?: return 0
        val count = bytes.read(references.body + 4, 4).takeIf { it.size == 4 }?.unsigned(0, 4) ?: return null
        val entries = children(bytes, references, skip = 8)?.takeIf { it.size.toLong() == count } ?: return null

        for (entry in entries) {
            if (entry.end - entry.body < 4 || entry.end - entry.body > REFERENCE_MOST) {
                return null
            }

            if (bytes.read(entry.body + 4, (entry.end - entry.body - 4).toInt()).any { it != 0.toByte() }) {
                return null
            }
        }

        return entries.size
    }

    /** An item's bytes, at most `most` of them, or null when they're more or can't be told. */
    fun itemBytes(bytes: Bytes, item: HeifItem, most: Int): ByteArray? {
        val ranges = item.ranges ?: return null

        if (ranges.sumOf { it.second } > most) {
            return null
        }

        // Each piece once, into one buffer: however many there are, nothing is copied again.
        val all = ByteArrayOutputStream(ranges.sumOf { it.second }.toInt())

        for ((at, length) in ranges) {
            all.write(bytes.read(at, length.toInt()))
        }

        return all.toByteArray()
    }

    /** Where an item's bytes are in the file, given how its place is told (`method`), or null when they can't be told. */
    private fun places(bytes: Bytes, method: Int, ranges: List<Pair<Long, Long>>, data: IsoBox?): List<Pair<Long, Long>>? = ranges.map { (offset, given) ->
        val (at, limit) = when (method) {
            0 -> offset to bytes.size
            1 -> (data ?: return null).let { it.body + offset to it.end }
            else -> return null
        }

        // A length of zero runs to the end of where the item is.
        val length = if (given == 0L) limit - at else given

        if (at < 0 || length < 0 || at + length > limit) {
            return null
        }

        at to length
    }

    /**
     * Where a HEIF or AVIF picture's items are named, from its `meta` box's
     * parts, or null when its item information can't be read. A name can
     * say anything, as where the picture was taken; readers go by an item's
     * type alone.
     */
    fun itemNames(bytes: Bytes, parts: List<IsoBox>): List<ItemName>? {
        val info = parts.firstOrNull { it.type == "iinf" } ?: return emptyList()
        return itemEntries(bytes, info)?.mapNotNull { it.name }
    }

    /**
     * Each item's type, and a `mime` item's content type, by id, or null
     * when two entries are of one item. An entry of version 0 or 1 is a
     * `mime` item's.
     */
    private fun itemTypes(bytes: Bytes, info: IsoBox): Map<Long, Pair<String, String>>? {
        val entries = itemEntries(bytes, info) ?: return null
        return entries.associate { it.id to (it.type to it.contentType) }.takeIf { it.size == entries.size }
    }

    /**
     * An item's entry in a picture's item information: its id, its type
     * (`mime` in versions 0 and 1, which have none but a content type), a
     * `mime` item's content type, and where it's named, when it is.
     */
    private class ItemEntry(val id: Long, val type: String, val contentType: String, val name: ItemName?)

    /** The entries of a picture's item information, or null when they can't be read. */
    private fun itemEntries(bytes: Bytes, info: IsoBox): List<ItemEntry>? {
        val head = bytes.read(info.body, 8)

        if (head.isEmpty()) {
            return null
        }

        val version = head.byteAt(0)
        val first = if (version == 0) 6 else 8
        val entries = mutableListOf<ItemEntry>()

        for (entry in children(bytes, info, skip = first) ?: return null) {
            if (entry.type != "infe") {
                continue
            }

            // Whole, however long the item's name is, so a content type after it is read where it is.
            val content = bytes.read(entry.body, minOf(entry.end - entry.body, ITEM_INFO_MOST).toInt())

            if (content.size < 4) {
                continue
            }

            // Its version and flags, its id and protection, and from version 2 on its type: then its name.
            val entryVersion = content.byteAt(0)
            val idSize = if (entryVersion < 3) 2 else 4
            val typeAt = 4 + idSize + 2
            val nameAt = if (entryVersion < 2) typeAt else typeAt + 4

            if (content.size < nameAt) {
                continue
            }

            val type = if (entryVersion < 2) "mime" else String(content, typeAt, 4, Charsets.ISO_8859_1)
            // Counted in bytes, as a name of letters of more than a byte is written, to the zero that ends it.
            val nameEnd = (nameAt until content.size).firstOrNull { content[it] == 0.toByte() } ?: content.size
            val contentType = if (type == "mime") content.textAt(nameEnd + 1) else ""
            val after = if (nameEnd < content.size) content.copyOfRange(nameEnd + 1, content.size) else ByteArray(0)
            val name = ItemName(entry.body + nameAt, entry.end, after).takeIf { nameEnd > nameAt }
            entries += ItemEntry(content.unsigned(4, idSize), type, contentType, name)
        }

        return entries
    }

    /**
     * Where an item is: its id, how its place is given (`method`), which of
     * the data references it's in (`reference`, 0 for this file), and the
     * places it's in.
     */
    private class ItemLocation(val id: Long, val method: Int, val reference: Int, val ranges: List<Pair<Long, Long>>)

    /** Each item's location. */
    private fun itemLocations(bytes: Bytes, locations: IsoBox): List<ItemLocation>? {
        val content = bytes.read(locations.body, minOf(locations.end - locations.body, 1L shl 20).toInt())

        if (content.size < 6) {
            return null
        }

        val version = content.byteAt(0)
        val offsetSize = content.byteAt(4) shr 4
        val lengthSize = content.byteAt(4) and 0x0F
        val baseSize = content.byteAt(5) shr 4
        val indexSize = if (version == 1 || version == 2) content.byteAt(5) and 0x0F else 0
        var position = 6

        fun next(size: Int): Long {
            if (size !in listOf(0, 2, 4, 8) || position + size > content.size) {
                throw IOException("Item locations that can't be read")
            }

            return content.unsigned(position, size).also { position += size }
        }

        return try {
            val count = next(if (version < 2) 2 else 4)
            val items = mutableListOf<ItemLocation>()
            // Places can take no bytes to say (an offset and a length of no size): as many as a picture has, and no more.
            var places = 0L

            if (count > ITEM_PLACES_MOST) {
                return null
            }

            repeat(count.toInt()) {
                val id = next(if (version < 2) 2 else 4)
                val method = if (version == 1 || version == 2) (next(2) and 0x0F).toInt() else 0
                val reference = next(2).toInt()
                val base = next(baseSize)
                val extents = next(2)
                places += extents

                if (places > ITEM_PLACES_MOST) {
                    throw IOException("More item places than a picture has")
                }

                val ranges = (0 until extents).map {
                    if (indexSize > 0) {
                        next(indexSize)
                    }

                    val offset = next(offsetSize)
                    val length = next(lengthSize)
                    base + offset to length
                }

                items += ItemLocation(id, method, reference, ranges)
            }

            items
        } catch (unreadable: IOException) {
            null
        }
    }
}

/**
 * Places in a file, each a start and a length, as many as [FRAME_PLACES_MOST]
 * at most, kept as numbers rather than objects: a long movie's chunks are
 * hundreds of thousands.
 */
internal class Places {
    var starts = LongArray(16)
        private set

    var ends = LongArray(16)
        private set

    var size = 0
        private set

    /** Adds the place of `length` bytes from `at`, unless it's empty: false when there are more than [FRAME_PLACES_MOST]. */
    fun add(at: Long, length: Long): Boolean {
        if (length <= 0) {
            return true
        }

        if (size == FRAME_PLACES_MOST) {
            return false
        }

        if (size == starts.size) {
            starts = starts.copyOf(size * 2)
            ends = ends.copyOf(size * 2)
        }

        starts[size] = at
        ends[size] = at + length
        size += 1
        return true
    }
}

/**
 * The numbers of a table, `count` of them, each of `size` bytes, from `at`,
 * read in order a window at a time: a table of a million samples is read
 * through once, a little at a time.
 */
internal class TableReader(private val bytes: Bytes, private var at: Long, val count: Long, private val size: Int) {
    private var window = ByteArray(0)
    private var inWindow = 0

    fun next(): Long {
        if (inWindow + size > window.size) {
            at += inWindow
            window = bytes.read(at, TABLE_WINDOW)
            inWindow = 0

            if (window.size < size) {
                throw IOException("A table that isn't whole")
            }
        }

        return window.unsigned(inWindow, size).also { inWindow += size }
    }

    companion object {
        /**
         * The table of a full box, its count of entries after its version
         * and flags, then its entries, each `fields` numbers of `size`
         * bytes, all of which it reads, or null when they don't fit in it.
         */
        fun of(bytes: Bytes, box: IsoBox, size: Int, fields: Int = 1): TableReader? {
            val count = bytes.read(box.body + 4, 4).takeIf { it.size == 4 }?.unsigned(0, 4) ?: return null
            return TableReader(bytes, box.body + 8, count * fields, size).takeIf { count * fields * size <= box.end - box.body - 8 }
        }

        private const val TABLE_WINDOW = 64 * 1024
    }
}

/** A track's samples' sizes, as its `stsz` or `stz2` says them, read in order. */
internal class SampleSizes private constructor(val count: Long, private val each: Long, private val table: TableReader?, private val bits: Int) {
    /** A nibble of `stz2`'s four bits a size, left from the byte before. */
    private var left = -1

    /** The sizes of the next `samples` samples together, or null when they'd come to more than `most`. */
    fun next(samples: Long, most: Long): Long? {
        if (table == null) {
            return if (each > 0 && samples > most / each) null else samples * each
        }

        var sum = 0L

        for (sample in 0 until samples) {
            sum += if (bits == 4) {
                if (left >= 0) {
                    left.toLong().also { left = -1 }
                } else {
                    table.next().let { byte -> left = (byte and 0x0F).toInt(); byte shr 4 }
                }
            } else {
                table.next()
            }

            if (sum > most) {
                return null
            }
        }

        return sum
    }

    companion object {
        /** The sizes `box` says, or null when it can't be read, or its sizes don't fit in it. */
        fun of(bytes: Bytes, box: IsoBox): SampleSizes? {
            val head = bytes.read(box.body, 12).takeIf { it.size == 12 } ?: return null
            val count = head.unsigned(8, 4)

            if (box.type == "stsz") {
                val each = head.unsigned(4, 4)
                val table = if (each == 0L) TableReader(bytes, box.body + 12, count, 4).takeIf { count * 4 <= box.end - box.body - 12 } ?: return null else null
                return SampleSizes(count, each, table, 32)
            }

            // `stz2`: a field size of 4, 8 or 16 bits, in the byte before its count.
            val bits = head.byteAt(7).takeIf { it in listOf(4, 8, 16) } ?: return null
            val bytesLong = (count * bits + 7) / 8

            if (bytesLong > box.end - box.body - 12) {
                return null
            }

            return SampleSizes(count, 0, TableReader(bytes, box.body + 12, if (bits == 4) bytesLong else count, maxOf(1, bits / 8)), bits)
        }
    }
}

/**
 * The most places a movie's frames, or a picture's items, may be in: an
 * hour of video with a chunk for each of its frames has about a hundred
 * thousand. More can't be read through, as what's kept of each, with the
 * patches between them, would take more memory than a phone may give.
 */
internal const val FRAME_PLACES_MOST = 1 shl 18

internal fun ByteArray.byteAt(index: Int): Int = this[index].toInt() and 0xFF

/** A big-endian number of `size` bytes from `at`. */
internal fun ByteArray.unsigned(at: Int, size: Int): Long {
    var value = 0L

    for (index in at until at + size) {
        value = (value shl 8) or byteAt(index).toLong()
    }

    return value
}

/** A little-endian number of `size` bytes from `at`, as RIFF, Ogg and APE write theirs. */
internal fun ByteArray.littleEndian(at: Int, size: Int): Long {
    var value = 0L

    for (index in at + size - 1 downTo at) {
        value = (value shl 8) or byteAt(index).toLong()
    }

    return value
}

/** Whether these bytes hold `text` from `at`, a letter a byte, as a file's signatures and four-letter names are. */
internal fun ByteArray.startsWith(text: String, at: Int = 0): Boolean =
    at >= 0 && at + text.length <= size && text.indices.all { this[at + it] == text[it].code.toByte() }

/** The text from `at` to the next zero byte, or the end. */
internal fun ByteArray.textAt(at: Int): String {
    if (at >= size) {
        return ""
    }

    val end = (at until size).firstOrNull { this[it] == 0.toByte() } ?: size
    return String(this, at, end - at, Charsets.UTF_8)
}

/**
 * The tables of a HEIF or AVIF picture's `meta` box that say what its items
 * are and where: each is there once at most.
 */
private val ITEM_TABLES = setOf("iinf", "iloc", "idat", "dinf")

/** The longest data reference read: one that says nothing is a few bytes. */
private const val REFERENCE_MOST = 64L * 1024

/** The most an item's information, its name and content type, is read of: kilobytes are plenty. */
private const val ITEM_INFO_MOST = 64L * 1024

/**
 * The most places a HEIF or AVIF picture's items may be in, together: a
 * phone's picture of 48 tiles has about 50. More can't be read through,
 * since each would be kept in memory while what goes is worked out.
 */
private const val ITEM_PLACES_MOST = 1L shl 16
