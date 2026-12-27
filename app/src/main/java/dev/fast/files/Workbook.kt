package dev.fast.files

import java.io.*
import java.time.LocalDate
import java.util.zip.*
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.*
import org.xml.sax.helpers.DefaultHandler

// Never use a name supplied by an archive as a filesystem path.
internal fun safeMember(name: String): Boolean =
    name.isNotBlank() &&
        !name.startsWith("/") &&
        '\\' !in name &&
        '\u0000' !in name &&
        name.split('/').none { it == ".." || it == "." } &&
        ':' !in name

internal fun ZipFile.readBounded(name: String, limit: Int): ByteArray {
    require(safeMember(name))
    val e = getEntry(name) ?: error("Missing archive member: $name")
    require(e.size in 0..limit.toLong()) { "This part exceeds the preview limit" }
    val data = ByteArray(e.size.toInt())
    getInputStream(e).use { input ->
        DataInputStream(input).readFully(data)
        check(input.read() == -1 && CRC32().apply { update(data) }.value == e.crc) {
            "Archive checksum failed"
        }
    }
    return data
}

private fun ZipFile.xml(
    path: String,
    start: (String, Attributes) -> Unit,
    finish: (String, String) -> Unit = { _, _ -> },
) {
    val source = readBounded(path, 12 * 1024 * 1024).toString(Charsets.UTF_8)
    require(
        !source.contains("<!DOCTYPE", true) &&
            !source.contains("<!ENTITY", true) &&
            '\u0000' !in source
    ) {
        "Unsafe or unsupported XML"
    }
    val parser =
        SAXParserFactory.newInstance()
            .apply {
                isNamespaceAware = true
                isValidating = false
            }
            .newSAXParser()
    parser.parse(
        InputSource(StringReader(source)),
        object : DefaultHandler() {
            val buf = StringBuilder()
            var depth = 0

            override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                error("External entities disabled")

            override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
                require(++depth <= 64)
                buf.setLength(0)
                start(local, attrs)
            }

            override fun characters(chars: CharArray, offset: Int, length: Int) {
                buf.append(chars, offset, length)
            }

            override fun endElement(uri: String, local: String, q: String) {
                finish(local, buf.toString())
                depth--
            }
        },
    )
}

internal fun letters(index: Int): String {
    var n = index + 1
    var result = ""
    while (n > 0) {
        n--
        result = ('A' + n % 26) + result
        n /= 26
    }
    return result
}

internal data class Sheet(val name: String, val file: String)

internal data class Table(
    val rows: List<Pair<Int, Map<Int, String>>>,
    val width: Int,
    val clipped: Boolean,
)

internal class Workbook(private val zip: ZipFile) {
    private val strings = mutableListOf<String>()
    private val formats = mutableListOf<Int>()
    val sheets = mutableListOf<Sheet>()
    private var epoch = LocalDate.of(1899, 12, 30)

