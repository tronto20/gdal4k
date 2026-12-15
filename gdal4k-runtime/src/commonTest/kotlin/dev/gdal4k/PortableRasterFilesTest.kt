package dev.gdal4k

import dev.gdal4k.GdalFile
import dev.gdal4k.GdalFiles
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/** Close the source before reading the output, including any companion files. */
internal suspend fun withPortableGrid(
    driver: String,
    name: String,
    type: Int = GdalDataType.Byte,
    width: Int = 4,
    height: Int = 3,
    args: List<String> = emptyList(),
    value: Double = 7.0,
) {
    val runtime = Gdal4k.runtime()
    val files = requireNotNull(runtime.getDriver("MEM")).use { mem ->
        requireNotNull(mem.create("", width, height, 1, type)).use { source ->
            runtime.createSpatialReference("EPSG:4326").use { crs ->
                crs.setAxisMappingStrategy(0)
                assertEquals(0, source.setSpatialRef(crs))
            }
            assertEquals(0, source.setGeoTransform(doubleArrayOf(10.0, 0.25, 0.0, 40.0, 0.0, -0.25)))
            requireNotNull(source.getRasterBand(1)).use { assertEquals(0, it.fill(value)) }
            source.translate(driver, name, args)
        }
    }
    runtime.openDataset(files, DatasetOpenOptions(kind = DatasetKind.Raster)).use { result ->
        assertEquals(driver, result.getDriverShortName())
        assertEquals(width, result.getRasterXSize())
        assertEquals(height, result.getRasterYSize())
        assertEquals(1, result.getRasterCount())
        assertContentEquals(DoubleArray(width * height) { value }, result.readRaster(), driver)
    }
}

class PortableRasterFilesTest {
    private val samples = ByteArray(12) { (it + 1).toByte() }

