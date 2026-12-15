package dev.gdal4k

import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableRasterDriverTest {
    @Test fun pngPreservesUnsignedSamples() = runTest(timeout = 120.seconds) {
        roundTrip("PNG", "pixels.png", listOf(samples()))
    }

    @Test fun jpegPreservesGrayscaleLevelsWithinTolerance() = runTest(timeout = 120.seconds) {
        // Constant 8x8 blocks exercise both ends of the unsigned range without edge ringing.
        val gray = ByteArray(16 * 16) { i ->
            val block = (i / 128) * 2 + (i % 16) / 8
            (block * 85).toByte()
        }
        roundTrip("JPEG", "gray.jpg", listOf(gray), listOf("QUALITY=100"), tolerance = 1)
    }

    @Test fun webpPreservesLosslessRgbChannels() = runTest(timeout = 120.seconds) {
        val rgb = listOf(samples(), ByteArray(256) { (255 - it).toByte() }, ByteArray(256) { (it xor 85).toByte() })
        roundTrip("WEBP", "rgb.webp", rgb, listOf("LOSSLESS=YES"))
    }

    @Test fun jpeg2000PreservesReversibleSamples() = runTest(timeout = 120.seconds) {
        roundTrip("JP2OpenJPEG", "pixels.jp2", listOf(samples()),
            listOf("REVERSIBLE=YES", "QUALITY=100", "RESOLUTIONS=1"))
    }

    @Test fun grib2PreservesWindGridAndParameterMetadata() = runTest(timeout = 120.seconds) {
        // GRIB2 product template 4.0, wind speed at ten metres above ground.
        grid("GRIB", "wind.grb2", listOf("-co", "DATA_ENCODING=SIMPLE_PACKING",
            "-co", "PDS_TEMPLATE_ASSEMBLED_VALUES=2 1 2 0 0 0 0 1 0 103 0 10 255 0 0")) { band ->
            assertEquals("WIND", band.getMetadataItem("GRIB_ELEMENT"))
            assertEquals("[m/s]", band.getMetadataItem("GRIB_UNIT"))
            assertEquals("10-HTGL", band.getMetadataItem("GRIB_SHORT_NAME"))
        }
    }

    @Test fun geoPackagePreservesPngRasterTiles() = runTest(timeout = 120.seconds) {
        grid("GPKG", "grid.gpkg", listOf("-co", "TILE_FORMAT=PNG"), listOf("BAND_COUNT=1")) { band ->
            assertEquals(GdalDataType.Byte, band.getRasterDataType())
        }
    }

    private suspend fun grid(
        driver: String,
        name: String,
        arguments: List<String>,
        openOptions: List<String> = emptyList(),
        checkBand: suspend (Band) -> Unit,
    ) {
        val runtime = Gdal4k.runtime()
        val transform = doubleArrayOf(10.0, 0.25, 0.0, 40.0, 0.0, -0.25)
        val pixels = DoubleArray(12) { (it * 3).toDouble() }
        val files = requireNotNull(runtime.getDriver("MEM")).use { mem ->
            requireNotNull(mem.create("", 4, 3, 1, GdalDataType.Byte)).use { source ->
                runtime.createSpatialReference("EPSG:4326").use { crs ->
                    crs.setAxisMappingStrategy(0)
                    assertEquals(0, source.setSpatialRef(crs))
                }
                assertEquals(0, source.setGeoTransform(transform))
                assertEquals(0, source.writeRaster(pixels))
                source.translate(driver, name, arguments)
            }
        }
        val options = DatasetOpenOptions(kind = DatasetKind.Raster, openOptions = openOptions)
        runtime.openDataset(files.mainFile(), options).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(4, dataset.getRasterXSize())
            assertEquals(3, dataset.getRasterYSize())
            assertEquals(1, dataset.getRasterCount())
            assertContentEquals(transform, dataset.getGeoTransform())
            assertContentEquals(pixels, dataset.readRaster())
            requireNotNull(dataset.getRasterBand(1)).use { checkBand(it) }
        }
    }

    private fun samples() = ByteArray(256) { (it * 37).toByte() }

    private suspend fun roundTrip(
        driver: String,
        name: String,
        bands: List<ByteArray>,
        creationOptions: List<String> = emptyList(),
        tolerance: Int = 0,
    ) {
        val runtime = Gdal4k.runtime()
        val files = requireNotNull(runtime.getDriver("MEM")).use { mem ->
            requireNotNull(mem.create("", 16, 16, bands.size, GdalDataType.Byte)).use { source ->
                bands.forEachIndexed { index, pixels ->
                    requireNotNull(source.getRasterBand(index + 1)).use { band ->
                        assertEquals(0, band.writeRaster(pixels))
                    }
                }
                source.translate(driver, name, creationOptions.flatMap { listOf("-co", it) })
            }
        }
        assertEquals(name, files.main)
        // Decode the image alone. Pixel values must survive without the MEM source or sidecars.
        runtime.openDataset(files.mainFile(), DatasetOpenOptions(kind = DatasetKind.Raster)).use { image ->
            assertEquals(driver, image.getDriverShortName())
            assertEquals(16, image.getRasterXSize())
            assertEquals(16, image.getRasterYSize())
            assertEquals(bands.size, image.getRasterCount())
            bands.forEachIndexed { index, expected ->
                requireNotNull(image.getRasterBand(index + 1)).use { band ->
                    assertEquals(GdalDataType.Byte, band.getRasterDataType())
                    val actual = ByteArray(expected.size)
                    assertEquals(0, band.readRaster(actual))
                    if (tolerance == 0) {
                        assertContentEquals(expected, actual, "$driver band ${index + 1}")
                    } else {
                        for (i in expected.indices) {
                            val original = expected[i].toInt() and 255
                            val decoded = actual[i].toInt() and 255
                            assertTrue(abs(decoded - original) <= tolerance, "$driver pixel $i was $decoded, expected $original ±$tolerance")
                        }
                    }
                }
            }
        }
    }
}
