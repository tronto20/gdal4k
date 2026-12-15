package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableRasterScienceTest {
    private val pixels = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
    private val raster = DatasetOpenOptions(kind = DatasetKind.Raster)

    private fun text(name: String, content: String) =
        GdalFile(name, (content.trimIndent() + "\n").encodeToByteArray())

    private fun little32(value: Int) = ByteArray(4) { (value ushr (it * 8)).toByte() }

    private fun ByteArray.putIntBE(offset: Int, value: Int) {
        for (i in 0..3) this[offset + i] = (value ushr (24 - 8 * i)).toByte()
    }

    private fun ByteArray.putText(offset: Int, text: String) {
        text.encodeToByteArray().copyInto(this, offset)
    }

    private suspend fun tile(type: Int = GdalDataType.Byte): GdalFile {
        val runtime = Gdal4k.runtime()
        return requireNotNull(runtime.getDriver("MEM")).use { mem ->
            requireNotNull(mem.create("", 2, 2, 1, type)).use { source ->
                assertEquals(0, source.writeRaster(pixels))
                source.translate("GTiff", "tile.tif", emptyList()).mainFile()
            }
        }
    }

    private suspend fun checkPixels(
        driver: String,
        main: GdalFile,
        vararg companions: GdalFile,
        width: Int = 2,
        height: Int = 2,
        bands: Int = 1,
        expected: DoubleArray = pixels,
    ) {
        val files = GdalFiles(main.name, listOf(main, *companions))
        Gdal4k.runtime().openDataset(files, raster).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(width, dataset.getRasterXSize())
            assertEquals(height, dataset.getRasterYSize())
            assertEquals(bands, dataset.getRasterCount())
            assertContentEquals(expected, dataset.readRaster(), driver)
        }
    }

    // GDAL: BMP | Round-trip an indexed byte bitmap
    @Test fun bitmapSamples() = runTest(timeout = 120.seconds) {
        withPortableGrid("BMP", "scene.bmp")
    }

    // GDAL: DIMAP | Resolve a DIMAP scene description and read its GeoTIFF tile
    @Test fun dimapTile() = runTest(timeout = 120.seconds) {
        val metadata = text("metadata.dim", """
            <Dimap_Document>
              <Raster_Dimensions><NROWS>2</NROWS><NCOLS>2</NCOLS><NBANDS>1</NBANDS></Raster_Dimensions>
              <Data_Access><Data_File><DATA_FILE_PATH href="tile.tif"/></Data_File></Data_Access>
            </Dimap_Document>
        """)
        checkPixels("DIMAP", metadata, tile())
    }

    // GDAL: AirSAR | Decode the first covariance band from two compressed polarimetric samples
    @Test fun airSarCovariance() = runTest(timeout = 120.seconds) {
        val header = listOf(
            "RECORD LENGTH IN BYTES = 1000",
            "NUMBER OF SAMPLES PER RECORD = 2",
            "NUMBER OF LINES IN IMAGE = 1",
            "BYTE OFFSET OF FIRST DATA RECORD = 1000",
            "SENSOR = JPL AIRCRAFT",
            "FORMAT = COMPRESSED",
        ).joinToString("") { it.padEnd(50) }.padEnd(1000)
        // A compressed pixel occupies ten bytes. Incrementing the second exponent doubles C11.
        val record = ByteArray(1000).apply { this[10] = 1 }
        checkPixels("AirSAR", GdalFile("scene.air", header.encodeToByteArray() + record),
            height = 1, bands = 6, expected = doubleArrayOf(3.0, 6.0))
    }

    // GDAL: RS2 | Read a RADARSAT-2 HH magnitude image through its product XML
    @Test fun radarSatMagnitude() = runTest(timeout = 120.seconds) {
        val product = text("product.xml", """
            <product xmlns="http://www.rsi.ca/rs2/prod/xml/schemas">
              <imageGenerationParameters/>
              <imageAttributes>
                <rasterAttributes>
                  <numberOfSamplesPerLine>2</numberOfSamplesPerLine>
                  <numberOfLines>2</numberOfLines>
                  <dataType>Magnitude</dataType><bitsPerSample>8</bitsPerSample>
                </rasterAttributes>
                <fullResolutionImageData pole="HH">tile.tif</fullResolutionImageData>
              </imageAttributes>
            </product>
        """)
        checkPixels("RS2", product, tile())
    }

    // GDAL: SAFE | Resolve Sentinel-1 GRD measurement and annotation links and read VV samples
    @Test fun sentinelMeasurement() = runTest(timeout = 120.seconds) {
        val manifest = text("manifest.safe", """
            <xfdu:XFDU xmlns:xfdu="urn:ccsds:schema:xfdu:1">
              <informationPackageMap>
                <xfdu:contentUnit>
                  <xfdu:contentUnit unitType="Measurement Data Unit" dmdID="annotation calibration">
                    <dataObjectPointer dataObjectID="M"/>
                  </xfdu:contentUnit>
                </xfdu:contentUnit>
              </informationPackageMap>
              <metadataSection>
                <metadataObject ID="platform"/>
                <metadataObject ID="acquisitionPeriod"/>
                <metadataObject ID="processing"/>
                <metadataObject ID="measurementOrbitReference"/>
                <metadataObject ID="measurementFrameSet"/>
                <metadataObject ID="annotation"><dataObjectPointer dataObjectID="A"/></metadataObject>
                <metadataObject ID="calibration"><dataObjectPointer dataObjectID="C"/></metadataObject>
              </metadataSection>
              <dataObjectSection>
                <dataObject ID="M" repID="s1Level1MeasurementSchema">
                  <byteStream><fileLocation href="tile.tif"/></byteStream>
                </dataObject>
                <dataObject ID="A" repID="s1Level1ProductSchema">
                  <byteStream><fileLocation href="annotation.xml"/></byteStream>
                </dataObject>
                <dataObject ID="C" repID="s1Level1CalibrationSchema">
                  <byteStream><fileLocation href="calibration.xml"/></byteStream>
                </dataObject>
              </dataObjectSection>
            </xfdu:XFDU>
        """)
        val annotation = text("annotation.xml", """
            <product>
              <adsHeader>
                <productType>GRD</productType><missionId>S1A</missionId>
                <polarisation>VV</polarisation><mode>IW</mode><swath>IW</swath>
              </adsHeader>
              <imageAnnotation>
                <imageInformation>
                  <numberOfSamples>2</numberOfSamples><numberOfLines>2</numberOfLines>
                  <outputPixels>16 bit Unsigned Integer</outputPixels>
                </imageInformation>
              </imageAnnotation>
            </product>
        """)
        checkPixels("SAFE", manifest, annotation, text("calibration.xml", "<calibration/>"), tile(GdalDataType.UInt16))
    }

    // GDAL: PCIDSK | Round-trip a PCI raster channel
    @Test fun pciChannel() = runTest(timeout = 120.seconds) {
        withPortableGrid("PCIDSK", "scene.pix")
    }

    // GDAL: PCRaster | Create a scalar map copy and check its samples and serialized CSF signature
    @Test fun pcrasterScalarMap() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        // CSF uses stdio. On web, createCopy opens the map inside the worker's own filesystem.
        val name = "$datasetOutputPrefix-scalar.map"
        val path = if (GdalPlatform.current().osName == "web") "/tmp/$name" else datasetOutputPath("scalar.map")
        val memory = "/vsimem/$name"
        requireNotNull(runtime.getDriver("PCRaster")).use { driver ->
            val copy = requireNotNull(runtime.getDriver("MEM")).use { mem ->
                requireNotNull(mem.create("", 2, 2, 1, GdalDataType.Float32)).use { source ->
                    assertEquals(0, source.writeRaster(pixels))
                    requireNotNull(driver.createCopy(path, source))
                }
            }
            try {
                try {
                    copy.use { result ->
                        assertEquals("PCRaster", result.getDriverShortName())
                        assertEquals("VS_SCALAR", result.getMetadataItem("PCRASTER_VALUESCALE"))
                        assertContentEquals(pixels, result.readRaster())
                    }
                } finally {
                    // Move the closed CSF file to GDAL memory for byte inspection and cleanup.
                    assertEquals(0, driver.rename(path, memory))
                }
                val signature = "RUU CROSS SYSTEM MAP FORMAT"
                assertEquals(signature, runtime.readMemoryFile(memory).decodeToString(0, signature.length))
            } finally {
                runtime.deleteMemoryFile(memory)
            }
        }
    }

    // GDAL: ILWIS | Round-trip a map with its binary data file and georeferencing sidecars
    @Test fun ilwisMap() = runTest(timeout = 120.seconds) {
        withPortableGrid("ILWIS", "scene.mpr")
    }

    // GDAL: SRTMHGT | Read signed big-endian elevations from a three-arcsecond height tile
    @Test fun srtmElevations() = runTest(timeout = 120.seconds) {
        val data = ByteArray(1201 * 1201 * 2)
        byteArrayOf(0, 42, -1, -2).copyInto(data)
        Gdal4k.runtime().openDataset(GdalFile("N42E011.hgt", data), raster).use { dataset ->
            assertEquals("SRTMHGT", dataset.getDriverShortName())
            assertEquals(1201, dataset.getRasterXSize())
            assertEquals(1201, dataset.getRasterYSize())
            assertContentEquals(doubleArrayOf(42.0, -2.0), dataset.readRaster(window = RasterWindow(0, 0, 2, 1)))
        }
    }

    // GDAL: Leveller | Decode a version 7 tagged floating-point heightfield
    @Test fun levellerHeightfield() = runTest(timeout = 120.seconds) {
        fun tag(key: String, data: ByteArray) =
            byteArrayOf(key.length.toByte()) + key.encodeToByteArray() + little32(data.size) + data
        val values = pixels.fold(byteArrayOf()) { bytes, sample -> bytes + little32(sample.toFloat().toBits()) }
        val terrain = "trrn\u0007".encodeToByteArray() + tag("hf_w", little32(2)) +
            tag("hf_b", little32(2)) + tag("hf_data", values)
        checkPixels("Leveller", GdalFile("scene.ter", terrain))
    }

    // GDAL: Terragen | Decode bottom-up 16-bit altitude rows from ALTW
    @Test fun terragenAltitudeRows() = runTest(timeout = 120.seconds) {
        val terrain = "TERRAGENTERRAIN SIZE".encodeToByteArray() + little32(1) +
            "ALTW".encodeToByteArray() + byteArrayOf(100, 0, 0, 0, 1, 0, 2, 0, 3, 0, 4, 0) +
            "EOF ".encodeToByteArray()
        checkPixels("Terragen", GdalFile("scene.ter", terrain), expected = doubleArrayOf(3.0, 4.0, 1.0, 2.0))
    }

    // GDAL: ISIS3 | Round-trip a planetary cube with its embedded label
    @Test fun isisCube() = runTest(timeout = 120.seconds) {
        withPortableGrid("ISIS3", "scene.cub")
    }

    // GDAL: ISIS2 | Read a detached QUBE image using its axis and item declarations
    @Test fun isisDetachedQube() = runTest(timeout = 120.seconds) {
        val label = text("scene.cub", """
            PDS_VERSION_ID = PDS3
            RECORD_BYTES = 2
            ^QUBE = "pixels.img"
            OBJECT = QUBE
                AXIS_NAME = (SAMPLE,LINE,BAND)
                CORE_ITEMS = (2,2,1)
                CORE_ITEM_BYTES = 1
                CORE_ITEM_TYPE = MSB_UNSIGNED_INTEGER
                SUFFIX_ITEMS = (0,0,0)
            END_OBJECT = QUBE
            END
        """)
        checkPixels("ISIS2", label, GdalFile("pixels.img", byteArrayOf(1, 2, 3, 4)))
    }

    // GDAL: PDS | Read a detached PDS3 IMAGE and its byte samples
    @Test fun pdsImage() = runTest(timeout = 120.seconds) {
        val label = text("scene.lbl", """
            PDS_VERSION_ID = PDS3
            RECORD_BYTES = 2
            ^IMAGE = "pixels.img"
            OBJECT = IMAGE
                LINES = 2
                LINE_SAMPLES = 2
                SAMPLE_BITS = 8
                SAMPLE_TYPE = MSB_UNSIGNED_INTEGER
                BANDS = 1
            END_OBJECT = IMAGE
            END
        """)
        checkPixels("PDS", label, GdalFile("pixels.img", byteArrayOf(1, 2, 3, 4)))
    }

    // GDAL: PDS4 | Round-trip an XML label and its detached image
    @Test fun pdsXmlImage() = runTest(timeout = 120.seconds) {
        val fields = listOf(
            "VAR_LOGICAL_IDENTIFIER=urn:nasa:pds:gdal4k:scene",
            "VAR_TITLE=Test scene",
            "VAR_INVESTIGATION_AREA_NAME=Test mission",
            "VAR_INVESTIGATION_AREA_LID_REFERENCE=urn:nasa:pds:context:investigation:mission.test",
            "VAR_OBSERVING_SYSTEM_NAME=Test camera",
        )
        withPortableGrid("PDS4", "scene.xml", args = fields.flatMap { listOf("-co", it) })
    }

    // GDAL: VICAR | Round-trip a VICAR planetary image
    @Test fun vicarImage() = runTest(timeout = 120.seconds) {
        withPortableGrid("VICAR", "scene.vic")
    }

    // GDAL: TIL | Resolve a tile index and its IMD metadata to a GeoTIFF
    @Test fun digitalGlobeIndex() = runTest(timeout = 120.seconds) {
        val index = text("grid.TIL", """
            numTiles = 1;
            BEGIN_GROUP = TILE_1
                filename = "tile.tif";
                ULColOffset = 0;
                ULRowOffset = 0;
                URColOffset = 1;
                URRowOffset = 0;
                LLColOffset = 0;
                LLRowOffset = 1;
                LRColOffset = 1;
                LRRowOffset = 1;
            END_GROUP = TILE_1
            END;
        """)
        val metadata = text("grid.IMD", """
            numRows = 2;
            numColumns = 2;
            bitsPerPixel = 8;
            END;
        """)
        checkPixels("TIL", index, metadata, tile())
    }

    // GDAL: ERS | Round-trip an ER Mapper header and its binary sample file
    @Test fun erMapper() = runTest(timeout = 120.seconds) {
        withPortableGrid("ERS", "scene.ers")
    }

    // GDAL: L1B | Decode a single NOAA GAC scanline of 409 eight-bit samples
    @Test fun noaaGacScanline() = runTest(timeout = 120.seconds) {
        val header = 122
        val record = 860
        val data = ByteArray(header + 3 * record)
        data.putText(30, "NSS.GHRR.NA.D95001.S0000.E0001.B0000000.GC")
        data[97] = 'Y'.code.toByte() // channel 1
        data.putText(117, "08")
        data[header] = 7 // NOAA-9
        data[header + 1] = 32 // GAC
        val start = header + 2 * record + 448
        data.fill(7, start, start + 409)
        checkPixels("L1B", GdalFile("noaa.l1b", data), width = 409, height = 1, expected = DoubleArray(409) { 7.0 })
    }

    // GDAL: RMF | Round-trip a Raster Matrix Format map
    @Test fun rasterMatrix() = runTest(timeout = 120.seconds) {
        withPortableGrid("RMF", "scene.rsw")
    }

    // GDAL: MSGN | Decode four packed 10-bit samples from a Meteosat native VISIR packet
    @Test fun meteosatVisirLine() = runTest(timeout = 120.seconds) {
        val data = ByteArray(401000)
        data.putText(0, "FormatName                  : NATIVE")
        // Five fixed-width dataset descriptors follow six 80-byte fields.
        fun descriptor(index: Int, name: String, size: Int, address: Int) {
            val offset = 6 * 80 + index * 62
            data.putText(offset, name)
            data.putText(offset + 30, size.toString())
            data.putText(offset + 46, address.toString())
        }
        val header = 5120
        val packet = 400000
        val trailer = packet + 70
        descriptor(0, "15Header", packet - header, header)
        descriptor(1, "15Data", 70, packet)
        descriptor(2, "15Trailer", 400, trailer)
        // Channel selection followed by southern, northern, eastern and western boundaries.
        listOf("X-----------", "1", "1", "1", "4").forEachIndexed { index, field ->
            data.putText(3674 + (9 + index) * 80 + 30, field)
        }
        val description = header + 39 + 60134 + 700 + 326058
        listOf(1, 1, 1, 4).forEachIndexed { index, coordinate ->
            data.putIntBE(description + 39 + index * 4, coordinate) // planned VISIR coverage
            data.putIntBE(trailer + 39 + 292 + index * 4, coordinate) // actual coverage
        }
        data.putIntBE(packet + 18, 47) // 16-byte subheader, 27-byte line header and five data bytes, minus one
        val line = packet + 38
        data.putIntBE(line + 13, 1)
        data[line + 17] = 1 // channel
        data[line + 24] = 1 // valid scanline
        // The satellite scans east to west. The four 10-bit samples 1, 2, 3, 4 appear in reverse on read.
        byteArrayOf(0, 64, 32, 12, 4).copyInto(data, line + 27)
        data[trailer + 38] = 1
        checkPixels("MSGN", GdalFile("image.nat", data), width = 4, height = 1, expected = pixels.reversedArray())
    }

    // GDAL: RST | Round-trip an Idrisi raster with its RDC documentation file
    @Test fun idrisiRaster() = runTest(timeout = 120.seconds) {
        withPortableGrid("RST", "scene.rst")
    }

    // GDAL: GSAG | Round-trip a Surfer ASCII floating-point grid
    @Test fun surferAscii() = runTest(timeout = 120.seconds) {
        withPortableGrid("GSAG", "scene.grd", GdalDataType.Float32)
    }

    // GDAL: GSBG | Round-trip a Surfer binary floating-point grid
    @Test fun surferBinary() = runTest(timeout = 120.seconds) {
        withPortableGrid("GSBG", "scene.grd", GdalDataType.Float32)
    }

    // GDAL: GS7BG | Create, write and reopen a Surfer 7 double-precision binary grid
    @Test fun surferSevenGrid() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val path = "/vsimem/$datasetOutputPrefix-science.grd"
        try {
            requireNotNull(runtime.getDriver("GS7BG")).use { driver ->
                requireNotNull(driver.create(path, 2, 2, 1, GdalDataType.Float64)).use { grid ->
                    assertEquals(0, grid.writeRaster(pixels))
                }
            }
            runtime.openDataset(path, raster).use { result ->
                assertEquals("GS7BG", result.getDriverShortName())
                assertContentEquals(pixels, result.readRaster())
            }
        } finally {
            runtime.deleteMemoryFile(path)
        }
    }

    // GDAL: COSAR | Decode signed complex samples and zero-fill the invalid range of a radar line
    @Test fun cosarValidRange() = runTest(timeout = 120.seconds) {
        val data = ByteArray(200)
        // Five 40-byte records, eight range samples, a single azimuth line.
        listOf(200, 1, 8, 1, 1, 40, 5).forEachIndexed { i, field -> data.putIntBE(i * 4, field) }
        data.putText(28, "CSAR")
        data.putIntBE(32, 1)
        data.putIntBE(160, 1) // first valid sample
        data.putIntBE(164, 2) // last valid sample
        byteArrayOf(-1, -5, 0, 0, 0, 7, 0, 0).copyInto(data, 168)
        checkPixels("COSAR", GdalFile("tile.cos", data), width = 8, height = 1,
            expected = doubleArrayOf(-5.0, 7.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }
}
