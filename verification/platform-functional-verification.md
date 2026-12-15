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

The default suite checks 20 operations across 19 drivers. GeoPackage has independent
raster and vector cases. Each row below describes one representative operation.
Registration alone establishes neither read nor write support. A passing row does
not establish every option, data type or file variant of that driver.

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

The new fixtures are [PortableRasterDriverTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableRasterDriverTest.kt),
[PortableVectorDriverTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableVectorDriverTest.kt)
and [PortableArrayDriverTest](../gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k/PortableArrayDriverTest.kt).
The consumer copies the same Kotlin sources and resolves the runtime and engine from Maven.
Standalone JPEG XL uses separate source and consumer examples. Zarr uses a temporary
directory under `/vsimem/` and deletes it after the last close. A flat `GdalFiles` bundle
cannot represent the Zarr directory tree.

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

When both suites emit JUnit XML in one CI job, `verification/ci.py` writes
`verification/results/published-consumer-<target>/driver-checks.csv`.
This covers web, the JVM aggregate and Linux ARM64 JVM runs, and locally executable
Native Gradle test tasks. Separate-host JVM jobs, cross-linked Native executables,
Android instrumentation and device-only builds still require their respective
evidence from the platform table. The CSV summarizes case execution and does
not certify the host, build identity or optional profiles.
