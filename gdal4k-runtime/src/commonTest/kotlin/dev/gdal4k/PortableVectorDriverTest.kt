package dev.gdal4k

import dev.gdal4k.GdalFile
import dev.gdal4k.GdalFiles
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableVectorDriverTest {
    @Test fun csvRoundTripsQuotedUtf8AndWkt() = runTest(timeout = 120.seconds) {
        val files = roundTrip("CSV", "points.csv", listOf("-lco", "GEOMETRY=AS_WKT", "-lco", "CREATE_CSVT=YES"))
        assertTrue(files.files.any { it.name == "points.csvt" })
        assertTrue(files.mainFile().bytes.decodeToString().contains("\"서울, 남산\""))
    }

    @Test fun flatGeobufRoundTripsIndexedPoints() = runTest(timeout = 120.seconds) {
        roundTrip("FlatGeobuf", "points.fgb", listOf("-lco", "SPATIAL_INDEX=YES")) { layer ->
            assertTrue(layer.testCapability("FastSpatialFilter"))
            assertEquals(0, layer.setSpatialFilterRect(-4.0, 3.0, -2.0, 5.0))
            requireNotNull(layer.getNextFeature()).use { assertEquals(-7, it.getFieldAsInteger("score")) }
            assertNull(layer.getNextFeature())
        }
    }

    @Test fun geoJsonSeqRoundTripsRecordSeparatedFeatures() = runTest(timeout = 120.seconds) {
        val files = roundTrip("GeoJSONSeq", "points.geojsons", listOf("-lco", "RS=YES"))
        assertEquals(2, files.mainFile().bytes.count { it == 0x1e.toByte() })
    }

    @Test fun sqliteRoundTripsTypedFieldsAndGeometry() = runTest(timeout = 120.seconds) {
        val files = roundTrip("SQLite", "points.sqlite")
        assertEquals("SQLite format 3\u0000", files.mainFile().bytes.decodeToString(0, 16))
    }

    @Test fun ogrVrtResolvesRelativeCsvAndBuildsPointGeometry() = runTest(timeout = 120.seconds) {
        val vrt = """<OGRVRTDataSource><OGRVRTLayer name="sites">
            <SrcDataSource relativeToVRT="1">locations.csv</SrcDataSource>
            <SrcLayer>locations</SrcLayer>
            <GeometryType>wkbPoint</GeometryType><LayerSRS>EPSG:4326</LayerSRS>
            <GeometryField encoding="PointFromColumns" x="lon" y="lat"/>
        </OGRVRTLayer></OGRVRTDataSource>"""
        val files = GdalFiles("sites.vrt", listOf(
            GdalFile("sites.vrt", vrt.encodeToByteArray()),
            GdalFile("locations.csv", "label,lon,lat\n서울,126.75,37.5\n".encodeToByteArray()),
        ))
        Gdal4k.runtime().openDataset(files, DatasetOpenOptions(kind = DatasetKind.Vector)).use { dataset ->
            assertEquals("OGR_VRT", dataset.getDriverShortName())
            requireNotNull(dataset.getLayer("sites")).use { layer ->
                requireNotNull(layer.getNextFeature()).use { feature ->
                    assertEquals("서울", feature.getFieldAsString("label"))
                    requireNotNull(feature.getGeometryRef()).use { point ->
                        assertContentEquals(doubleArrayOf(126.75, 37.5, 0.0), point.getPoint(0))
                        requireNotNull(point.getSpatialReference()).use { assertTrue(it.isGeographic()) }
                    }
                }
                assertNull(layer.getNextFeature())
            }
        }
    }

    private suspend fun roundTrip(
        driver: String,
        name: String,
        arguments: List<String> = emptyList(),
        checkLayer: suspend (Layer) -> Unit = {},
    ): GdalFiles {
        val runtime = Gdal4k.runtime()
        val input = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"label":"서울, 남산","score":42},"geometry":{"type":"Point","coordinates":[12.5,45]}},
            {"type":"Feature","properties":{"label":"second","score":-7},"geometry":{"type":"Point","coordinates":[-3,4]}}
        ]}""".encodeToByteArray()
        val files = runtime.openDataset("input.geojson", input).use { it.translateVector(driver, name, arguments) }
        assertEquals(name, files.main)
        runtime.openDataset(files, DatasetOpenOptions(kind = DatasetKind.Vector)).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            assertEquals(1, dataset.getLayerCount())
            requireNotNull(dataset.getLayer(0)).use { layer ->
                requireNotNull(layer.getLayerDefn()).use { definition ->
                    requireNotNull(definition.getFieldDefn(definition.getFieldIndex("score"))).use {
                        assertEquals("Integer", it.getTypeName())
                    }
                }
                // FlatGeobuf may reorder records when building the spatial index.
                val remaining = mutableSetOf(42, -7)
                repeat(2) {
                    requireNotNull(layer.getNextFeature()).use { feature ->
                        val score = feature.getFieldAsInteger("score")
                        assertTrue(remaining.remove(score), "$driver returned a duplicate or unexpected score $score")
                        assertEquals(if (score == 42) "서울, 남산" else "second", feature.getFieldAsString("label"))
                        val point = if (score == 42) doubleArrayOf(12.5, 45.0, 0.0) else doubleArrayOf(-3.0, 4.0, 0.0)
                        requireNotNull(feature.getGeometryRef()).use { assertContentEquals(point, it.getPoint(0)) }
                    }
                }
                assertNull(layer.getNextFeature())
                checkLayer(layer)
            }
        }
        return files
    }
}