    private suspend fun checkPixels(driver: String, files: GdalFiles, factor: Double = 1.0) {
        Gdal4k.runtime().openDataset(files, DatasetOpenOptions(kind = DatasetKind.Raster)).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(4, dataset.getRasterXSize())
            assertEquals(3, dataset.getRasterYSize())
            assertEquals(1, dataset.getRasterCount())
            assertContentEquals(DoubleArray(12) { (it + 1) * factor }, dataset.readRaster())
        }
    }

    private suspend fun encode(driver: String, name: String, args: List<String> = emptyList()): GdalFiles {
        val runtime = Gdal4k.runtime()
        return requireNotNull(runtime.getDriver("MEM")).use { mem ->
            requireNotNull(mem.create("", 4, 3, 1, GdalDataType.Byte)).use { dataset ->
                assertEquals(0, dataset.writeRaster(samples))
                dataset.translate(driver, name, args)
            }
        }
    }

    // GDAL: GDALG | Execute a streamed scale operation on a sibling PGM and check every output pixel.
    @Test fun streamedScaleResolvesRelativeInput() = runTest(timeout = 120.seconds) {
        val command = "gdal raster scale src.pgm out --src-min 1 --src-max 12 --dst-min 2 --dst-max 24 -f stream"
        val algorithm = """{"type":"gdal_streamed_alg","command_line":"$command"}"""
        checkPixels("GDALG", GdalFiles("scale.gdalg.json", listOf(
            GdalFile("scale.gdalg.json", algorithm.encodeToByteArray()),
            GdalFile("src.pgm", "P5\n4 3\n255\n".encodeToByteArray() + samples),
        )), factor = 2.0)
    }

    // GDAL: PAux | Use a PCI AUX header to decode the row and pixel strides of raw data.
    @Test fun pciAuxiliaryHeaderDescribesImageStrides() = runTest(timeout = 120.seconds) {
        val header = "AuxiliaryTarget: grid.raw\nRawDefinition: 4 3 1\nChanDefinition-1: 8U 0 1 4 Swapped\n"
        checkPixels("PAux", GdalFiles("grid.raw", listOf(
            GdalFile("grid.raw", samples), GdalFile("grid.aux", header.encodeToByteArray()),
        )))
    }

    // GDAL: GenBin | Read raw unsigned samples using a generic binary HDR file.
    @Test fun genericBinaryHeaderSuppliesDimensions() = runTest(timeout = 120.seconds) {
        val header = "BANDS: 1\nROWS: 3\nCOLS: 4\nDATATYPE: U8\n"
        checkPixels("GenBin", GdalFiles("grid.bin", listOf(
            GdalFile("grid.bin", samples), GdalFile("grid.hdr", header.encodeToByteArray()),
        )))
    }

    // GDAL: ENVI | Reopen a translated ENVI image with its header and compare all samples.
    @Test fun enviPreservesImageAndHeader() = runTest(timeout = 120.seconds) {
        val files = encode("ENVI", "grid.dat")
        assertTrue(files.files.any { it.name == "grid.hdr" })
        checkPixels("ENVI", files)
    }

    // GDAL: EHdr | Write and reopen an Esri BIL grid with its HDR sidecar.
    @Test fun esriBilPreservesImageAndHeader() = runTest(timeout = 120.seconds) {
        val files = encode("EHdr", "grid.bil")
        assertTrue(files.files.any { it.name == "grid.hdr" })
        checkPixels("EHdr", files)
    }

    // GDAL: ISCE | Translate and reopen a raw ISCE raster using its XML description.
    @Test fun iscePreservesImageAndXml() = runTest(timeout = 120.seconds) {
        val files = encode("ISCE", "grid.slc")
        assertTrue(files.files.any { it.name == "grid.slc.xml" })
        checkPixels("ISCE", files)
    }

    // GDAL: RCM | Read a single HH polarization from an RCM product referencing a UInt16 TIFF.
    @Test fun rcmResolvesMagnitudeImage() = runTest(timeout = 120.seconds) {
        val product = """<product xmlns="https://example.org/rcm">
            <sceneAttributes><numberOfEntries>1</numberOfEntries>
              <imageAttributes><samplesPerLine>4</samplesPerLine><numLines>3</numLines>
                <ipdf pole="HH">hh.tif</ipdf>
              </imageAttributes>
            </sceneAttributes>
            <sourceAttributes><radarParameters><polarizations>HH</polarizations></radarParameters></sourceAttributes>
            <imageReferenceAttributes><rasterAttributes>
              <sampleType>Magnitude Detected</sampleType><bitsPerSample>16</bitsPerSample>
            </rasterAttributes><incidenceAngleFileName>angles.xml</incidenceAngleFileName></imageReferenceAttributes>
            <imageGenerationParameters/>
        </product>"""
        val image = encode("GTiff", "hh.tif", listOf("-ot", "UInt16"))
        val angles = """<incidenceAngles><pixelFirstAnglesValue>0</pixelFirstAnglesValue>
            <stepSize>1</stepSize><numberOfValues>4</numberOfValues><angles>30 31 32 33</angles>
        </incidenceAngles>"""
        // The calibration table must live in a subdirectory of the product.
        val root = "/vsimem/$datasetOutputPrefix-rcm"
        val runtime = Gdal4k.runtime()
        try {
            runtime.writeMemoryFile("$root/product.xml", product.encodeToByteArray())
            runtime.writeMemoryFile("$root/calibration/angles.xml", angles.encodeToByteArray())
            runtime.writeMemoryFile("$root/hh.tif", image.mainFile().bytes)
            runtime.openDataset("$root/product.xml").use { scene ->
                assertEquals("RCM", scene.getDriverShortName())
                assertEquals(4, scene.getRasterXSize())
                assertEquals(3, scene.getRasterYSize())
                assertEquals(1, scene.getRasterCount())
                assertContentEquals(DoubleArray(12) { it + 1.0 }, scene.readRaster())
            }
        } finally {
            runtime.deleteMemoryFile(root)
        }
    }

    // GDAL: MiraMonRaster | Read the byte image described by a MiraMon REL4 attribute table.
    @Test fun miramonRelResolvesImageBand() = runTest(timeout = 120.seconds) {
        val metadata = """
            [VERSIO]
            Vers=4
            SubVers=3
            VersMetaDades=5
            SubVersMetaDades=0
            [OVERVIEW:ASPECTES_TECNICS]
            columns=4
            rows=3
            [ATTRIBUTE_DATA]
            IndexsNomsCamps=0
            NomCamp_0=G1
            [ATTRIBUTE_DATA:G1]
            NomFitxer=grid.img
            TipusCompressio=byte
        """.trimIndent()
        checkPixels("MiraMonRaster", GdalFiles("gridI.rel", listOf(
            GdalFile("gridI.rel", metadata.encodeToByteArray()), GdalFile("grid.img", samples),
        )))
    }
}
