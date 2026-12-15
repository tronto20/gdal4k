## Functional verification on current platforms

Each executable row must run the shared public functional fixtures in the source project and an unrelated consumer of the published artifacts. The table describes the verification paths; an individual row passes only when a current CI run provides its actual case results. Compile-only targets and missing physical-device runs remain verification gaps. Overall GDAL coverage is tracked in [GDAL support](../GDAL_SUPPORT.md).

The shared suite includes dataset/band and raster utilities, vector/schema/layer operations, callbacks and transfers, and the multidimensional regression fixtures. For the current MDArray changes, run `MDArrayPlanningApiTest` and `MDArraySettersApiTest` on every execution row: exact counts and GDAL's processing-chunk choices for requested byte budgets; scalar, string, view and UInt64 boundary shapes; typed scale/offset without sample conversion; copied/cleared CRS and signed axes; captured unscaled transforms; and VRT close/reopen persistence. Web size_t boundary expectations reflect the actual wasm32 ABI. They do not omit the boundary fixture. Published consumers copy these current common fixtures, rather than substituting a startup probe.

| Platform / engine | Source functional suite | Published consumer | Execution label / remaining gap |
| --- | --- | --- | --- |
| JVM Linux x64 glibc | Native Linux job runs both JVM suites; assemble repeats runtime suite | Assemble runs explicit host payload consumer | Actual Linux x64 JVM/JNI |
| JVM Linux ARM64 glibc | Both JVM suites run against the verified staged engine on the actual ARM64 host; combined runs the same suites | Actual ARM64 runtime job | Actual ARM64 JVM/JNI; cross-build is separate |
| JVM macOS ARM64 | Native macOS job runs both JVM suites | Dedicated macOS published-JVM job | Actual Apple Silicon JVM/JNI |
| JVM Windows x64 | Native Windows job runs both JVM suites | Dedicated Windows published-JVM job | Actual Windows JVM/JNI |
| Native Linux x64 | `linuxX64Test` | Independent `linuxX64Test` | Actual x64 host |
| Native Linux ARM64 | x64 links, actual ARM64 job executes source binary | Same ARM64 job executes independently linked consumer | Actual ARM64; retain executable SHA and completed case stdout separately from cross-link receipt |
| Native macOS ARM64 | `macosArm64Test` | Independent `macosArm64Test` | Actual Apple Silicon host |
| Native Windows x64 | `mingwX64Test` | Independent `mingwX64Test` | Actual Windows host |
| Native iOS ARM64 | Compile/link only | Compile/link only | **Physical-device functional execution missing**; `--ios-device` does not change this branch |
| Native iOS simulator ARM64 | `iosSimulatorArm64Test` | Independent simulator test | Apple Silicon simulator; not physical iPhone/iPad |
| Android ARM64 | Instrumentation common fixtures | Independent published instrumentation consumer | ARM64 JNI through x86_64 emulator native bridge; **physical ARM64 device execution missing** |
| JS / Node | `jsNodeTest` | Independent `jsNodeTest` | Actual Node process |
| JS / browser | `jsBrowserTest` | Independent browser test | Chromium/ChromeHeadless |
| wasmJs / Node | `wasmJsNodeTest` | Independent `wasmJsNodeTest` | Actual Node process + Wasm engine |
| wasmJs / browser | `wasmJsBrowserTest` | Independent browser test | Chromium/ChromeHeadless + Wasm engine |

NC4 storage and persistence require the actual scientific capability. Scientific/combined profiles run the same rendered `DriverProfileApiTest` in source and published consumers on their configured desktop hosts; combined also has actual Linux ARM64 execution. Its existing `scientificArraySetters` checks Float32 scale/offset attributes across reopen, existing attribute type preservation, rejected half-type hints, unchanged samples, read-only behavior and CRS association clear. The existing `scientificArrayResampled` fixture independently reopens a Float64[4,4] NC4 array twice after writer closure and verifies total16, block[2,2], and processing chunks for requested 1-byte and 128-byte budgets. iOS, Android and web have no configured NC4 profile: their NC4 capability is unverified, and cannot be marked passed by the MEM/VRT fixtures.

Every accepted cell needs current source/test-merge identity, actual host or device identity, tested engine SHA/fingerprint, exact source and rendered-consumer fixture hashes, and the meaningful testcase names with successful execution and no unexpected skips. Native consumers must hide the producer engine/cinterop paths; JVM consumers must resolve only the requested published classifier in a fresh unrelated project. Compile-only, simulator, native-bridge and physical-device results retain separate labels. Configuration and source review establish no runtime acceptance.

