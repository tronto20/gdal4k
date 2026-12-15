package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableVectorExchangeTest {
    private val vector = DatasetOpenOptions(kind = DatasetKind.Vector)

    // GDAL: GNMFile | Create and reopen a file network and verify its persisted name in the metadata table.
    @Test fun gnmFilePersistsNetworkMetadata() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val root = "/vsimem/$datasetOutputPrefix-gnm"
        val name = "network"
        val path = "$root/$name"
        try {
            // GNM requires an existing parent directory. Keep GDAL's creation scope private.
            runtime.writeMemoryFile("$root/marker.bin", byteArrayOf(1))
            requireNotNull(runtime.getDriver("GNMFile")).use { driver ->
                val options = listOf("net_name=$name", "net_srs=EPSG:4326")
                requireNotNull(driver.createVector(root, options)).use {
                    assertEquals("GNMFile", it.getDriverShortName())
                }
                val error = assertFailsWith<GdalException> { driver.delete(path) }
                assertContains(error.message.orEmpty(), "GNMFile")
            }
            // Network datasets use the GNM open flag, included by DatasetKind.Any.
            runtime.openDataset(path).use { assertEquals("GNMFile", it.getDriverShortName()) }
            runtime.openDataset("$path/_gnm_meta.dbf", vector).use { metadata ->
                requireNotNull(metadata.getLayer(0)).use { layer ->
                    requireNotNull(layer.getNextFeature()).use {
                        assertEquals("net_name", it.getFieldAsString("key"))
                        assertEquals(name, it.getFieldAsString("val"))
                    }
                }
            }
        } finally {
            runtime.deleteMemoryFile(root)
        }
    }

    // GDAL-LIMIT: GNMDatabase | Reject a file path as network storage. Positive creation requires PostgreSQL.
    @Test fun gnmDatabaseRejectsLocalNetworkStorage() = runTest(timeout = 120.seconds) {
        requireNotNull(Gdal4k.runtime().getDriver("GNMDatabase")).use {
            assertEquals("GNMDatabase", it.getShortName())
            assertNull(it.createVector("/vsimem/$datasetOutputPrefix-network.db", listOf("net_srs=EPSG:4326")))
        }
    }

    // GDAL: EDIGEO | Resolve the dictionary, schema and linked point in a five-file cadastral exchange.
    @Test fun edigeoResolvesFeatureToPointLink() = runTest(timeout = 120.seconds) {
        val files = GdalFiles("points.thf", listOf(
            text("points.thf", "RTYSA03:GTS\nLONSA01:P\nGONSA01:1\nDINSA01:1\nSCNSA01:1\nGDNSA01:1\n"),
            text("P1.GEO", "RELSA06:LAMB93\n"),
            text("P1.DIC", "RTYSA03:DID\nRIDSA01:A\nLABSA05:Sites\n"),
            text("P1.SCD", "RTYSA03:OBJ\nRIDSA05:Sites\nDIPCP09:P;1;DID;A\nKNDSA03:PCT\n"),
            text("P1.VEC", "RTYSA03:PNO\nRIDSA01:N\nCORCC05:12;45\n" +
                "RTYSA03:FEA\nRIDSA01:F\nSCPCP13:P;1;OBJ;Sites\n" +
                "RTYSA03:LNK\nRIDSA01:L\nFTPCP09:P;1;FEA;F\nFTPCP09:P;1;PNO;N\n"),
        ))
        read("EDIGEO", files, "Sites") {
            assertEquals("F", it.getFieldAsString("OBJECT_RID"))
            checkPoint(it)
        }
    }

    // GDAL: Idrisi | Read a VCT point identifier and little-endian double coordinates.
    @Test fun idrisiReadsBinaryPoint() = runTest(timeout = 120.seconds) {
        val data = ByteArray(261 + 24)
        data[0] = 1 // Point
        data[1] = 1 // One record followed by 256 reserved bytes
        listOf(7.0, 12.0, 45.0).forEachIndexed { index, value ->
            repeat(8) { data[261 + 8 * index + it] = (value.toBits() ushr (8 * it)).toByte() }
        }
        read("Idrisi", GdalFiles(GdalFile("points.vct", data))) {
            assertEquals(7.0, it.getFieldAsDouble("id"))
            checkPoint(it)
        }
    }

    // GDAL: ODS | Round-trip text and a numeric cell in an OpenDocument worksheet.
    @Test fun odsPreservesWorksheetValues() = runTest(timeout = 120.seconds) {
        checkTable("ODS", "points.ods")
    }

    // GDAL: XLSX | Round-trip text and a numeric cell in an Office Open XML worksheet.
    @Test fun xlsxPreservesWorksheetValues() = runTest(timeout = 120.seconds) {
        checkTable("XLSX", "points.xlsx")
    }

    // GDAL: SXF | Read a version 4 classified record and decode its short Y,X coordinate pair.
    @Test fun sxfReadsClassificationAndPoint() = runTest(timeout = 120.seconds) {
        // 400-byte passport, 52-byte data descriptor and a single 36-byte object.
        val data = ByteArray(488)
        fun intLE(offset: Int, value: Int) {
            repeat(4) { data[offset + it] = (value ushr (it * 8)).toByte() }
        }
        "SXF".encodeToByteArray().copyInto(data)
        intLE(4, 400)
        data[10] = 4
        "20260101".encodeToByteArray().copyInto(data, 16)
        intLE(60, 10000) // Scale
        data[96] = 0x17 // Complete, projected data in real coordinates
        intLE(312, 10000) // Resolution
        intLE(440, 1)
        intLE(452, 0x7fff7fff) // Object signature
        intLE(456, 36)
        intLE(460, 4)
        intLE(464, 12345)
        data[472] = 2 // Point
        intLE(476, 1)
        data[482] = 1
        data[484] = 45
        data[486] = 12
        read("SXF", GdalFiles(GdalFile("points.sxf", data))) {
            assertEquals(12345, it.getFieldAsInteger("CLCODE"))
            checkPoint(it, multi = true)
        }
    }

    // GDAL: Selafin | Write a time step and reopen the point layer with a real-valued depth.
    @Test fun selafinPersistsNodeValue() = runTest(timeout = 120.seconds) {
        val files = convert("Selafin", "out.slf", properties = """{"depth":3.25}""")
        read("Selafin", files, "out_p0") {
            assertEquals(3.25, it.getFieldAsDouble("depth"))
            checkPoint(it)
        }
    }

    // GDAL: JML | Round-trip an OpenJUMP point with string and integer attributes.
    @Test fun jmlPreservesPointAndValues() = runTest(timeout = 120.seconds) {
        checkPointFile("JML", "points.jml")
    }

    // GDAL: VDV | Export a VDV table and reopen its text and numeric values.
    @Test fun vdvPreservesTabularRecord() = runTest(timeout = 120.seconds) {
        checkTable("VDV", "points.x10")
    }

    // GDAL: MVT | Decode a vector tile point, identifier, tagged integer and inverted tile Y axis.
    @Test fun mvtDecodesPointCommandAndAttributes() = runTest(timeout = 120.seconds) {
        // A standalone protobuf layer "p" with extent 4096 and one MoveTo(12,45).
        val tile = byteArrayOf(
            0x1a, 32, 0x0a, 1, 112,
            0x12, 13, 8, 7, 0x12, 2, 0, 0, 0x18, 1, 0x22, 3, 9, 24, 90,
            0x1a, 3, 107, 101, 121, 0x22, 2, 0x28, 42, // key = 42
            0x28, 0x80.toByte(), 32, 0x78, 2,
        )
        read("MVT", GdalFiles(GdalFile("points.pbf", tile)), "p") {
            assertEquals(7L, it.getFieldAsInteger64("mvt_id"))
            assertEquals(42, it.getFieldAsInteger("key"))
            checkPoint(it, y = 4051.0)
        }
    }

    // GDAL: MapML | Round-trip a point and its feature properties in MapML.
    @Test fun mapMlPreservesPointAndValues() = runTest(timeout = 120.seconds) {
        checkPointFile("MapML", "points.mapml")
    }

    // GDAL: GTFS | Read a six-table feed through OGR VRT and join stops and times into an ordered trip.
    @Test fun gtfsBuildsTripGeometryFromStops() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val path = "/vsimem/$datasetOutputPrefix-gtfs"
        val feed = mapOf(
            "agency" to "agency_id,agency_name,agency_url,agency_timezone\nA,Metro,https://example.org,Etc/UTC\n",
            "routes" to "route_id,agency_id,route_short_name,route_type\nR,A,1,3\n",
            "trips" to "route_id,service_id,trip_id\nR,M,T\n",
            "stop_times" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" +
                "T,12:00:00,12:00:00,X,1\nT,12:15:00,12:15:00,Y,2\n",
            "stops" to "stop_id,stop_name,stop_lat,stop_lon\nX,Park,45,12\nY,Hill,46,13\n",
            "calendar" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "M,1,1,1,1,1,0,0,20260101,20261231\n",
        )
        try {
            for ((name, content) in feed) runtime.writeMemoryFile("$path/$name.txt", content.encodeToByteArray())
            readPrefixedLayer("GTFS", path, "trips") {
                assertEquals("T", it.getFieldAsString("trip_id"))
                requireNotNull(it.getGeometryRef()).use { line ->
                    assertEquals("LINESTRING", line.getGeometryName())
                    assertEquals(2, line.getPointCount())
                    assertContentEquals(doubleArrayOf(12.0, 45.0, 0.0), line.getPoint(0))
                    assertContentEquals(doubleArrayOf(13.0, 46.0, 0.0), line.getPoint(1))
                }
            }
        } finally {
            runtime.deleteMemoryFile(path)
        }
    }

    // GDAL: PMTiles | Write and reopen a zoom 10 vector tile archive with Web Mercator point coordinates.
    @Test fun pmTilesPreservesProjectedPointAndValues() = runTest(timeout = 120.seconds) {
        val options = listOf("-dsco", "MINZOOM=10", "-dsco", "MAXZOOM=10")
        read("PMTiles", convert("PMTiles", "points.pmtiles", options)) {
            checkValues(it)
            // Half a tile pixel at z10 with 4096 units is about 4.78 metres.
            checkPoint(it, x = 1335833.89, y = 5621521.49, tolerance = 4.8, multi = true)
        }
    }

    // GDAL: JSONFG | Reopen a JSON-FG feature and verify its point and attributes.
    @Test fun jsonFgPreservesPointAndValues() = runTest(timeout = 120.seconds) {
        checkPointFile("JSONFG", "points.json")
    }

    // GDAL: MiraMonVector | Reopen the point, DBF and relationship sidecars together and verify values.
    @Test fun miraMonPreservesPointWithSidecars() = runTest(timeout = 120.seconds) {
        val files = convert("MiraMonVector", "points.pnt", listOf("-lco", "DBFEncoding=UTF8"))
        assertTrue(files.files.map { it.name }.containsAll(listOf("pointsT.dbf", "pointsT.rel")))
        read("MiraMonVector", files) {
            checkValues(it)
            checkPoint(it)
        }
    }

    // GDAL-LIMIT: ADBC | Check the driver selection option and reject creation. Reads require an ADBC backend.
    @Test fun adbcIsReadOnlyAndOffersDriverSelection() = runTest(timeout = 120.seconds) {
        requireNotNull(Gdal4k.runtime().getDriver("ADBC")).use {
            assertEquals("ADBC", it.getShortName())
            assertTrue(it.hasOpenOption("ADBC_DRIVER"))
            assertNull(it.createVector("/vsimem/$datasetOutputPrefix.adbc"))
        }
    }

    // GDAL: AVCBin | Decode a big-endian PC2 binary coverage arc with node and user IDs.
    @Test fun avcBinReadsArcAndNodeIds() = runTest(timeout = 120.seconds) {
        val arc = ByteArray(148)
        fun intBE(offset: Int, value: Int) {
            repeat(4) { arc[offset + it] = (value ushr (24 - 8 * it)).toByte() }
        }
        intBE(0, 9994)
        intBE(4, 1) // Single precision
        intBE(24, arc.size / 2) // Length in 16-bit words
        val record = listOf(1, 20, 7, 3, 4, 0, 0, 2) // ID, word count, user, nodes, polygons, vertices
        record.forEachIndexed { i, value -> intBE(100 + i * 4, value) }
        listOf(1f, 2f, 3f, 4f).forEachIndexed { i, value -> intBE(132 + i * 4, value.toBits()) }
        // A sibling DBF distinguishes the PC2 layout from an INFO-based V7 coverage.
        val dbf = convert("ESRI Shapefile", "tic.shp").files.single { it.name == "tic.dbf" }
        val files = GdalFiles("arc.adf", listOf(GdalFile("arc.adf", arc), dbf))
        read("AVCBin", files, "ARC") { checkArc(it) }
    }

    // GDAL: AVCE00 | Decode fixed-width ASCII coverage records and verify arc endpoints and identifiers.
    @Test fun avcE00ReadsArcAndNodeIds() = runTest(timeout = 120.seconds) {
        val data = "EXP  0 ROADS.E00\nARC  2\n" +
            "         1         7         3         4         0         0         2\n" +
            " 1.0000000E+00 2.0000000E+00 3.0000000E+00 4.0000000E+00\n" +
            "        -1         0         0         0         0         0         0\nEOS\n"
        read("AVCE00", GdalFiles(text("roads.e00", data)), "ARC") { checkArc(it) }
    }

    // GDAL: AIVector | Read the driver's built-in synthetic Null Island feature through OGR VRT.
    @Test fun aiVectorReturnsItsSyntheticFeature() = runTest(timeout = 120.seconds) {
        readPrefixedLayer("AIVector", "/vsimem/example.bin", "result") {
            assertEquals("Null Island: the place to be", it.getFieldAsString("name"))
            checkPoint(it, x = 0.0, y = 0.0)
        }
    }

    private fun text(name: String, content: String) = GdalFile(name, content.encodeToByteArray())

    private suspend fun convert(
        driver: String,
        name: String,
        arguments: List<String> = emptyList(),
        properties: String = """{"label":"sun","score":42}""",
    ): GdalFiles {
        val source = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":$properties,
            "geometry":{"type":"Point","coordinates":[12,45]}}]}"""
        return Gdal4k.runtime().openDataset(text("input.geojson", source), vector).use {
            it.translateVector(driver, name, arguments)
        }
    }

    private suspend fun read(
        driver: String,
        files: GdalFiles,
        layerName: String? = null,
        check: suspend (Feature) -> Unit,
    ) {
        Gdal4k.runtime().openDataset(files, vector).use { dataset ->
            assertEquals(driver, dataset.getDriverShortName())
            val layer = if (layerName == null) dataset.getLayer(0) else dataset.getLayer(layerName)
            requireNotNull(layer).use {
                requireNotNull(it.getNextFeature()).use { feature -> check(feature) }
                assertNull(it.getNextFeature(), "$driver returned an unexpected second feature")
            }
        }
    }

    // Resolve driver-prefixed sources inside GDAL on every target, including the web worker.
    private suspend fun readPrefixedLayer(
        driver: String,
        path: String,
        layer: String,
        check: suspend (Feature) -> Unit,
    ) {
        requireNotNull(Gdal4k.runtime().getDriver(driver)).use { assertEquals(driver, it.getShortName()) }
        val vrt = """<OGRVRTDataSource><OGRVRTLayer name="$layer">
            <SrcDataSource>$driver:$path</SrcDataSource><SrcLayer>$layer</SrcLayer>
        </OGRVRTLayer></OGRVRTDataSource>"""
        read("OGR_VRT", GdalFiles(text("exchange.vrt", vrt)), layer, check)
    }

    private suspend fun checkPointFile(driver: String, name: String) {
        read(driver, convert(driver, name)) {
            checkValues(it)
            checkPoint(it)
        }
    }

    private suspend fun checkTable(driver: String, name: String) {
        read(driver, convert(driver, name)) {
            checkValues(it)
            assertNull(it.getGeometryRef())
        }
    }

    private suspend fun checkValues(feature: Feature) {
        assertEquals("sun", feature.getFieldAsString("label"))
        assertEquals(42, feature.getFieldAsInteger("score"))
    }

    private suspend fun checkPoint(
        feature: Feature,
        x: Double = 12.0,
        y: Double = 45.0,
        tolerance: Double = 0.0,
        multi: Boolean = false,
    ) {
        requireNotNull(feature.getGeometryRef()).use { geometry ->
            suspend fun coordinates(point: Geometry) {
                assertEquals("POINT", point.getGeometryName())
                val xyz = point.getPoint(0)
                assertEquals(x, xyz[0], tolerance)
                assertEquals(y, xyz[1], tolerance)
            }
            if (multi) {
                assertEquals("MULTIPOINT", geometry.getGeometryName())
                assertEquals(1, geometry.getGeometryCount())
                requireNotNull(geometry.getGeometryRef(0)).use { coordinates(it) }
            } else {
                coordinates(geometry)
            }
        }
    }

    private suspend fun checkArc(feature: Feature) {
        assertEquals(7, feature.getFieldAsInteger("UserId"))
        assertEquals(3, feature.getFieldAsInteger("FNODE_"))
        assertEquals(4, feature.getFieldAsInteger("TNODE_"))
        requireNotNull(feature.getGeometryRef()).use {
            assertEquals("LINESTRING", it.getGeometryName())
            assertEquals(2, it.getPointCount())
            assertContentEquals(doubleArrayOf(1.0, 2.0, 0.0), it.getPoint(0))
            assertContentEquals(doubleArrayOf(3.0, 4.0, 0.0), it.getPoint(1))
        }
    }
}
