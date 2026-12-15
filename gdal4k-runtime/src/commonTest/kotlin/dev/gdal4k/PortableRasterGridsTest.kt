package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableRasterGridsTest {
    private val raster = DatasetOpenOptions(kind = DatasetKind.Raster)
    private val samples = doubleArrayOf(1.0, 2.0, 3.0, 4.0)

    // GDAL: SNODAS | Resolve the header's data file and decode big-endian signed snow samples and NoData.
    @Test fun snodasReadsSignedSnowDepth() = runTest(timeout = 120.seconds) {
        val header = """
            Format version: NOHRSC GIS/RS raster file v1.1
            Data file pathname: snow.dat
            Number of columns: 2
            Number of rows: 2
            Data type: integer
            Data bytes per pixel: 2
            Projected: no
            Horizontal datum: WGS84
            No data value: -1
        """.trimIndent() + "\n"
        val data = GdalFile("snow.dat", byteArrayOf(0, 1, 1, 0, -1, -1, 0, 4))
        grid("SNODAS", GdalFile("snow.hdr", header.encodeToByteArray()), data,
            expected = doubleArrayOf(1.0, 256.0, -1.0, 4.0)) {
            assertEquals(-1.0, it.getNoDataValue())
        }
    }

    // GDAL: KRO | Translate and reopen a byte raster.
    @Test fun kroRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("KRO", "grid.kro")
    }

    // GDAL: ROI_PAC | Round-trip signed DEM samples with the resource sidecar.
    @Test fun roiPacRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("ROI_PAC", "grid.dem", GdalDataType.Int16, value = -7.0)
    }

    // GDAL: RRASTER | Reopen the R raster header and its signed grid data.
    @Test fun rRasterRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("RRASTER", "grid.grd", GdalDataType.Int16, value = -7.0)
    }

    // GDAL: BYN | Decode a little-endian Canadian geoid grid with two arc-second spacing.
    @Test fun bynReadsGeoidSamples() = runTest(timeout = 120.seconds) {
        val header = ByteArray(80).apply {
            // South and west are zero. Bounds and increments are in arc-seconds.
            int32(4, 2)
            int32(12, 2)
            int16(16, 2)
            int16(18, 2)
            float64(24, 1.0)
            int16(32, 2)
            int16(48, 1)
        }
        grid("BYN", GdalFile("grid.byn", header + byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)))
    }

    // GDAL: NOAA_B | Read south-first floating-point rows with Fortran record lengths.
    @Test fun noaaReadsFramedRows() = runTest(timeout = 120.seconds) {
        grid("NOAA_B", GdalFile("grid.b", geoid(framed = true)))
    }

    // GDAL: NSIDCbin | Verify sea ice concentration samples, scale and missing value.
    @Test fun nsidcReadsIceConcentration() = runTest(timeout = 120.seconds) {
        val header = ByteArray(300).apply {
            ascii(0, "00255")
            ascii(6, "00002")
            ascii(12, "00002")
            ascii(102, " 2025")
            ascii(230, "ARCTIC")
        }
        grid("NSIDCbin", GdalFile("ice.bin", header + byteArrayOf(1, -1, 2, 3)),
            expected = doubleArrayOf(1.0, 255.0, 2.0, 3.0)) {
            assertEquals(255.0, it.getNoDataValue())
            assertEquals(0.4, it.getScale())
        }
    }

    // GDAL: RIK | Decode one uncompressed RIK3 block of palette indices.
    @Test fun rikReadsIndexedBlock() = runTest(timeout = 120.seconds) {
        val header = buildString {
            append("RIK3")
            for (field in listOf("Nord", "RT90", "", "6530000", "1530000")) {
                append(field.length.toChar())
                append('\u0000')
                append(field)
            }
        }.encodeToByteArray()
        // Scale, meters per pixel, block size, block counts, bit depth and compression.
        val block = ByteArray(27).apply {
            listOf(50000, 1, 2, 2, 1, 1).forEachIndexed { i, value -> int32(i * 4, value) }
            this[24] = 8
        }
        val palette = ByteArray(256 * 3) { (it / 3).toByte() }
        grid("RIK", GdalFile("map.rik", header + block + palette + byteArrayOf(1, 2, 3, 4)))
    }

    // GDAL: USGSDEM | Reconstruct terrain rows from two south-first fixed-width elevation profiles.
    @Test fun usgsDemReadsColumnProfiles() = runTest(timeout = 120.seconds) {
        fun fields(width: Int, vararg values: Int) = values.joinToString("") { it.toString().padStart(width) }
        // A record with geographic corners in arc-seconds and two B records, one per column.
        val header = " ".repeat(144) + fields(6, 1, 1, 0, 0) + fields(24, 0).repeat(15) +
            fields(6, 3, 2, 4) + fields(24, 36000, 144000, 36000, 144001, 36001, 144001, 36001, 144000, 1, 4, 0) +
            fields(6, 0) + fields(12, 1, 1, 1) + fields(6, 1, 2)
        fun profile(i: Int) = fields(6, 1, i, 2, 1) + fields(24, 35999 + i, 144000, 0, i, i + 2) +
            fields(6, i + 2, i)
        val dem = listOf(header, profile(1), profile(2)).joinToString("") { it.padEnd(1024) }
        grid("USGSDEM", GdalFile("terrain.dem", dem.encodeToByteArray()))
    }

    // GDAL: GXF | Read a text grid and apply the declared south-to-north row order.
    @Test fun gxfReadsOrientedGrid() = runTest(timeout = 120.seconds) {
        val text = "#TITLE\nSample\n#POINTS\n2\n#ROWS\n2\n#PTSEPARATION\n1\n#RWSEPARATION\n1\n" +
            "#XORIGIN\n5\n#YORIGIN\n10\n#SENSE\n1\n#GRID\n3 4\n1 2\n"
        grid("GXF", GdalFile("grid.gxf", text.encodeToByteArray()))
    }

    // GDAL: NWT_GRD | Recover numeric elevations from Northwood's fourth band.
    @Test fun northwoodReadsElevationBand() = runTest(timeout = 120.seconds) {
        // Zero is reserved for NoData. Sample codes 2 through 5 represent elevations 1 through 4.
        val data = northwoodHeader("HGPC1") + byteArrayOf(2, 0, 3, 0, 4, 0, 5, 0)
        grid("NWT_GRD", GdalFile("height.grd", data), band = 4)
    }

    // GDAL: NWT_GRC | Read class codes and resolve a class label from the embedded dictionary.
    @Test fun northwoodReadsClassification() = runTest(timeout = 120.seconds) {
        val header = northwoodHeader("HGPC8").apply { this[1023] = 2 }
        val dictionary = byteArrayOf(1, 0, 1, 0, 0, 32, 48, 64, 0, 4, 0) + "rock".encodeToByteArray()
        grid("NWT_GRC", GdalFile("cover.grc", header + byteArrayOf(1, 0, 0, 1) + dictionary),
            expected = doubleArrayOf(1.0, 0.0, 0.0, 1.0)) {
            assertEquals("rock", it.getCategoryNames()[1])
        }
    }

    private val tileTransform = doubleArrayOf(10.0, 0.001, 0.0, 40.0, 0.0, -0.001)

    // GDAL: ADRG | Follow a GEN record to an IMG tile and verify all three planar color bands.
    @Test fun adrgReadsRgbTile() = runTest(timeout = 120.seconds) {
        Gdal4k.runtime().openDataset(mapTile(rgb = true), raster).use { tile ->
            assertEquals("ADRG", tile.getDriverShortName())
            assertContentEquals(tileTransform, tile.getGeoTransform())
            assertEquals(3, tile.getRasterCount())
            for (band in 1..3) {
                assertContentEquals(DoubleArray(128 * 128) { band.toDouble() }, tile.readRaster(band))
            }
        }
    }

    // GDAL: SRP | Read an ASRP image tile and its QAL color table.
    @Test fun srpReadsIndexedTileAndPalette() = runTest(timeout = 120.seconds) {
        Gdal4k.runtime().openDataset(mapTile(rgb = false), raster).use { tile ->
            assertEquals("SRP", tile.getDriverShortName())
            assertContentEquals(tileTransform, tile.getGeoTransform())
            assertEquals(1, tile.getRasterCount())
            assertContentEquals(DoubleArray(128 * 128) { 1.0 }, tile.readRaster())
            requireNotNull(tile.getRasterBand(1)).use { band ->
                requireNotNull(band.getColorTable()).use { palette ->
                    assertEquals(ColorEntry(16, 32, 64), palette.getColorEntry(1))
                }
            }
        }
    }

    // GDAL: SAGA | Reopen a signed grid with its SAGA header.
    @Test fun sagaRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("SAGA", "grid.sdat", GdalDataType.Int16, value = -7.0)
    }

    // GDAL: XYZ | Export and reassemble a regular grid of XYZ points.
    @Test fun xyzRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("XYZ", "grid.xyz", GdalDataType.Float32, value = 7.25)
    }

    // GDAL: HF2 | Round-trip floating-point heights.
    @Test fun hf2RoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("HF2", "grid.hf2", GdalDataType.Float32, value = 7.25)
    }

    // GDAL: CTG | Decode the six thematic attributes of one UTM grid cell.
    @Test fun ctgReadsCellAttributes() = runTest(timeout = 120.seconds) {
        val records = ByteArray(6 * 80) { 32 }.apply {
            ascii(0, "1")
            ascii(20, "1")
            ascii(35, "100")
            ascii(50, "32")
            ascii(80, "    1".repeat(4))
            ascii(280, "500000")
            ascii(290, "4000000")
            ascii(320, "Land cover")
            ascii(400, " 32  500050 3999950 " + (1..6).joinToString("") { it.toString().padStart(10) })
        }
        Gdal4k.runtime().openDataset("grid_cell", records, raster).use { dataset ->
            assertEquals("CTG", dataset.getDriverShortName())
            assertEquals(6, dataset.getRasterCount())
            for (i in 1..6) assertContentEquals(doubleArrayOf(i.toDouble()), dataset.readRaster(i))
        }
    }

    // GDAL: ZMap | Translate and reopen a fractional ASCII grid.
    @Test fun zMapRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("ZMap", "grid.dat", GdalDataType.Float32, value = 7.25)
    }

    // GDAL: NGSGEOID | Read south-first geoid heights from an unframed binary grid.
    @Test fun ngsReadsGeoidSamples() = runTest(timeout = 120.seconds) {
        grid("NGSGEOID", GdalFile("grid.bin", geoid(framed = false)))
    }

    // GDAL: IRIS | Decode radar reflectivity codes into dBZ and restore north-first rows.
    @Test fun irisReadsReflectivity() = runTest(timeout = 120.seconds) {
        val header = ByteArray(640).apply {
            int16(0, 27)
            int16(12, 26)
            int16(24, 1)
            int16(38, 2025)
            int16(40, 12)
            int16(42, 1)
            int32(112, 2)
            int32(116, 2)
            int32(120, 1)
            int16(142, 2)
        }
        grid("IRIS", GdalFile("radar.ppi", header + byteArrayOf(70, 72, 66, 68)))
    }

    // GDAL: PRF | Resolve the XML channel and tile definitions to a local TIFF.
    @Test fun prfReadsTiledImage() = runTest(timeout = 120.seconds) {
        val xml = """
            <phini><s n="Width" v="2"/><s n="Height" v="2"/><s n="QChans" v="1"/>
              <s n="ChannelsInfo"><s n="type" v="U"/><s n="bytes_ps" v="1"/></s>
              <s n="tile"><s n="Width" v="2"/><s n="Height" v="2"/></s>
            </phini>
        """.trimIndent()
        catalog("PRF", "catalog.prf", "catalog/tile.tif") { xml }
    }

    // GDAL: SIGDEM | Translate and reopen fractional elevations.
    @Test fun sigdemRoundTrip() = runTest(timeout = 120.seconds) {
        withPortableGrid("SIGDEM", "grid.sigdem", GdalDataType.Float32, value = 7.25)
    }

    // GDAL: TGA | Decode top-origin eight-bit grayscale rows.
    @Test fun tgaReadsGrayscale() = runTest(timeout = 120.seconds) {
        val header = ByteArray(18).apply {
            this[2] = 3
            int16(12, 2)
            int16(14, 2)
            this[16] = 8
            this[17] = 32
        }
        grid("TGA", GdalFile("gray.tga", header + byteArrayOf(1, 2, 3, 4)))
    }

    // GDAL: STACTA | Expand a tiled asset URL template against a local tile matrix set.
    @Test fun stacTiledAssetsReadsLocalTile() = runTest(timeout = 120.seconds) {
        catalog("STACTA", "tiles.json", "tile_0_0_0.tif") { dir ->
            """
                {"stac_version":"1.0.0","stac_extensions":["tiled-assets"],
                 "properties":{"tiles:tile_matrix_sets":{"test":{
                   "id":"test","crs":"EPSG:4326","tileMatrices":[{
                     "id":"0","pointOfOrigin":[40,10],"scaleDenominator":99392402.4939944,
                     "cellSize":0.25,"matrixWidth":1,"matrixHeight":1,"tileWidth":2,"tileHeight":2
                   }]}}},
                 "asset_templates":{"data":{"href":"$dir/tile_{TileMatrix}_{TileRow}_{TileCol}.tif"}}}
            """.trimIndent()
        }
    }

    // GDAL: STACIT | Read a projected feature collection's local TIFF asset through its mosaic.
    @Test fun stacItemsReadsLocalAsset() = runTest(timeout = 120.seconds) {
        catalog("STACIT", "items.json", "tile.tif") { dir ->
            """
                {"type":"FeatureCollection","features":[{
                  "type":"Feature","id":"a","stac_version":"1.0.0","stac_extensions":["proj"],
                  "properties":{"proj:epsg":4326,"proj:shape":[2,2],"proj:transform":[0.25,0,10,0,-0.25,40],
                                "datetime":"2020-10-10T00:00:00Z"},
                  "assets":{"data":{"href":"$dir/tile.tif","type":"image/tiff"}}
                }]}
            """.trimIndent()
        }
    }

    private suspend fun grid(
        driver: String,
        main: GdalFile,
        vararg sidecars: GdalFile,
        expected: DoubleArray = samples,
        band: Int = 1,
        checkBand: suspend (Band) -> Unit = {},
    ) {
        val files = GdalFiles(main.name, listOf(main, *sidecars))
        Gdal4k.runtime().openDataset(files, raster).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(2, dataset.getRasterXSize())
            assertEquals(2, dataset.getRasterYSize())
            assertContentEquals(expected, dataset.readRaster(band))
            requireNotNull(dataset.getRasterBand(band)).use { checkBand(it) }
        }
    }

    private suspend fun catalog(driver: String, name: String, tile: String, description: (String) -> String) {
        val runtime = Gdal4k.runtime()
        val dir = "/vsimem/$datasetOutputPrefix-$driver"
        val tif = requireNotNull(runtime.getDriver("MEM")).use { mem ->
            requireNotNull(mem.create("", 2, 2, 1, GdalDataType.Byte)).use { source ->
                assertEquals(0, source.setProjection("EPSG:4326"))
                assertEquals(0, source.setGeoTransform(doubleArrayOf(10.0, 0.25, 0.0, 40.0, 0.0, -0.25)))
                assertEquals(0, source.writeRaster(samples))
                source.translate("GTiff", "tile.tif", emptyList()).mainFile()
            }
        }
        try {
            runtime.writeMemoryFile("$dir/$tile", tif.bytes)
            runtime.writeMemoryFile("$dir/$name", description(dir).encodeToByteArray())
            runtime.openDataset("$dir/$name", raster).use { dataset ->
                assertEquals(driver, dataset.getDriverShortName())
                assertEquals(2, dataset.getRasterXSize())
                assertEquals(2, dataset.getRasterYSize())
                assertContentEquals(samples, dataset.readRaster())
            }
        } finally {
            runtime.deleteMemoryFile(dir)
        }
    }

    // NOAA_B and NGSGEOID share the same south-west origin, spacing, dimensions and sample format.
    private fun geoid(framed: Boolean): ByteArray {
        fun record(bytes: ByteArray): ByteArray {
            if (!framed) return bytes
            val size = ByteArray(4).apply { int32(0, bytes.size) }
            return size + bytes + size
        }
        val header = ByteArray(44).apply {
            float64(0, 40.0)
            float64(8, 10.0)
            float64(16, 0.25)
            float64(24, 0.25)
            int32(32, 2)
            int32(36, 2)
            int32(40, 1)
        }
        fun row(a: Float, b: Float) = ByteArray(8).apply {
            int32(0, a.toBits())
            int32(4, b.toBits())
        }
        return record(header) + record(row(3f, 4f)) + record(row(1f, 2f))
    }

    private fun northwoodHeader(magic: String) = ByteArray(1024).apply {
        ascii(0, magic)
        int32(5, 1f.toBits())
        int16(9, 2)
        int16(11, 2)
        // X and Y range from 0 to 1. The 16-bit Z scale spans 0 to 65534.
        float64(21, 1.0)
        float64(37, 1.0)
        int32(49, 65534f.toBits())
        int32(57, 65534f.toBits())
    }

    // A single 128x128 ISO 8211 tile. ADRG stores RGB planes, ASRP stores indices into a QAL palette.
    private fun mapTile(rgb: Boolean): GdalFiles {
        val definition = "2L   06"
        val data = " D     "
        val id = "1000;&Record\u001fRTY!RID\u001f(A(3),A(2))"
        val cornerNames = if (rgb) "!SWO!SWA!NWO!NWA!NEO!NEA!SEO!SEA" else ""
        val cornerTypes = if (rgb) "A(11),A(10),".repeat(4) else ""
        val corners = if (rgb) {
            "+0100000.00+395219.20+0100000.00+400000.00+0100740.80+400000.00+0100740.80+395219.20"
        } else ""
        // ADRG encodes degrees/minutes/seconds and ASRP encodes total arc-seconds.
        val origin = if (rgb) "+0100000.00+400000.00" else "+036000.000+144000.00"
        val description = isoRecord(definition,
            "000" to "      General",
            "001" to id,
            "DSI" to "1000;&Dataset\u001fPRT!NAM\u001f(A(4),A(8))",
            "GEN" to ("1600;&General\u001fSTR!LOD!LAD!UNIloa$cornerNames!SCA!ZNA!PSP!IMR!ARV!BRV!LSO!PSO!TXT" +
                "\u001f(I(1),2R(6),I(3),${cornerTypes}I(9),I(2),R(5),A(1),2I(8),A(11),A(10),A(64))"),
            "SPR" to ("1600;&Parameters\u001fNUL!NUS!NLL!NLS!NFL!NFC!PNC!PNL!COD!ROD!POR!PCB!PVB!BAD!TIF" +
                "\u001f(4I(6),2I(3),2I(6),5I(1),A(12),A(1))"),
            "BDF" to "2600;&Band\u001f*BID!WS1!WS2\u001f(A(5),I(5),I(5))",
        ) + isoRecord(data,
            "001" to "GIN01",
            "DSI" to if (rgb) "ADRGABCDEF01" else "ASRPABCDEF01",
            "GEN" to ((if (rgb) "3" else "4") + "0099.90099.9016" + corners +
                "00111217801100.0N0036000000360000" + origin + " ".repeat(64)),
            "SPR" to "00000000012700012700000000100100012800012801008ABCDEF01.IMGN",
            "BDF" to if (rgb) "Red  0000000000Green0000000000Blue 0000000000" else "Index0000000000",
        )
        val planes = if (rgb) 1..3 else 1..1
        val image = isoRecord(definition,
            "000" to "      Image",
            "001" to id,
            "PAD" to "1000;&Padding\u001fPAD\u001f(A)",
            "SCN" to "2000;&Pixel\u001f*PIX\u001f(A(1))",
        ) + isoRecord(data,
            "001" to "IMG01",
            "PAD" to " ".repeat(8),
            "SCN" to planes.joinToString("") { it.toChar().toString().repeat(128 * 128) },
        )
        val gen = GdalFile("ABCDEF01.GEN", description.encodeToByteArray())
        val img = GdalFile("ABCDEF01.IMG", image.encodeToByteArray())
        if (rgb) return GdalFiles(gen.name, listOf(gen, img))
        val quality = isoRecord(definition,
            "000" to "      Quality",
            "001" to id,
            "COL" to "2600;&Color\u001f*CCD!NSR!NSG!NSB\u001f(4I(3))",
        ) + isoRecord(data, "001" to "QAL01", "COL" to "001016032064")
        val qal = GdalFile("ABCDEF01.QAL", quality.encodeToByteArray())
        return GdalFiles(img.name, listOf(img, gen, qal))
    }

    // Each ASCII directory entry contains a 3-byte tag, a 5-digit length and a 5-digit offset.
    private fun isoRecord(kind: String, vararg fields: Pair<String, String>): String {
        fun digits(n: Int) = n.toString().padStart(5, '0')
        val start = 24 + 13 * fields.size + 1
        val directory = StringBuilder()
        val body = StringBuilder()
        for ((tag, value) in fields) {
            directory.append(tag).append(digits(value.length + 1)).append(digits(body.length))
            body.append(value).append('\u001e')
        }
        return digits(start + body.length) + kind + digits(start) + "   5503" + directory + '\u001e' + body
    }

    private fun ByteArray.ascii(offset: Int, text: String) {
        text.encodeToByteArray().copyInto(this, offset)
    }

    // Explicit little-endian fields keep these synthetic files independent of the host.
    private fun ByteArray.int16(offset: Int, value: Int) {
        this[offset] = value.toByte()
        this[offset + 1] = (value ushr 8).toByte()
    }

    private fun ByteArray.int32(offset: Int, value: Int) {
        int16(offset, value)
        int16(offset + 2, value ushr 16)
    }

    private fun ByteArray.float64(offset: Int, value: Double) {
        val bits = value.toBits()
        int32(offset, bits.toInt())
        int32(offset + 4, (bits ushr 32).toInt())
    }
}