## Portable driver tests

The default GDAL 3.12.4 catalog covers 166 driver names with 167 cases.
GeoPackage has separate raster and vector cases. The tests exercise a specific
operation for each of 163 drivers. Three cases exercise rejection only.
A successful test covers its stated operation and inputs. Read support, write
support and driver registration are separate properties.

| Coverage | Drivers | Cases | Scope |
| --- | ---: | ---: | --- |
| Functional | 163 | 164 | 119 raster, 43 vector, one array and one network operation |
| Rejection only | 3 | 3 | No successful conversion or database access claimed |

| Driver | Expected rejection | Required for a successful operation |
| --- | --- | --- |
| GPSBabel | Create without a target format | A GPSBabel executable and a supported output format |
| GNMDatabase | Create a network at a local file path | PostgreSQL driver and a PostgreSQL database |
| ADBC | Create through the read-only driver | An ADBC backend and a readable data source |

[The catalog](driver_checks.py) lists the baseline cases and reads the remaining
cases from the Kotlin sources. Each `// GDAL:` or `// GDAL-LIMIT:` marker records
a short driver name and the operation directly above its test. The checker compares
the result to the pinned inventory and rejects missing or duplicate entries.
To print the complete list with operations and test methods before running GDAL, use
`python3 verification/driver_checks.py --list`.

### Coverage by fixture

| Fixture | Cases | Drivers |
| --- | ---: | --- |
| [PortableRasterFilesTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterFilesTest.kt) | 8 | GDALG, PAux, GenBin, ENVI, EHdr, ISCE, RCM, MiraMonRaster |
| [PortableRasterSourcesTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterSourcesTest.kt) | 21 | DERIVED, GTI, SNAP_TIFF, LIBERTIFF, NITF, RPFTOC, ECRGTOC, HFA, SAR_CEOS, CEOS, JAXAPALSAR, GFF, ESRIC, AIG, AAIGrid, GRASSASCIIGrid, ISG, DTED, JDEM, ESAT, BSB |
| [PortableRasterTilesTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterTilesTest.kt) | 27 | TSX, COASP, MAP, KMLSUPEROVERLAY, PDF, MBTiles, CALS, WMTS, SENTINEL2, MRF, PNM, DOQ1, DOQ2, MFF, MFF2, GSC, FAST, BT, LAN, CPG, NDF, EIR, LCP, GTX, LOSLAS, NTv2, ACE2 |
| [PortableRasterGridsTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterGridsTest.kt) | 26 | SNODAS, KRO, ROI_PAC, RRASTER, BYN, NOAA_B, NSIDCbin, RIK, USGSDEM, GXF, NWT_GRD, NWT_GRC, ADRG, SRP, SAGA, XYZ, HF2, CTG, ZMap, NGSGEOID, IRIS, PRF, SIGDEM, TGA, STACTA, STACIT |
| [PortableRasterScienceTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterScienceTest.kt) | 26 | BMP, DIMAP, AirSAR, RS2, SAFE, PCIDSK, PCRaster, ILWIS, SRTMHGT, Leveller, Terragen, ISIS3, ISIS2, PDS, PDS4, VICAR, TIL, ERS, L1B, RMF, MSGN, RST, GSAG, GSBG, GS7BG, COSAR |
| [PortableVectorFormatsTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableVectorFormatsTest.kt) | 19 | MapInfo File, LVBAG, S57, DGN, GML, GPX, KML, ESRIJSON, TopoJSON, OGR_GMT, WAsP, OpenFileGDB, DXF, GeoRSS, VFK, PGDUMP, OSM, GPSBabel, OGR_PDS |
| [PortableVectorExchangeTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableVectorExchangeTest.kt) | 20 | GNMFile, GNMDatabase, EDIGEO, Idrisi, ODS, XLSX, SXF, Selafin, JML, VDV, MVT, MapML, GTFS, PMTiles, JSONFG, MiraMonVector, ADBC, AVCBin, AVCE00, AIVector |

The 20 baseline cases are listed below.

