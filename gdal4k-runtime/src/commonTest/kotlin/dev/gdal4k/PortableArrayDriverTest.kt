package dev.gdal4k

import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableArrayDriverTest {
    @Test fun zarrPreservesChunkedInt64AndPartialUpdates() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        // Zarr owns a directory tree. A flat GdalFiles bundle cannot represent it.
        val path = "/vsimem/$datasetOutputPrefix-grid.zarr"
        val shape = longArrayOf(2, 3)
        val origin = longArrayOf(0, 0)
        val values = listOf("0", "-9007199254740993", "9007199254740993", "4", "5", "6")
            .map { MDValue.Numeric(it) }
        requireNotNull(runtime.getDriver("Zarr")).use { driver ->
            val writer = requireNotNull(driver.createMultidimensional(path, options = listOf("FORMAT=ZARR_V2")))
            try {
                writer.use { dataset ->
                    requireNotNull(dataset.getRootGroup()).use { group ->
                        requireNotNull(group.createDimension("y", 2)).use { y ->
                            requireNotNull(group.createDimension("x", 3)).use { x ->
                                val options = listOf("BLOCKSIZE=1,2", "COMPRESS=ZLIB")
                                requireNotNull(group.createArray("ids", listOf(y, x), GdalDataType.Int64, options)).use {
                                    assertTrue(it.writeValues(origin, shape, values))
                                }
                            }
                        }
                    }
                }
                val update = DatasetOpenOptions(DatasetAccessMode.Update, DatasetKind.Multidimensional)
                runtime.openDataset(path, update).use { dataset ->
                    assertEquals("Zarr", dataset.getDriverShortName())
                    requireNotNull(dataset.getRootGroup()).use { group ->
                        requireNotNull(group.openArray("ids")).use { array ->
                            assertEquals(listOf(1uL, 2uL), array.getBlockSize())
                            assertEquals(values, array.readValues(origin, shape))
                            assertTrue(array.writeValues(longArrayOf(1, 1), longArrayOf(1, 2),
                                listOf(MDValue.Numeric(7), MDValue.Numeric(8))))
                        }
                    }
                }
                runtime.openDataset(path, DatasetOpenOptions(kind = DatasetKind.Multidimensional)).use { dataset ->
                    requireNotNull(dataset.getRootGroup()).use { group ->
                        requireNotNull(group.openArray("ids")).use { array ->
                            assertEquals(GdalDataType.Int64, array.getDataType())
                            assertEquals(values.take(4) + listOf(MDValue.Numeric(7), MDValue.Numeric(8)),
                                array.readValues(origin, shape))
                        }
                    }
                }
            } finally {
                assertEquals(0, driver.delete(path))
            }
        }
    }
}
