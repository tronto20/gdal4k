package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableRasterTilesTest {
    private val raster = DatasetOpenOptions(kind = DatasetKind.Raster)
    private val samples = ByteArray(12) { (it + 1).toByte() }
    private val pgm = GdalFile("layer.pgm", "P5\n4 3\n255\n".encodeToByteArray() + samples)
    private val band = GdalFile("band.dat", samples)

    private fun textFile(name: String, text: String) = GdalFile(name, text.encodeToByteArray())

    private fun bundle(main: GdalFile, vararg others: GdalFile) =
        GdalFiles(main.name, listOf(main, *others))

    private suspend fun pixels(
        driver: String,
        files: GdalFiles,
        width: Int = 4,
        height: Int = 3,
        bands: Int = 1,
        window: RasterWindow? = null,
        expected: DoubleArray = DoubleArray((window?.width ?: width) * (window?.height ?: height)) { it + 1.0 },
    ) {
        Gdal4k.runtime().openDataset(files, raster).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(width, dataset.getRasterXSize())
            assertEquals(height, dataset.getRasterYSize())
            assertEquals(bands, dataset.getRasterCount())
            assertContentEquals(expected, dataset.readRaster(window = window), driver)
        }
    }

    private suspend fun encode(driver: String, name: String, vararg args: String): GdalFiles =
        Gdal4k.runtime().openDataset(pgm, raster).use { source ->
            val bounds = listOf("-a_srs", "EPSG:4326", "-a_ullr", "10", "40", "11", "39.25")
            source.translate(driver, name, bounds + args)
        }

    private fun ByteArray.intLE(offset: Int, value: Int) {
        repeat(4) { this[offset + it] = (value ushr (8 * it)).toByte() }
    }

    private fun ByteArray.floatLE(offset: Int, value: Float) = intLE(offset, value.toBits())

    private fun complexPixels(offset: Int = 0) = ByteArray(12 * 8).apply {
        // Big-endian complex float pairs with zero imaginary components.
        repeat(12) { pixel ->
            val real = (offset + pixel + 1).toFloat().toBits()
            repeat(4) { this[pixel * 8 + it] = (real ushr (24 - 8 * it)).toByte() }
        }
    }

    // GDAL: TSX | Resolve a TerraSAR-X detected image component and read its samples.
    @Test fun terraSarImageComponent() = runTest(timeout = 120.seconds) {
        val xml = """
            <level1Product>
              <productComponents><imageData><polLayer>HH</polLayer><file>
                <location><path>.</path><filename>layer.pgm</filename></location>
              </file></imageData></productComponents>
              <productInfo><sceneInfo/><imageDataInfo><imageDataType>DETECTED</imageDataType>
                <imageRaster><numberOfRows>3</numberOfRows><numberOfColumns>4</numberOfColumns></imageRaster>
              </imageDataInfo></productInfo>
            </level1Product>
        """.trimIndent()
        pixels("TSX", bundle(textFile("TSX1_SAR.xml", xml), pgm))
    }

    // GDAL: COASP | Read the real component of big-endian HH radar samples from a companion file.
    @Test fun coaspRadarChannel() = runTest(timeout = 120.seconds) {
        val header = "time_first_datarec 0\nnumber_lines 3\nnumber_samples 4\n".padEnd(256)
        pixels("COASP", bundle(textFile("radarhh01.hdr", header), GdalFile("radarhh.rc", complexPixels())))
    }

    // GDAL: MAP | Resolve an OziExplorer map image and read its referenced raster.
    @Test fun oziExplorerMap() = runTest(timeout = 120.seconds) {
        val map = """
            OziExplorer Map Data File Version 2.2
            Sample map
            layer.pgm
            1 ,Map Code,
            WGS 84,WGS 84,   0.0000,   0.0000,WGS 84
            Reserved 1
            Reserved 2
            Magnetic Variation,,,E
            Map Projection,Latitude/Longitude,PolyCal,No,AutoCalOnly,No,BSBUseWPX,No
        """.trimIndent() + "\n"
        pixels("MAP", bundle(textFile("layer.map", map), pgm))
    }

    // GDAL: KMLSUPEROVERLAY | Write a KMZ with PNG tiles and read the red channel from the archive.
    @Test fun superOverlayArchive() = runTest(timeout = 120.seconds) {
        val kmz = encode("KMLSUPEROVERLAY", "sample.kmz", "-co", "FORMAT=PNG")
        pixels("KMLSUPEROVERLAY", kmz, bands = 4)
    }

    // GDAL: PDF | Encode a geospatial PDF and check the embedded grayscale pixels and EPSG code.
    @Test fun geospatialPdfWriter() = runTest(timeout = 120.seconds) {
        requireNotNull(Gdal4k.runtime().getDriver("PDF")).use { assertEquals("PDF", it.getShortName()) }
        val document = encode("PDF", "sample.pdf", "-co", "COMPRESS=NONE").mainFile().bytes.decodeToString()
        assertTrue(document.startsWith("%PDF-"))
        assertContains(document, "/EPSG 4326")
        assertContains(document, "/Subtype /Image")
        assertContains(document, "stream\n" + samples.decodeToString() + "endstream")
        assertTrue(document.trimEnd().endsWith("%%EOF"))
    }

    // GDAL: MBTiles | Reproject a geographic raster to Web Mercator tiles and verify nearest-neighbor samples.
    @Test fun mbTilesReprojection() = runTest(timeout = 120.seconds) {
        val tiles = encode("MBTiles", "sample.mbtiles", "-co", "TILE_FORMAT=PNG", "-co", "RESAMPLING=NEAREST")
        pixels("MBTiles", tiles, 3, 2, 4, expected = doubleArrayOf(1.0, 3.0, 4.0, 5.0, 7.0, 8.0))
    }

    // GDAL: CALS | Convert a one-bit TIFF to CALS and verify white-is-zero pixel polarity.
    @Test fun calsBilevelImage() = runTest(timeout = 120.seconds) {
        val pattern = byteArrayOf(1, 0, 1, 0, 0, 1, 0, 1, 1, 1, 0, 0)
        val runtime = Gdal4k.runtime()
        val tiff = runtime.openDataset("mask.pgm", "P5\n4 3\n255\n".encodeToByteArray() + pattern, raster).use {
            it.translate("GTiff", "mask.tif", listOf("-co", "NBITS=1"))
        }
        val cals = runtime.openDataset(tiff, raster).use { it.translate("CALS", "mask.cal", emptyList()) }
        pixels("CALS", cals, expected = DoubleArray(12) { 1.0 - pattern[it] })
    }

    // GDAL: WMTS | Discover two named layers from a local capabilities document without fetching tiles.
    @Test fun wmtsLayerDiscovery() = runTest(timeout = 120.seconds) {
        fun layer(id: String) = """
            <Layer><Identifier>$id</Identifier><Style><Identifier>default</Identifier></Style>
              <TileMatrixSetLink><TileMatrixSet>W</TileMatrixSet></TileMatrixSetLink>
            </Layer>
        """.trimIndent()
        val xml = """
            <Capabilities xmlns="http://www.opengis.net/wmts/1.0"><Contents>
            ${layer("East")}${layer("West")}
            <TileMatrixSet><Identifier>W</Identifier></TileMatrixSet>
            </Contents></Capabilities>
        """.trimIndent().trimStart()
        Gdal4k.runtime().openDataset(textFile("wmts.xml", xml), raster).use {
            assertEquals("WMTS", it.getDriverShortName())
            assertEquals("Layer East", it.getMetadataItem("SUBDATASET_1_DESC", "SUBDATASETS"))
            assertEquals("Layer West", it.getMetadataItem("SUBDATASET_2_DESC", "SUBDATASETS"))
        }
    }

    // GDAL: SENTINEL2 | Extract the granule identifier and cloud percentage from Level-1B metadata.
    @Test fun sentinelGranuleMetadata() = runTest(timeout = 120.seconds) {
        val xml = """
            <n1:Level-1B_Granule_ID xmlns:n1="https://psd-14.sentinel2.eo.esa.int/PSD/S2_PDI_Level-1B_Granule_Metadata.xsd">
              <General_Info><GRANULE_ID>G42</GRANULE_ID></General_Info>
              <Quality_Indicators_Info><Image_Content_QI>
                <CLOUDY_PIXEL_PERCENTAGE>4.25</CLOUDY_PIXEL_PERCENTAGE>
              </Image_Content_QI></Quality_Indicators_Info>
            </n1:Level-1B_Granule_ID>
        """.trimIndent()
        Gdal4k.runtime().openDataset(textFile("S2.xml", xml), raster).use {
            assertEquals("SENTINEL2", it.getDriverShortName())
            assertEquals("G42", it.getMetadataItem("GRANULE_ID"))
            assertEquals("4.25", it.getMetadataItem("CLOUDY_PIXEL_PERCENTAGE"))
        }
    }

    // GDAL: MRF | Write PNG-compressed tiles and reopen the raster with its index and data files.
    @Test fun metaRasterTiles() = runTest(timeout = 120.seconds) {
        withPortableGrid("MRF", "sample.mrf", args = listOf("-co", "COMPRESS=PNG"))
    }

    // GDAL: PNM | Decode a binary portable graymap and check every pixel.
    @Test fun portableGraymap() = runTest(timeout = 120.seconds) {
        pixels("PNM", GdalFiles(pgm))
    }

    // GDAL: DOQ1 | Read a window after the four fixed-length USGS orthophoto header records.
    @Test fun doqFixedRecords() = runTest(timeout = 120.seconds) {
        val header = (" ".repeat(144) + "000500000500001000001").padEnd(2000)
        val image = header.encodeToByteArray() + samples.copyOf(500 * 500)
        pixels("DOQ1", GdalFiles(GdalFile("photo.doq", image)), 500, 500, window = RasterWindow(0, 0, 4, 1))
    }

    // GDAL: DOQ2 | Read a grayscale USGS orthophoto at the header-declared byte offset.
    @Test fun doqTextHeader() = runTest(timeout = 120.seconds) {
        val header = """
            BEGIN_USGS_DOQ_HEADER
            SAMPLES_AND_LINES 500 500
            BYTE_COUNT 512
            BAND_CONTENT BLACK&WHITE
            BITS_PER_PIXEL 8
            END_USGS_DOQ_HEADER
        """.trimIndent() + "\n"
        val image = header.padEnd(512).encodeToByteArray() + samples.copyOf(500 * 500)
        pixels("DOQ2", GdalFiles(GdalFile("photo.doq", image)), 500, 500, window = RasterWindow(0, 0, 4, 1))
    }

    // GDAL: MFF | Resolve an Atlantis header and its separate byte band.
    @Test fun mffByteBand() = runTest(timeout = 120.seconds) {
        val header = """
            IMAGE_FILE_FORMAT = MFF
            FILE_TYPE = IMAGE
            IMAGE_LINES = 3
            LINE_SAMPLES = 4
            BYTE_ORDER = LSB
            END
        """.trimIndent() + "\n"
        pixels("MFF", bundle(textFile("scene.hdr", header), GdalFile("scene.b00", samples)))
    }

    // GDAL: MFF2 | Decode a directory-backed Vexcel grid from its attribute and image files.
    @Test fun mff2DirectoryGrid() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val web = GdalPlatform.current().osName == "web"
        val name = "$datasetOutputPrefix-mff2"
        val path = if (web) "/tmp/$name" else datasetOutputPath("mff2")
        val staging = "/vsimem/$name"
        try {
            // MFF2 uses OS stat. CSV reserves an empty directory and Zarr copies the whole file tree.
            requireNotNull(runtime.getDriver("CSV")).use { directories ->
                requireNotNull(directories.createVector(path)).close()
                try {
                    val attrib = "extent.cols=4\nextent.rows=3\npixel.size=8\n"
                    runtime.writeMemoryFile("$staging/attrib", attrib.encodeToByteArray())
                    runtime.writeMemoryFile("$staging/image_data", samples)
                    requireNotNull(runtime.getDriver("Zarr")).use {
                        assertEquals(0, it.copyFiles(staging, path))
                    }
                    if (web) {
                        // Resolve the directory inside the worker, restricting input to the MFF2 driver.
                        val command = "gdal raster pipeline read --input-format MFF2 $path ! write -f stream out"
                        val json = """{"type":"gdal_streamed_alg","command_line":"$command"}"""
                        pixels("GDALG", GdalFiles(textFile("grid.gdalg.json", json)))
                    } else {
                        runtime.openDataset(path, raster).use { grid ->
                            assertEquals("MFF2", grid.getDriverShortName())
                            assertContentEquals(DoubleArray(12) { it + 1.0 }, grid.readRaster())
                        }
                    }
                } finally {
                    if (!web) assertEquals(0, directories.delete(path))
                }
            }
        } finally {
            // Web delete targets OPFS or Node paths. Closing the worker releases its private /tmp.
            if (web) Gdal4k.close() else runtime.deleteMemoryFile(staging)
        }
    }

    // GDAL: GSC | Decode a Geological Survey of Canada grid with Fortran record markers.
    @Test fun gscGridRecords() = runTest(timeout = 120.seconds) {
        val grid = ByteArray(3 * 48).apply {
            repeat(3) {
                intLE(48 * it, 40)
                intLE(48 * it + 44, 40)
            }
            intLE(4, 10)
            intLE(8, 1)
            intLE(12, 2)
            floatLE(60, 1f)
            floatLE(64, 1f)
            floatLE(68, 10f)
            floatLE(80, 40f)
            repeat(10) { floatLE(100 + it * 4, it + 1f) }
        }
        pixels("GSC", GdalFiles(GdalFile("grid.dat", grid)), 10, 1)
    }

    // GDAL: FAST | Resolve a Landsat FAST scene header to its named data band.
    @Test fun fastSceneBand() = runTest(timeout = 120.seconds) {
        val header = " ".repeat(52) + "ACQUISITION DATE =20201231   SATELLITE =LANDSAT 7   SENSOR =ETM+      " +
            "PIXELS PER LINE =00004  LINES PER BAND =00003  OUTPUT BITS PER PIXEL =08   " +
            "FILENAME=band.dat".padEnd(51) + "BIASES AND GAINS 0.0 1.0"
        pixels("FAST", bundle(textFile("scene.fst", header.padEnd(4608)), band))
    }

    // GDAL: BT | Round-trip signed 16-bit Binary Terrain elevation samples.
    @Test fun binaryTerrainGrid() = runTest(timeout = 120.seconds) {
        withPortableGrid("BT", "terrain.bt", GdalDataType.Int16)
    }

    // GDAL: LAN | Read a HEAD74 ERDAS image and verify byte-band samples.
    @Test fun lanImage() = runTest(timeout = 120.seconds) {
        val header = ByteArray(128).apply {
            "HEAD74".encodeToByteArray().copyInto(this)
            this[8] = 1
            intLE(16, 4)
            intLE(20, 3)
            floatLE(112, 0.5f)
            floatLE(116, 2.5f)
            floatLE(120, 1f)
            floatLE(124, 1f)
        }
        pixels("LAN", GdalFiles(GdalFile("image.lan", header + samples)))
    }

    // GDAL: CPG | Read distinct real components for all four polarizations from paired header and image files.
    @Test fun cpgPolarizations() = runTest(timeout = 120.seconds) {
        val header = "number_lines 3\nnumber_samples 4\nnumber_channels 1\ndatatype 1\nnumber_format float32\n"
        val files = listOf("hh", "hv", "vv", "vh").flatMapIndexed { index, pol ->
            listOf(textFile("sso$pol.hdr", header), GdalFile("sso$pol.img", complexPixels(index * 12)))
        }
        Gdal4k.runtime().openDataset(GdalFiles("ssohh.hdr", files), raster).use { dataset ->
            assertEquals("CPG", dataset.getDriverShortName())
            assertEquals(4, dataset.getRasterCount())
            repeat(4) { i ->
                assertContentEquals(DoubleArray(12) { i * 12 + it + 1.0 }, dataset.readRaster(i + 1))
            }
        }
    }

    // GDAL: NDF | Read a named byte band from a revision 2 NLAPS scene.
    @Test fun ndfSceneBand() = runTest(timeout = 120.seconds) {
        val header = """
            NDF_REVISION=2;
            PIXELS_PER_LINE=4;
            LINES_PER_DATA_FILE=3;
            BITS_PER_PIXEL=8;
            PIXEL_FORMAT=BYTE;
            NUMBER_OF_BANDS_IN_VOLUME=1;
            BAND1_FILENAME=band.dat;
            HORIZONTAL_DATUM=WGS84;
            END_OF_HDR;
        """.trimIndent() + "\n"
        pixels("NDF", bundle(textFile("scene.H1", header), band))
    }

    // GDAL: EIR | Decode an IMAGINE raw band-sequential image from its external pixel file.
    @Test fun imagineRawBand() = runTest(timeout = 120.seconds) {
        val header = """
            IMAGINE_RAW_FILE
            WIDTH 4
            HEIGHT 3
            NUM_LAYERS 1
            PIXEL_FILES band.dat
            FORMAT BSQ
            DATATYPE U8
            BYTE_ORDER LSB
            END_RAW_FILE
        """.trimIndent() + "\n"
        pixels("EIR", bundle(textFile("scene.raw", header), band))
    }

    // GDAL: LCP | Encode a five-band landscape and verify elevation samples after reopening.
    @Test fun landscapeElevation() = runTest(timeout = 120.seconds) {
        val args = listOf("-ot", "Int16") + List(5) { listOf("-b", "1") }.flatten() +
            listOf("-co", "LINEAR_UNIT=METER", "-co", "LATITUDE=40")
        pixels("LCP", encode("LCP", "land.lcp", *args.toTypedArray()), bands = 5)
    }

    // GDAL: GTX | Round-trip a floating-point vertical datum grid.
    @Test fun verticalDatumGrid() = runTest(timeout = 120.seconds) {
        withPortableGrid("GTX", "datum.gtx", GdalDataType.Float32)
    }

    // GDAL: LOSLAS | Verify latitude-shift samples are read north to south from south-first rows.
    @Test fun latitudeShiftRows() = runTest(timeout = 120.seconds) {
        val grid = ByteArray(3 * 96).apply {
            (" ".repeat(56) + "NADGRD  ").encodeToByteArray().copyInto(this)
            intLE(64, 23)
            intLE(68, 2)
            intLE(72, 1)
            floatLE(76, 10f)
            floatLE(80, 1f)
            floatLE(84, 35f)
            floatLE(88, 1f)
            repeat(2) { row ->
                val start = (row + 1) * 96
                intLE(start, row + 1)
                repeat(23) { floatLE(start + 4 + it * 4, (1 - row) * 23 + it + 1f) }
            }
        }
        pixels("LOSLAS", GdalFiles(GdalFile("shift.las", grid)), 23, 2, window = RasterWindow(0, 0, 4, 2),
            expected = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 24.0, 25.0, 26.0, 27.0))
    }

    // GDAL: NTv2 | Decode the latitude-shift band of a four-component grid with reversed node order.
    @Test fun ntv2ShiftNodes() = runTest(timeout = 120.seconds) {
        val grid = ByteArray(35 * 16)
        var pos = 0
        // JS represents Int and Double with the same Number type. The field
        // definition determines whether the eight bytes contain a double or a count.
        fun record(label: String): Int {
            label.padEnd(8).encodeToByteArray().copyInto(grid, pos)
            pos += 16
            return pos - 8
        }
        fun count(label: String, value: Int) = grid.intLE(record(label), value)
        fun text(label: String, value: String) {
            value.padEnd(8).encodeToByteArray().copyInto(grid, record(label))
        }
        fun number(label: String, value: Double) {
            val offset = record(label)
            repeat(8) { grid[offset + it] = (value.toBits() ushr (it * 8)).toByte() }
        }
        count("NUM_OREC", 11)
        count("NUM_SREC", 11)
        count("NUM_FILE", 1)
        text("GS_TYPE", "SECONDS")
        for (key in listOf("VERSION", "SYSTEM_F", "SYSTEM_T")) text(key, "")
        for (key in listOf("MAJOR_F", "MINOR_F", "MAJOR_T", "MINOR_T")) number(key, 0.0)
        text("SUB_NAME", "demo")
        text("PARENT", "NONE")
        text("CREATED", "")
        text("UPDATED", "")
        number("S_LAT", 0.0)
        number("N_LAT", 2.0)
        number("E_LONG", -3.0)
        number("W_LONG", 0.0)
        number("LAT_INC", 1.0)
        number("LONG_INC", 1.0)
        count("GS_COUNT", 12)
        repeat(12) {
            grid.floatLE(pos, 12f - it)
            grid.floatLE(pos + 8, -1f)
            grid.floatLE(pos + 12, -1f)
            pos += 16
        }
        count("END", 0)
        pixels("NTv2", GdalFiles(GdalFile("shift.gsb", grid)), bands = 4)
    }

    // GDAL: ACE2 | Read signed and fractional elevations from a five-minute tile.
    @Test fun aceElevationTile() = runTest(timeout = 120.seconds) {
        val values = doubleArrayOf(1.5, -2.0, 10.0, 3.0)
        val tile = ByteArray(180 * 180 * 4)
        values.forEachIndexed { index, value -> tile.floatLE(index * 4, value.toFloat()) }
        pixels("ACE2", GdalFiles(GdalFile("30S120W_5M.ACE2", tile)), 180, 180,
            window = RasterWindow(0, 0, 4, 1), expected = values)
    }
}