| Driver | Operation and checks |
| --- | --- |
| MEM | Write two Float64 bands, read a window and resample by averaging. |
| GTiff | Write a tiled GeoTIFF, close the source and read a window by offset. |
| COG | Warp two inputs into a mosaic, reopen and compare pixels and EPSG:3857. |
| VRT | Mosaic adjacent inputs and check the grid, separate bands and NoData. |
| JPEGXL | Encode standalone lossless JPEG XL and compare the decoded bytes. |
| PNG | Reopen the image alone and compare all 256 unsigned byte values. |
| JPEG | Compare decoded grayscale blocks at quality 100 with a tolerance of one level. |
| WEBP | Encode lossless RGB and compare all three bands independently. |
| JP2OpenJPEG | Encode reversible JPEG 2000 and check every sample. |
| GRIB | Write a GRIB2 wind grid and verify values, geotransform, units and height. |
| GPKG raster | Write PNG tiles and reopen a single byte band with the original grid and values. |
| GPKG vector | Commit and roll back feature edits, run SQL and copy and delete a layer. |
| GeoJSON | Export an edited feature and verify its attribute and replacement point. |
| ESRI Shapefile | Reopen the file set after source closure and check UTF-8 fields and geometry. |
| CSV | Preserve a quoted comma, Korean text, WKT points and integer types via the CSVT sidecar. |
| FlatGeobuf | Build a spatial index and use a rectangle to select one of two points. |
| GeoJSONSeq | Check the two record separators and reopen both features. |
| SQLite | Check the SQLite header, integer fields, UTF-8 text and point coordinates. |
| OGR_VRT | Read a VRT referencing a sibling CSV and build a geographic point from two columns. |
| Zarr | Create a compressed v2 array, verify Int64 values beyond ±2⁵³, edit across chunks and reopen to check all cells. |

The consumer copies the same Kotlin sources and resolves the runtime and engine from Maven.
Standalone JPEG XL uses separate source and consumer examples. Zarr uses a temporary
directory under `/vsimem/` and deletes it after the last close. A flat `GdalFiles` bundle
cannot represent the Zarr directory tree.

Several cases use a deliberately limited input. PDF checks encoding and the
embedded grayscale samples. WMTS reads a local capabilities document without
fetching network tiles. SENTINEL2 reads granule metadata. JAXAPALSAR checks a
noninitial HH scanline and leaves first-row alignment unverified. VFK checks
attributes using a temporary SQLite cache. MFF2 uses a directory on disk or in
the web worker, where a GDAL pipeline restricts the input driver to MFF2.
The browser tests require no network service for these fixtures.

GDAL 3.12.4 can dereference a null directory listing when deleting an in-memory
GNMFile network. The bundled Kotlin runtime raises `GdalException` before
`Driver.delete` can change a `/vsimem/` network. The network test verifies that
the persisted metadata remains readable. Once all handles are closed, remove
only your own temporary directory with `runtime.deleteMemoryFile(path)`.

### Checking results

Run the full source tasks and the matching consumer tests first. For example, on
Linux x64 with the repository build prerequisites and headless Chrome installed, run

```bash
./gradlew :gdal4k-runtime:jvmTest :gdal4k-runtime:linuxX64Test \
  :gdal4k-runtime:jsNodeTest :gdal4k-runtime:jsBrowserTest \
  :gdal4k-runtime:wasmJsNodeTest :gdal4k-runtime:wasmJsBrowserTest || exit 1
for target in jvm linuxX64 js wasmJs; do
  python3 verification/consumer.py --target "$target" || exit 1
done
for target in js wasmJs; do
  python3 verification/consumer.py --target "$target" --browser --no-publish || exit 1
done
python3 verification/driver_checks.py jvm linuxX64 js js-browser wasmJs wasmJs-browser
```

[driver_checks.py](driver_checks.py) reads the named Gradle JUnit reports and
uses only the consumer XML files whose SHA-256 digests match the current consumer
execution record. The command prints CSV and exits unsuccessfully
when either copy is missing, skipped, duplicated or failed. A target such as
`wasmJs-browser` requires its browser cases even when all Node cases passed.
Only request targets run in this workspace with the same sources and engine.

CI writes `verification/results/published-consumer-<target>/driver-checks.csv`
for JVM, web, Android instrumentation and locally executable Native Gradle test
tasks. The Windows and macOS JVM consumers compare against the matching host's
source XML from the same workflow. Android uses the device reports under
`androidTest-results/connected/androidMain`. Use `python3 verification/driver_checks.py android`
after running the Android test script on one device.

On Linux ARM64 the cross-linked Native test executables run directly on the
ARM64 host. CI checks the individual Kotlin/Native test results and retains the
logs, CSV and hashes under `verification/results/native-drivers-linuxArm64/`.
The iOS device build only checks compilation and linking. The simulator provides
the iOS runtime results. See the platform table for host, build identity and
optional profile requirements.