    init {
        val targets = mutableMapOf<String, String>()
        zip.xml(
            "xl/_rels/workbook.xml.rels",
            { tag, a ->
                if (
                    tag == "Relationship" &&
                        a.getValue("Type")?.endsWith("/worksheet") == true &&
                        a.getValue("TargetMode") != "External"
                ) {
                    val target = a.getValue("Target")
                    val path = if (target.startsWith("/")) target.drop(1) else "xl/" + target
                    if (safeMember(path)) targets[a.getValue("Id")] = path
                }
            },
        )
        zip.xml(
            "xl/workbook.xml",
            { tag, a ->
                if (tag == "workbookPr" && a.getValue("date1904") in listOf("1", "true"))
                    epoch = LocalDate.of(1904, 1, 1)
                if (tag == "sheet") {
                    val id =
                        (0 until a.length)
                            .firstOrNull { a.getLocalName(it) == "id" }
                            ?.let { a.getValue(it) }
                    targets[id]?.let { sheets.add(Sheet(a.getValue("name"), it)) }
                }
            },
        )
        require(sheets.isNotEmpty()) { "No worksheets found" }
        if (zip.getEntry("xl/sharedStrings.xml") != null) {
            val text = StringBuilder()
            zip.xml(
                "xl/sharedStrings.xml",
                { t, _ -> if (t == "si") text.setLength(0) },
                { t, v ->
                    if (t == "t") text.append(v)
                    if (t == "si") {
                        require(strings.size < 150000) { "Shared text limit exceeded" }
                        strings.add(text.toString())
                    }
                },
            )
        }
        if (zip.getEntry("xl/styles.xml") != null) {
            val custom = mutableMapOf<Int, Int>()
            var inCell = false
            zip.xml(
                "xl/styles.xml",
                { t, a ->
                    if (t == "cellXfs") inCell = true
                    if (t == "numFmt") {
                        val id = a.getValue("numFmtId")?.toIntOrNull()
                        val code = a.getValue("formatCode").orEmpty().lowercase()
                        if (id != null)
                            custom[id] =
                                when {
                                    "yy" in code && "d" in code -> 14
                                    "%" in code -> 10
                                    else -> id
                                }
                    }
                    if (inCell && t == "xf") {
                        val id = a.getValue("numFmtId")?.toIntOrNull() ?: 0
                        formats.add(custom[id] ?: id)
                    }
                },
                { t, _ -> if (t == "cellXfs") inCell = false },
            )
        }
    }

    private fun display(raw: String, type: String, style: Int): String {
        return when (type) {
            "s" -> strings.getOrNull(raw.toIntOrNull() ?: -1) ?: ""
            "b" -> if (raw == "1") "TRUE" else "FALSE"
            "n",
            "" ->
                when (formats.getOrNull(style)) {
                    in 14..17,
                    22 ->
                        raw.toDoubleOrNull()
                            ?.takeIf { it in 0.0..2958465.0 }
                            ?.let { epoch.plusDays(it.toLong()).toString() } ?: raw
                    9,
                    10 ->
                        raw.toBigDecimalOrNull()
                            ?.takeIf { it.scale() in -100..100 }
                            ?.movePointRight(2)
                            ?.stripTrailingZeros()
                            ?.toPlainString()
                            ?.plus("%") ?: raw
                    else -> raw
                }
            else -> raw
        }
    }

    fun read(index: Int): Table {
        val rows = mutableListOf<Pair<Int, Map<Int, String>>>()
        var row = mutableMapOf<Int, String>()
        var number = 0
        var col = -1
        var width = 1
        var type = ""
        var style = 0
        var clipped = false
        var count = 0
        var formula = ""
        val cell = StringBuilder()
        zip.xml(
            sheets[index].file,
            { tag, a ->
                when (tag) {
                    "row" -> {
                        number = a.getValue("r")?.toIntOrNull() ?: number + 1
                        row = mutableMapOf()
                        col = -1
                    }
                    "c" -> {
                        val ref = a.getValue("r")?.takeWhile { it in 'A'..'Z' }.orEmpty()
                        col =
                            if (ref.isEmpty()) col + 1
                            else ref.take(4).fold(0) { x, ch -> x * 26 + (ch - 'A' + 1) } - 1
                        type = a.getValue("t").orEmpty()
                        style = a.getValue("s")?.toIntOrNull() ?: 0
                        cell.setLength(0)
                        formula = ""
                    }
                }
            },
            { tag, v ->
                when (tag) {
                    "v",
                    "t" -> cell.append(v)
                    "f" -> formula = "=" + v
                    "c" -> {
                        if (col !in 0..255 || rows.size >= 5000 || count >= 100000) clipped = true
                        else {
                            val value =
                                if (cell.isEmpty()) formula
                                else display(cell.toString(), type, style)
                            if (value.isNotEmpty()) {
                                if (value.length > 4096) clipped = true
                                row[col] = value.take(4096)
                                width = maxOf(width, col + 1)
                                count++
                            }
                        }
                    }
                    "row" -> if (row.isNotEmpty()) rows.add(number to row)
                }
            },
        )
        return Table(rows, width, clipped)
    }
}
