package dev.gdal4k

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PortableVectorFormatsTest {
    private val prefix = "gdal4k-" + kotlin.random.Random.nextLong().toULong().toString(16)
    private val vector = DatasetOpenOptions(kind = DatasetKind.Vector)
    private val point = """{"type":"Point","coordinates":[12,45]}"""
    private val named = """{"name":"Maple"}"""

    // GDAL: MapInfo File | Write a TAB file set and reopen its point and text attribute.
    @Test fun mapInfoRestoresPointFromTabAndSidecars() = runTest(timeout = 120.seconds) {
        val files = convert("MapInfo File", "sites.tab")
        assertTrue(files.files.map { it.name }.containsAll(listOf("sites.tab", "sites.dat", "sites.id", "sites.map")))
        read("MapInfo File", files) { checkNamedPoint(it) }
    }

    // GDAL: LVBAG | Read an LV BAG public space record with its identifier, name and type.
    @Test fun lvbagReadsPublicSpaceAttributes() = runTest(timeout = 120.seconds) {
        val xml = """<sl-bag-extract:bagStand
            xmlns:sl-bag-extract="http://www.kadaster.nl/schemas/lvbag/extract-deelbestand-lvc/v20200601"
            xmlns:sl="http://www.kadaster.nl/schemas/standlevering-generiek/1.0"
            xmlns:objecten="http://www.kadaster.nl/schemas/lvbag/imbag/objecten/v20200601">
            <sl:standBestand>
              <sl:objectType>OPR</sl:objectType>
              <sl-bag-extract:bagObject>
                <objecten:OpenbareRuimte>
                  <objecten:identificatie>0123300000000001</objecten:identificatie>
                  <objecten:naam>Esdoornlaan</objecten:naam>
                  <objecten:type>Weg</objecten:type>
                </objecten:OpenbareRuimte>
              </sl-bag-extract:bagObject>
            </sl:standBestand>
        </sl-bag-extract:bagStand>"""
        read("LVBAG", GdalFiles(file("public.xml", xml))) {
            assertEquals("0123300000000001", it.getFieldAsString("identificatie"))
            assertEquals("Esdoornlaan", it.getFieldAsString("naam"))
            assertEquals("Weg", it.getFieldAsString("type"))
        }
    }

    // GDAL: S57 | Create an empty chart and reopen its identification and compilation scale.
    @Test fun s57PersistsChartHeader() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val name = "$prefix-chart.000"
        val path = "/vsimem/$name"
        try {
            requireNotNull(runtime.getDriver("S57")).use { driver ->
                requireNotNull(driver.createVector(path, listOf("S57_EDTN=7", "S57_CSCL=12500"))).close()
            }
            runtime.openDataset(path, vector).use { dataset ->
                checkFeature(dataset, "S57", "DSID") {
                    assertEquals(name, it.getFieldAsString("DSID_DSNM"))
                    assertEquals("7", it.getFieldAsString("DSID_EDTN"))
                    assertEquals(12500, it.getFieldAsInteger("DSPM_CSCL"))
                }
            }
        } finally {
            runtime.deleteMemoryFile(path)
        }
    }

    // GDAL: DGN | Write a MicroStation line string using the default seed and check both vertices.
    @Test fun dgnPreservesLineStringElement() = runTest(timeout = 120.seconds) {
        val line = """{"type":"LineString","coordinates":[[12,45],[13,46]]}"""
        read("DGN", convert("DGN", "sites.dgn", "{}", line)) {
            assertEquals(4, it.getFieldAsInteger("Type"))
            // DGN reconstructs floating coordinates from integer units and the seed origin.
            checkLine(it, tolerance = 1e-10)
        }
    }

    // GDAL: GML | Reopen a GML point with its generated XSD and check the field and axis order.
    @Test fun gmlPreservesPointWithSchema() = runTest(timeout = 120.seconds) {
        val files = convert("GML", "sites.gml")
        assertTrue(files.files.any { it.name == "sites.xsd" })
        read("GML", files) { checkNamedPoint(it) }
    }

    // GDAL: GPX | Write and reopen a waypoint with a name and longitude and latitude.
    @Test fun gpxPreservesWaypointNameAndPosition() = runTest(timeout = 120.seconds) {
        read("GPX", convert("GPX", "sites.gpx"), "waypoints") { checkNamedPoint(it) }
    }

    // GDAL: KML | Write a placemark and check its name and coordinates after reopening.
    @Test fun kmlPreservesNamedPlacemark() = runTest(timeout = 120.seconds) {
        read("KML", convert("KML", "sites.kml")) { checkNamedPoint(it, "Name") }
    }

    // GDAL: ESRIJSON | Read a point feature set with a string attribute and spatial reference.
    @Test fun esriJsonReadsPointAndSpatialReference() = runTest(timeout = 120.seconds) {
        val json = """{"geometryType":"esriGeometryPoint","spatialReference":{"wkid":4326},
          "fields":[{"name":"name","type":"esriFieldTypeString","length":32}],
          "features":[{"attributes":{"name":"Maple"},"geometry":{"x":12,"y":45}}]}"""
        read("ESRIJSON", GdalFiles(file("esri.json", json))) { feature ->
            checkNamedPoint(feature)
            requireNotNull(feature.getGeometryRef()).use { geometry ->
                requireNotNull(geometry.getSpatialReference()).use { assertTrue(it.isGeographic()) }
            }
        }
    }

    // GDAL: TopoJSON | Expand a delta-encoded arc using the topology scale and translation.
    @Test fun topoJsonDecodesTransformedArcs() = runTest(timeout = 120.seconds) {
        val json = """{"type":"Topology","transform":{"scale":[0.5,1],"translate":[10,40]},
          "objects":{"route":{"type":"LineString","arcs":[0],"properties":{"name":"Maple"}}},
          "arcs":[[[4,5],[2,1]]]}"""
        read("TopoJSON", GdalFiles(file("route.topojson", json))) {
            assertEquals("Maple", it.getFieldAsString("name"))
            checkLine(it)
        }
    }

    // GDAL: OGR_GMT | Round-trip a point with a named attribute in a GMT ASCII vector file.
    @Test fun gmtPreservesNamedPoint() = runTest(timeout = 120.seconds) {
        read("OGR_GMT", convert("OGR_GMT", "sites.gmt")) { checkNamedPoint(it) }
    }

    // GDAL: WAsP | Write a constant-height contour and verify elevation and both endpoints.
    @Test fun waspPreservesContourElevation() = runTest(timeout = 120.seconds) {
        val line = """{"type":"LineString","coordinates":[[12,45,123],[13,46,123]]}"""
        read("WAsP", convert("WAsP", "sites.map", "{}", line)) {
            assertEquals(123.0, it.getFieldAsDouble("elevation"))
            checkLine(it)
        }
    }

    // GDAL: OpenFileGDB | Create a geodatabase directory and reopen a named point layer.
    @Test fun openFileGdbPersistsPointLayer() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val path = "/vsimem/$prefix-sites.gdb"
        try {
            source().use { it.translateVectorTo(path, "OpenFileGDB", listOf("-nln", "sites")) }
            runtime.openDataset(path, vector).use { dataset ->
                checkFeature(dataset, "OpenFileGDB", "sites") { checkNamedPoint(it) }
            }
        } finally {
            runtime.deleteMemoryFile(path)
        }
    }

    // GDAL: DXF | Export a point and verify the AutoCAD entity subclass and coordinates.
    @Test fun dxfPreservesPointEntity() = runTest(timeout = 120.seconds) {
        read("DXF", convert("DXF", "sites.dxf", "{}"), "entities") {
            assertTrue(it.getFieldAsString("SubClasses").contains("AcDbPoint"))
            checkPoint(it)
        }
    }

    // GDAL: GeoRSS | Reopen an RSS item and check its title and geographic coordinates.
    @Test fun geoRssPreservesItemTitleAndPosition() = runTest(timeout = 120.seconds) {
        read("GeoRSS", convert("GeoRSS", "sites.rss", """{"title":"Maple"}""")) {
            checkNamedPoint(it, "title")
        }
    }

    // GDAL: VFK | Read a cadastral attribute record and its VFK_FILENAME through a local SQLite cache.
    @Test fun vfkReadsAttributesAndSourceName() = runTest(timeout = 120.seconds) {
        val runtime = Gdal4k.runtime()
        val web = GdalPlatform.current().osName == "web"
        val name = "$datasetOutputPrefix-sites.vfk"
        val path = if (web) "/tmp/$name" else datasetOutputPath("sites.vfk")
        val dir = "/vsimem/$prefix-vfk"
        val content = """
            &HVERZE;"5.0"
            &HKODOVANI;"UTF-8"
            &BSITES;ID N10;NAZEV T30
            &DSITES;42;"Maple"
            &K
        """.trimIndent() + "\n"
        // Copy the semicolon-delimited bytes unchanged. VFK creates a sibling SQLite database
        // on first open, so the .vfk extension is only used on the local filesystem.
        try {
            runtime.writeMemoryFile("$dir/sites.csv", content.encodeToByteArray())
            requireNotNull(runtime.getDriver("CSV")).use { assertEquals(0, it.copyFiles("$dir/sites.csv", path)) }
            try {
                // A VRT resolves /tmp inside the web worker and opens the VFK with its own options.
                val xmlPath = path.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                val vrt = """<OGRVRTDataSource><OGRVRTLayer name="SITES">
                    <SrcDataSource relativeToVRT="0">$xmlPath</SrcDataSource>
                    <OpenOptions><OOI key="FILE_FIELD">YES</OOI><OOI key="SUPPRESS_GEOMETRY">YES</OOI></OpenOptions>
                    <SrcLayer>SITES</SrcLayer>
                </OGRVRTLayer></OGRVRTDataSource>"""
                read("OGR_VRT", GdalFiles(file("sites.vrt", vrt)), "SITES") { feature ->
                    assertEquals(42, feature.getFieldAsInteger("ID"))
                    assertEquals("Maple", feature.getFieldAsString("NAZEV"))
                    assertEquals(name, feature.getFieldAsString("VFK_FILENAME"))
                    assertNull(feature.getGeometryRef())
                }
            } finally {
                // Each rename opens its source, so move the VFK before the cache to avoid regenerating it.
                val raw = requireNotNull(runtime.getDriver("VFK")).use { it.rename(path, "$dir/sites.vfk") }
                val db = requireNotNull(runtime.getDriver("SQLite")).use {
                    it.rename(path.removeSuffix(".vfk") + ".db", "$dir/sites.db")
                }
                assertEquals(0, raw)
                assertEquals(0, db)
            }
        } finally {
            runtime.deleteMemoryFile(dir)
        }
    }

    // GDAL: PGDUMP | Generate a PostGIS SQL script with table creation, point EWKT and an insert.
    @Test fun pgDumpWritesPointInsertAndCommit() = runTest(timeout = 120.seconds) {
        val options = listOf("-nln", "sites", "-lco", "WRITE_EWKT_GEOM=YES")
        val sql = convert("PGDUMP", "sites.sql", arguments = options).mainFile().bytes.decodeToString()
        val table = "\"public\".\"sites\""
        assertTrue(sql.contains("CREATE TABLE $table"))
        val insert = sql.lineSequence().single { it.startsWith("INSERT INTO $table") }
        assertTrue(insert.contains("SRID=4326;POINT (12 45)"))
        assertTrue(insert.contains("'Maple'"))
        assertTrue(sql.trimEnd().endsWith("COMMIT;"))
    }

    // GDAL: OSM | Read a tagged OpenStreetMap XML node and verify its ID, name and coordinates.
    @Test fun osmReadsTaggedNode() = runTest(timeout = 120.seconds) {
        val xml = """<osm version="0.6" generator="gdal4k">
           <node id="42" lat="45.0" lon="12.0" version="1">
             <tag k="name" v="Maple"/>
             <tag k="natural" v="tree"/>
           </node>
         </osm>"""
        read("OSM", GdalFiles(file("site.osm", xml)), "points") {
            assertEquals("42", it.getFieldAsString("osm_id"))
            checkNamedPoint(it)
        }
    }

    // GDAL-LIMIT: GPSBabel | Reject creation without a GPSBABEL_DRIVER format. Conversion requires an external executable.
    @Test fun gpsBabelRequiresTargetFormat() = runTest(timeout = 120.seconds) {
        requireNotNull(Gdal4k.runtime().getDriver("GPSBabel")).use { driver ->
            assertEquals("GPSBabel", driver.getShortName())
            assertTrue(driver.hasOpenOption("GPSBABEL_DRIVER"))
            assertNull(driver.createVector("/vsimem/$prefix-sites.gpx"))
        }
    }

    // GDAL: OGR_PDS | Read a detached PDS3 ASCII table and derive a point from degree columns.
    @Test fun pdsReadsDetachedCoordinateTable() = runTest(timeout = 120.seconds) {
        val label = """
            PDS_VERSION_ID = PDS3
            RECORD_TYPE = FIXED_LENGTH
            RECORD_BYTES = 11
            FILE_RECORDS = 1
            ^TABLE = "SITES.TAB"
            OBJECT = TABLE
              NAME = SITES
              INTERCHANGE_FORMAT = ASCII
              ROWS = 1
              ROW_BYTES = 11
              COLUMNS = 2
              OBJECT = COLUMN
                NAME = LONGITUDE
                DATA_TYPE = ASCII_REAL
                START_BYTE = 1
                BYTES = 4
                UNIT = DEGREE
              END_OBJECT = COLUMN
              OBJECT = COLUMN
                NAME = LATITUDE
                DATA_TYPE = ASCII_REAL
                START_BYTE = 6
                BYTES = 4
                UNIT = DEGREE
              END_OBJECT = COLUMN
            END_OBJECT = TABLE
            END
        """.trimIndent() + "\n"
        val files = GdalFiles("sites.lbl", listOf(file("sites.lbl", label), file("SITES.TAB", "12.0 45.0\r\n")))
        read("OGR_PDS", files, "SITES") {
            assertEquals(12.0, it.getFieldAsDouble("LONGITUDE"))
            assertEquals(45.0, it.getFieldAsDouble("LATITUDE"))
            checkPoint(it)
        }
    }

    private fun file(name: String, text: String) = GdalFile(name, text.encodeToByteArray())

    private suspend fun source(properties: String = named, geometry: String = point): Dataset {
        val json = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":$properties,"geometry":$geometry}]}"""
        return Gdal4k.runtime().openDataset(file("input.geojson", json), vector)
    }

    private suspend fun convert(
        driver: String,
        name: String,
        properties: String = named,
        geometry: String = point,
        arguments: List<String> = emptyList(),
    ): GdalFiles = source(properties, geometry).use { it.translateVector(driver, name, arguments) }

    private suspend fun read(
        driver: String,
        files: GdalFiles,
        layerName: String? = null,
        check: suspend (Feature) -> Unit,
    ) {
        Gdal4k.runtime().openDataset(files, vector).use { checkFeature(it, driver, layerName, check) }
    }

    private suspend fun checkFeature(
        dataset: Dataset,
        driver: String,
        layerName: String?,
        check: suspend (Feature) -> Unit,
    ) {
        assertEquals(driver, dataset.getDriverShortName())
        val layer = if (layerName == null) dataset.getLayer(0) else dataset.getLayer(layerName)
        requireNotNull(layer).use {
            requireNotNull(it.getNextFeature()).use { feature -> check(feature) }
            assertNull(it.getNextFeature())
        }
    }

    private suspend fun checkNamedPoint(feature: Feature, field: String = "name") {
        assertEquals("Maple", feature.getFieldAsString(field))
        checkPoint(feature)
    }

    private suspend fun checkPoint(feature: Feature) {
        requireNotNull(feature.getGeometryRef()).use {
            assertEquals("POINT", it.getGeometryName())
            assertContentEquals(doubleArrayOf(12.0, 45.0, 0.0), it.getPoint(0))
        }
    }

    private suspend fun checkLine(feature: Feature, tolerance: Double = 0.0) {
        requireNotNull(feature.getGeometryRef()).use {
            assertEquals("LINESTRING", it.getGeometryName())
            assertEquals(2, it.getPointCount())
            for (index in 0..1) {
                val point = it.getPoint(index)
                assertEquals(3, point.size)
                assertEquals(12.0 + index, point[0], tolerance)
                assertEquals(45.0 + index, point[1], tolerance)
                assertEquals(0.0, point[2])
            }
        }
    }
}
