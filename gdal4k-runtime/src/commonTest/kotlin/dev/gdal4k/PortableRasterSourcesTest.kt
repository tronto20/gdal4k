package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableRasterSourcesTest {
    private val raster = DatasetOpenOptions(kind = DatasetKind.Raster)
    private val samples = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
    private val grass = "north: 42\nsouth: 40\neast: 13\nwest: 10\nrows: 2\ncols: 3\n1 2 3\n4 5 6\n"

    private suspend fun checkGrid(
        driver: String, name: String, data: ByteArray, expected: DoubleArray = samples,
    ) {
        Gdal4k.runtime().openDataset(name, data, raster).use { grid ->
            assertEquals(driver, grid.getDriverShortName())
            assertEquals(3, grid.getRasterXSize())
            assertEquals(expected.size / 3, grid.getRasterYSize())
            assertContentEquals(expected, grid.readRaster())
        }
    }

    private suspend fun inDirectory(label: String, block: suspend (GdalRuntime, String) -> Unit) {
        val runtime = Gdal4k.runtime()
        val dir = "/vsimem/$datasetOutputPrefix-$label"
        try {
            block(runtime, dir)
        } finally {
            runtime.deleteMemoryFile(dir)
        }
    }

    // All binary fixtures below are constructed from fields of the format in memory.
    private fun ByteArray.text(at: Int, value: String) {
        value.encodeToByteArray().copyInto(this, at)
    }

    private fun ByteArray.be16(at: Int, value: Int) {
        this[at] = (value ushr 8).toByte()
        this[at + 1] = value.toByte()
    }

    private fun ByteArray.be32(at: Int, value: Int) {
        be16(at, value ushr 16)
        be16(at + 2, value)
    }

    private fun ByteArray.le32(at: Int, value: Int) {
        repeat(4) { this[at + it] = (value ushr (it * 8)).toByte() }
    }

    private fun ByteArray.doubles(at: Int, vararg values: Double) {
        values.forEachIndexed { i, value ->
            val bits = value.toBits()
            be32(at + i * 8, (bits ushr 32).toInt())
            be32(at + i * 8 + 4, bits.toInt())
        }
    }

    // A VRT resolves nested GDAL dataset names inside the engine on all targets.
    // The outer dataset is VRT. The selected input driver supplies its samples.
    private fun sourceVrt(source: String, width: Int = 3, height: Int = 2) = """
        <VRTDataset rasterXSize="$width" rasterYSize="$height">
          <VRTRasterBand dataType="Float64" band="1">
            <SimpleSource>
              <SourceFilename relativeToVRT="0">$source</SourceFilename>
              <SourceBand>1</SourceBand>
            </SimpleSource>
          </VRTRasterBand>
        </VRTDataset>
    """.trimIndent().encodeToByteArray()

    // GDAL: DERIVED | Read the INTENSITY subdataset through VRT and check squared samples.
    @Test fun derivedComputesIntensity() = runTest(timeout = 120.seconds) {
        inDirectory("intensity") { runtime, dir ->
            runtime.writeMemoryFile("$dir/grid.asc", grass.encodeToByteArray())
            val vrt = sourceVrt("DERIVED_SUBDATASET:INTENSITY:$dir/grid.asc")
            checkGrid("VRT", "intensity.vrt", vrt, doubleArrayOf(1.0, 4.0, 9.0, 16.0, 25.0, 36.0))
        }
    }

    // GDAL: GTI | Resolve a relative raster from a GeoJSON tile index and verify the mosaic.
    @Test fun gtiResolvesIndexedTile() = runTest(timeout = 120.seconds) {
        inDirectory("tile-index") { runtime, dir ->
            val grid = "ncols 3\nnrows 2\nxllcorner 10\nyllcorner 40\ncellsize 1\n1 2 3\n4 5 6\n"
            runtime.writeMemoryFile("$dir/tile.asc", grid.encodeToByteArray())
            runtime.createSpatialReference("EPSG:4326").use {
                runtime.writeMemoryFile("$dir/tile.prj", it.exportToWkt().encodeToByteArray())
            }
            val index = """{"type":"FeatureCollection","features":[{"type":"Feature",
                "properties":{"location":"tile.asc"},"geometry":{"type":"Polygon",
                "coordinates":[[[10,40],[13,40],[13,42],[10,42],[10,40]]]}}]}"""
            runtime.writeMemoryFile("$dir/index.geojson", index.encodeToByteArray())
            val xml = "<GDALTileIndexDataset><IndexDataset>index.geojson</IndexDataset></GDALTileIndexDataset>"
            runtime.writeMemoryFile("$dir/tiles.gti", xml.encodeToByteArray())
            runtime.openDataset("$dir/tiles.gti", raster).use {
                assertEquals("GTI", it.getDriverShortName())
                assertContentEquals(doubleArrayOf(10.0, 1.0, 0.0, 42.0, 0.0, -1.0), it.getGeoTransform())
                assertContentEquals(samples, it.readRaster())
            }
        }
    }

    // Big-endian classic TIFF, one uncompressed Float32 strip and a DIMAP metadata tag.
    private fun snapTiff(): ByteArray {
        val image = ByteArray(512 + samples.size * 4)
        image.text(0, "MM")
        image.be16(2, 42)
        image.be32(4, 8)
        var offset = 10
        fun tag(id: Int, type: Int, count: Int, value: Int) {
            image.be16(offset, id)
            image.be16(offset + 2, type)
            image.be32(offset + 4, count)
            if (type == 3 && count == 1) image.be16(offset + 8, value)
            else image.be32(offset + 8, value)
            offset += 12
        }
        tag(256, 4, 1, 3)
        tag(257, 4, 1, 2)
        tag(258, 3, 1, 32)
        tag(259, 3, 1, 1)
        tag(262, 3, 1, 1)
        tag(273, 4, 1, 512)
        tag(277, 3, 1, 1)
        tag(278, 4, 1, 2)
        tag(279, 4, 1, 24)
        tag(284, 3, 1, 1)
        tag(339, 3, 1, 3)
        tag(33550, 12, 3, 200)
        tag(33922, 12, 6, 224)
        tag(34735, 3, 8, 272)
        val dimap = "<Dimap_Document/>"
        tag(65000, 2, dimap.length + 1, 288)
        image.be16(8, (offset - 10) / 12)
        image.doubles(200, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 10.0, 42.0, 0.0)
        listOf(1, 1, 0, 1, 2048, 0, 1, 4326).forEachIndexed { i, key -> image.be16(272 + 2 * i, key) }
        image.text(288, dimap)
        samples.forEachIndexed { i, v -> image.be32(512 + 4 * i, v.toFloat().toBits()) }
        return image
    }

    // GDAL: SNAP_TIFF | Recognize DIMAP-tagged big-endian TIFF and read Float32 samples.
    @Test fun snapTiffDecodesFloatStrip() = runTest(timeout = 120.seconds) {
        checkGrid("SNAP_TIFF", "snap.tif", snapTiff())
    }

    // GDAL: LIBERTIFF | Force LIBERTIFF as the VRT input driver and decode a Float32 TIFF strip.
    @Test fun libertiffReadsThroughExplicitInputSelection() = runTest(timeout = 120.seconds) {
        inDirectory("libertiff") { runtime, dir ->
            runtime.writeMemoryFile("$dir/input.tif", snapTiff())
            // Without the 'if' selector GDAL would choose SNAP_TIFF for this same file.
            checkGrid("VRT", "reader.vrt", sourceVrt("vrt://$dir/input.tif?if=LIBERTIFF"))
        }
    }

    // GDAL: NITF | Write and reopen an uncompressed byte image.
    @Test fun nitfPreservesImageSamples() = runTest(timeout = 120.seconds) {
        withPortableGrid("NITF", "image.ntf")
    }

    // The two TOCs index synthetic VRT frames, avoiding multi-megabyte chart fixtures.
    // Scale the 3 by 2 source up to each format's prescribed frame size.
    private fun frame(dir: String, size: Int, transform: String, palette: Boolean): ByteArray {
        val bands = if (palette) 1 else 3
        return buildString {
            append("""<VRTDataset rasterXSize="$size" rasterYSize="$size">""")
            append("<SRS>EPSG:4326</SRS><GeoTransform>$transform</GeoTransform>")
            for (i in 1..bands) {
                append("""<VRTRasterBand dataType="Byte" band="$i">""")
                if (palette) {
                    append("<ColorInterp>Palette</ColorInterp><ColorTable>")
                    repeat(7) { append("""<Entry c1="$it" c2="20" c3="30" c4="255"/>""") }
                    append("</ColorTable>")
                }
                append("<SimpleSource><SourceFilename>$dir/values.asc</SourceFilename><SourceBand>1</SourceBand>")
                append("""<SrcRect xOff="0" yOff="0" xSize="3" ySize="2"/>""")
                append("""<DstRect xOff="0" yOff="0" xSize="$size" ySize="$size"/>""")
                append("</SimpleSource></VRTRasterBand>")
            }
            append("</VRTDataset>")
        }.encodeToByteArray()
    }

    private fun rpfIndex() = ByteArray(291).apply {
        text(2, "0       A.TOC")
        be32(44, 48)
        // Location section and its four records: boundary header/table, frame header/table.
        be16(48, 54)
        be32(50, 14)
        be16(54, 4)
        be16(56, 10)
        be32(58, size - 102)
        val offsets = intArrayOf(102, 110, 242, 255, size)
        repeat(4) { i ->
            be16(62 + 10 * i, 148 + i)
            be32(64 + 10 * i, offsets[i + 1] - offsets[i])
            be32(68 + 10 * i, offsets[i])
        }
        be16(106, 1)
        be16(108, 132)
        text(110, "CADRGNONE 1:1000000   1TEST ")
        doubles(138, 42.0, 10.0, 40.5, 10.0, 42.0, 11.5, 40.5, 11.5, 100.0, 100.0, 1.0 / 1024, 1.0 / 1024)
        be32(234, 1)
        be32(238, 1)
        text(242, "U")
        be32(247, 1)
        be16(251, 1)
        be16(253, 33)
        be32(261, 33)
        text(265, "00000000.TP1123456U    ")
        be16(288, 1)
        text(290, ".")
    }

    // GDAL: RPFTOC | Resolve a binary A.TOC and read a window of its indexed palette frame.
    @Test fun rpfTocReadsIndexedFrame() = runTest(timeout = 120.seconds) {
        inDirectory("rpf") { runtime, dir ->
            runtime.writeMemoryFile("$dir/values.asc", grass.encodeToByteArray())
            val geo = "10,0.0009765625,0,42,0,-0.0009765625"
            runtime.writeMemoryFile("$dir/00000000.TP1", frame(dir, 1536, geo, palette = true))
            runtime.writeMemoryFile("$dir/A.TOC", rpfIndex())
            val entry = runtime.openDataset("$dir/A.TOC", raster).use {
                assertEquals("RPFTOC", it.getDriverShortName())
                assertEquals(1536, it.getRasterXSize())
                it.getMetadata("SUBDATASETS").single { item -> item.startsWith("SUBDATASET_1_NAME=") }.substringAfter('=')
            }
            assertTrue(entry.startsWith("NITF_TOC_ENTRY:CADRG_"))
            runtime.openDataset("entry.vrt", sourceVrt(entry, 1536, 1536), raster).use {
                assertContentEquals(DoubleArray(4) { 6.0 }, it.readRaster(window = RasterWindow(1534, 1534, 2, 2)))
            }
        }
    }

    // GDAL: ECRGTOC | Parse an XML table of contents and read a window of its indexed RGB frame.
    @Test fun ecrgTocLocatesFrameByZoneAndScale() = runTest(timeout = 120.seconds) {
        inDirectory("ecrg") { runtime, dir ->
            val name = "00000000000000.TP1"
            val toc = """<Table_of_Contents><file_header version="1"/><product product_title="Map">
                <disc id="1"><frame_list><scale size="1:1000000">
                <frame name="$name" frame_path="./" frame_zone="1"/>
                </scale></frame_list></disc></product></Table_of_Contents>"""
            runtime.writeMemoryFile("$dir/values.asc", grass.encodeToByteArray())
            // Zone 1, frame 0 at 1:1,000,000 has its lower-left corner at (-180, 0).
            val geo = "-180,${360.0 / 369792},0,${2304 * 90.0 / 100224},0,${-90.0 / 100224}"
            runtime.writeMemoryFile("$dir/$name", frame(dir, 2304, geo, palette = false))
            runtime.writeMemoryFile("$dir/toc.xml", toc.encodeToByteArray())
            runtime.openDataset("$dir/toc.xml", raster).use {
                assertEquals("ECRGTOC", it.getDriverShortName())
                assertEquals("Map", it.getMetadataItem("PRODUCT_TITLE"))
                assertEquals(3, it.getRasterCount())
                assertContentEquals(DoubleArray(4) { 6.0 }, it.readRaster(window = RasterWindow(2302, 2302, 2, 2)))
            }
        }
    }

    // GDAL: HFA | Write and reopen an Erdas Imagine byte raster.
    @Test fun hfaPreservesImageSamples() = runTest(timeout = 120.seconds) {
        withPortableGrid("HFA", "image.img")
    }

    private fun ceosImage(sar: Boolean) = ByteArray(720 + 3 * 15).apply {
        fill(32, 0, 720)
        be32(0, 1)
        be32(4, 0x3fc01212)
        be32(8, 720)
        text(44, "0002")
        text(180, "000003000015") // Three records of 15 bytes, including a 12-byte prefix.
        text(216, "00080001")
        text(232, "000100000003")
        text(248, "00000003")
        text(276, "0000000000030000")
        if (sar) {
            text(16, "CEOS-SAR-CCT")
            text(224, "0001")
            text(268, "BSQ 01")
            text(428, "IU1 ")
        }
        repeat(3) { row ->
            val start = 720 + 15 * row
            be32(start, row + 2)
            be32(start + 4, 0x320b1214)
            be32(start + 8, 15)
            repeat(3) { col -> this[start + 12 + col] = (3 * row + col + 1).toByte() }
        }
    }

    // GDAL: SAR_CEOS | Decode three band-sequential radar image records.
    @Test fun sarCeosReadsBandSequentialBytes() = runTest(timeout = 120.seconds) {
        checkGrid("SAR_CEOS", "radar.dat", ceosImage(true), DoubleArray(9) { it + 1.0 })
    }

    // GDAL: CEOS | Decode unsigned image samples across CEOS scanline record headers.
    @Test fun ceosReadsScanlines() = runTest(timeout = 120.seconds) {
        checkGrid("CEOS", "imagery.dat", ceosImage(false), DoubleArray(9) { it + 1.0 })
    }

    // GDAL: JAXAPALSAR | Resolve an HH companion and decode a noninitial UInt16 scanline.
    @Test fun palsarReadsHorizontalPolarization() = runTest(timeout = 120.seconds) {
        val volume = ByteArray(360).apply {
            be32(0, 1)
            be32(4, 0xc0c01212L.toInt())
            be32(8, size)
            text(60, "AL")
        }
        val image = ByteArray(720 + 2 * 198).apply {
            text(186, "000198")
            text(216, "00160001")
            text(236, "00000002")
            repeat(2) { row ->
                val start = 720 + row * 198 + 192
                be16(start, 11)
                be16(start + 2, 6000)
                be16(start + 4, 65535)
            }
        }
        val files = GdalFiles("VOL-ALPSRTEST", listOf(GdalFile("VOL-ALPSRTEST", volume), GdalFile("IMG-HH-ALPSRTEST", image)))
        Gdal4k.runtime().openDataset(files, raster).use {
            assertEquals("JAXAPALSAR", it.getDriverShortName())
            requireNotNull(it.getRasterBand(1)).use { band -> assertEquals("HH", band.getMetadataItem("POLARIMETRIC_INTERP")) }
            // GDAL 3.12.4 computes offsets relative to row - 1. Only check sample decoding here.
            assertContentEquals(doubleArrayOf(11.0, 6000.0, 65535.0), it.readRaster(window = RasterWindow(0, 1, 3, 1)))
        }
    }

    // GDAL: GFF | Decode a row-major GSAT byte image using its declared header length.
    @Test fun gffReadsRowMajorSamples() = runTest(timeout = 120.seconds) {
        val header = ByteArray(128).apply {
            text(0, "GSATIMG")
            le32(8, 0x00010005)
            le32(12, size)
            le32(56, 1)
            le32(60, 1)
            le32(68, 1)
            le32(72, 3)
            le32(76, 2)
        }
        checkGrid("GFF", "image.gff", header + byteArrayOf(1, 2, 3, 4, 5, 6))
    }

    // GDAL: ESRIC | Decode a nonempty PNG tile located through a CompactV2 bundle index.
    @Test fun esriCacheReadsIndexedPng() = runTest(timeout = 120.seconds) {
        inDirectory("cache") { runtime, dir ->
            val png = requireNotNull(runtime.getDriver("MEM")).use { driver ->
                requireNotNull(driver.create("", 2, 2, 1, GdalDataType.Byte)).use {
                    assertEquals(0, it.writeRaster(byteArrayOf(1, 2, 3, 4)))
                    it.translate("PNG", "tile.png", emptyList()).mainFile().bytes
                }
            }
            val indexSize = 128 * 128 * 8
            val bundle = ByteArray(64 + indexSize).apply {
                le32(0, 3)
                le32(4, 128 * 128)
                le32(12, 5)
                le32(32, 40)
                le32(60, indexSize)
                // Tile 0 has a 40-bit offset followed by a 24-bit byte length.
                le32(64, size)
                le32(69, png.size)
            }
            val config = """{"tileBundlesPath":"tiles",
                "storageInfo":{"storageFormat":"esriMapCacheStorageModeCompactV2","packetSize":128},
                "tileInfo":{"rows":2,"cols":2,"origin":{"x":-1,"y":1},"lods":[{"resolution":1,"level":0}]},
                "spatialReference":{"wkid":4326},"tileImageInfo":{"format":"PNG"}}"""
            runtime.writeMemoryFile("$dir/tiles/L00/R0000C0000.bundle", bundle + png)
            runtime.writeMemoryFile("$dir/root.json", config.padEnd(512).encodeToByteArray())
            runtime.openDataset("$dir/root.json", raster).use {
                assertEquals("ESRIC", it.getDriverShortName())
                assertEquals(4, it.getRasterCount())
                assertContentEquals(doubleArrayOf(1.0, 2.0, 3.0, 4.0), it.readRaster())
            }
        }
    }

    // GDAL: AIG | Read a binary Arc/Info grid from its bounds, header, block index and Float32 data.
    @Test fun arcInfoReadsIndexedFloatingBlock() = runTest(timeout = 120.seconds) {
        val header = ByteArray(308).apply {
            be32(16, 2)
            be32(20, 1)
            doubles(256, 1.0, 1.0)
            be32(288, 1)
            be32(292, 1)
            be32(296, 3)
            be32(304, 2)
        }
        val index = ByteArray(108).apply {
            be32(0, 9994)
            be16(4, 65535)
            be32(24, size / 2)
            be32(100, 50) // Block offset and size are in two-byte words.
            be32(104, 12)
        }
        val tile = ByteArray(126).apply {
            be16(100, 12)
            samples.forEachIndexed { i, value -> be32(102 + i * 4, value.toFloat().toBits()) }
        }
        val grid = GdalFiles("hdr.adf", listOf(
            GdalFile("hdr.adf", header),
            GdalFile("dblbnd.adf", ByteArray(32).apply { doubles(0, 10.0, 40.0, 13.0, 42.0) }),
            GdalFile("sta.adf", ByteArray(32).apply { doubles(0, 1.0, 6.0, 3.5, 1.71) }),
            GdalFile("w001001x.adf", index),
            GdalFile("w001001.adf", tile),
        ))
        Gdal4k.runtime().openDataset(grid, raster).use {
            assertEquals("AIG", it.getDriverShortName())
            assertContentEquals(doubleArrayOf(10.0, 1.0, 0.0, 42.0, 0.0, -1.0), it.getGeoTransform())
            assertContentEquals(samples, it.readRaster())
        }
    }

    // GDAL: AAIGrid | Write and reopen negative integer samples in an Arc/Info ASCII grid.
    @Test fun arcInfoAsciiPreservesNegativeSamples() = runTest(timeout = 120.seconds) {
        withPortableGrid("AAIGrid", "dem.asc", type = GdalDataType.Int16, value = -17.0)
    }

    // GDAL: GRASSASCIIGrid | Decode north-to-south rows with GRASS ASCII grid bounds.
    @Test fun grassAsciiReadsRows() = runTest(timeout = 120.seconds) {
        checkGrid("GRASSASCIIGrid", "grid.asc", grass.encodeToByteArray())
    }

    // GDAL: ISG | Read a geoid grid with ISG 2.0 node spacing and fractional values.
    @Test fun isgReadsGeoidHeights() = runTest(timeout = 120.seconds) {
        val grid = """
            begin_of_head
            model name = grid
            ISG format = 2.0
            lat min = 40
            lat max = 41
            lon min = 10
            lon max = 12
            delta lat = 1
            delta lon = 1
            nrows = 2
            ncols = 3
            end_of_head
            1.5 2.5 3.5
            4.5 5.5 6.5
        """.trimIndent() + "\n"
        checkGrid("ISG", "geoid.isg", grid.encodeToByteArray(), DoubleArray(6) { it + 1.5 })
    }

    // GDAL: DTED | Round-trip a level-zero cell with signed heights and check row ordering.
    @Test fun dtedRoundTripsElevationProfiles() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val step = 1.0 / 120
        val pixels = ShortArray(121 * 121) { (it / 121 - it % 121).toShort() }
        val output = requireNotNull(runtime.getDriver("MEM")).use { driver ->
            requireNotNull(driver.create("", 121, 121, 1, GdalDataType.Int16)).use { source ->
                runtime.createSpatialReference("EPSG:4326").use { crs ->
                    crs.setAxisMappingStrategy(0)
                    assertEquals(0, source.setSpatialRef(crs))
                }
                val transform = doubleArrayOf(10.0 - step / 2, step, 0.0, 41.0 + step / 2, 0.0, -step)
                assertEquals(0, source.setGeoTransform(transform))
                assertEquals(0, source.writeRaster(pixels))
                source.translate("DTED", "n40.dt0", emptyList())
            }
        }
        runtime.openDataset(output.mainFile(), raster).use {
            assertEquals("DTED", it.getDriverShortName())
            assertEquals(121, it.getRasterXSize())
            assertEquals(121, it.getRasterYSize())
            val actual = ShortArray(pixels.size)
            assertEquals(0, it.readRaster(actual))
            assertContentEquals(pixels, actual)
        }
    }

    // GDAL: JDEM | Convert fixed-width heights from decimetres to metres in two scanlines.
    @Test fun jdemDecodesDecimalElevations() = runTest(timeout = 120.seconds) {
        val header = "123456     2000200120020030020350000135000003600001360000".padEnd(1011)
        val rows = "123456001000100002000030\r\n123456002000400005000060\r\n"
        checkGrid("JDEM", "map.mem", (header + rows).encodeToByteArray())
    }

    // GDAL: ESAT | Decode big-endian measurement records from Envisat product headers.
    @Test fun envisatReadsMeasurementRecords() = runTest(timeout = 120.seconds) {
        val main = "PRODUCT=\"TEST_ENVISAT\"\nSPH_SIZE=384\nNUM_DSD=1\nDSD_SIZE=256\n".padEnd(1247)
        val specific = "LINE_LENGTH=3\nDATA_TYPE=\"UWORD\"\n".padEnd(128)
        val descriptor = ("DS_NAME=\"MDS1\"\nDS_TYPE=M\nFILENAME=\"\"\nDS_OFFSET=1631\n" +
            "DS_SIZE=12\nNUM_DSR=2\nDSR_SIZE=6\n").padEnd(256)
        val pixels = ByteArray(12).apply {
            listOf(1, 2, 300, 400, 500, 600).forEachIndexed { i, value -> be16(i * 2, value) }
        }
        checkGrid("ESAT", "scene.n1", (main + specific + descriptor).encodeToByteArray() + pixels,
            doubleArrayOf(1.0, 2.0, 300.0, 400.0, 500.0, 600.0))
    }

    // GDAL: BSB | Decode palette indices and run lengths from two indexed nautical chart rows.
    @Test fun bsbDecodesRunLengthPalette() = runTest(timeout = 120.seconds) {
        // The driver expects at least 1000 bytes of header and two bits per color index here.
        val header = ("BSB/NA=Map,NU=1234,RA=3,2,DU=254\r\nVER/2.0\r\n" +
            "RGB/1,0,0,0\r\nRGB/2,255,0,0\r\n" + "! comment\r\n".repeat(85)).encodeToByteArray() +
            byteArrayOf(26, 0, 2)
        val rows = byteArrayOf(1, 33, 64, 0, 2, 65, 32, 0)
        val index = ByteArray(12).apply { repeat(3) { be32(it * 4, header.size + it * 4) } }
        checkGrid("BSB", "chart.kap", header + rows + index, doubleArrayOf(0.0, 0.0, 1.0, 1.0, 1.0, 0.0))
    }
}
