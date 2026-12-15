# Approved improvement program

The user authorized implementation, separate PRs, measured verification, full exact-HEAD CI,
Ready and sequential expected-SHA merges on 2026-10-18 (Asia/Seoul). Current main integration,
fresh reviews/rules/checks and tested-HEAD main ancestry remain mandatory for every PR.

Raster analysis, Grid/Viewshed, raster calculation, OGR layer/feature batches, optional driver
profiles, progress/cancellation and web input policies already have APIs on main. See README
and the driver profile documentation for their supported semantics and verification limits;
these are not missing APIs to reimplement.

| Order | Workstream | State |
| --- | --- | --- |
| 1 | Coordinate array transfer | Merged in PR29; tested HEAD confirmed in main |
| 2 | Vector column transfer | Merged in PR31: scoped GDAL Arrow C stream; controlled JVM measurements and full CI verified |
| 3 | File I/O copy reduction | Merged in PR32: negotiated binary file buffers, controlled JVM comparison, full exact-HEAD CI and tested HEAD ancestry verified |
| 4 | Multidimensional numeric transfer | Merged in PR33: protocol 5, controlled same-class JVM comparison, full exact-HEAD CI and tested HEAD main ancestry verified |
| 5 | JVM/Native HTTP input | Merged in PR34: optional CURL profile, actual Linux/Mac source/published runtime and controlled loopback comparison, full exact-HEAD CI and tested HEAD main ancestry verified; OS RSS increased |
| 6 | Valid-data raster footprint | Merged in PR35: valid-mask/NoData polygons, holes, memory/direct outputs, actual source/published runtime and functional diagnostics; full exact-HEAD CI and tested HEAD main ancestry verified |
| 7 | Raster tile index | Merged in PR36: explicit affine extent/location index, full current source/published runtime and diagnostics; exact-HEAD primary13/profiles7 and tested HEAD main ancestry verified |
| 8 | Multidimensional conversion | Merged in PR37: checked GDALMultiDimTranslate selection/type/shape/metadata semantics, MEM/GTiff and scientific OS NC4 fixtures, actual source/published consumers and functional diagnostics; full exact-HEAD CI and tested HEAD main ancestry verified |
| 9 | Multidimensional JSON string subtype | Merged in PR44: additive JsonText schema, protocol 6 negotiation, strict refusal and MEM/lifetime/independent-copy fixtures; all 34 required CI jobs and retained artifact evidence accepted on the tested head, with main ancestry and tree verified |
| 10 | Multidimensional metadata getters | Merged in PR45: independent CRS, unsigned block sizes, structural information, scale/offset values with storage types, and signed SRS axis mapping; all 25 required CI jobs and retained evidence for 46 logical artifacts accepted on the tested head, with main ancestry and merged tree verified |
| 11 | Windows diagnostic self-check readiness | Merged in PR46: owned-child nonce/PID marker and pipe EOF before dump capture, actual Windows success/quota and independent Native execution; all 25 required CI jobs and retained evidence for 46 logical artifacts accepted, with tested-head main ancestry and merged tree verified |
| 12 | Multidimensional transpose views | Merged in PR47: parent-scoped aliases, typed values, scalar/inserted axes and signed CRS mapping correction |
| 13 | Multidimensional unscaled views | Merged in PR48: captured scale/offset views, exact integer NoData classification and inverse-write corrections |
| 14 | Multidimensional string views and masks | Source implementation: parent-scoped slices/fields and read-only Byte masks, parser/CRS/exact64 corrections and fixtures; fresh engine and platform verification pending |

These workstreams are milestones toward the broader [full GDAL support goal](GDAL_SUPPORT.md).
The [default driver checks](verification/platform-functional-verification.md#portable-driver-tests)
run across JVM, Kotlin/Native, JS and wasmJs. Each host and execution environment needs its own results.
Isolated optional driver profiles do not establish a combined JVM distribution or complete
GDAL API/driver support.

The Linux x64 combined dependency profile was verified and merged in PR38, followed
by macOS ARM64 in PR40 and Linux ARM64 in PR41 with actual source/published consumers
and owned PostGIS cleanup. Linux ARM64 retains separate x64 cross-build and actual
ARM64 execution phases. Windows x64 combined was verified and merged in PR42,
including source/published consumers, Schannel revocation, owned PostGIS cleanup
and Winsock2 imports. PR43's lossless CI archive compression was verified and
merged; its tested head is an ancestor of fetched main. The remaining JVM
API/driver matrix stays open.

Performance claims require identical-input/environment speed, cumulative allocation and OS peak
RSS diagnostics with raw logs/hashes. Functional additions require correctness/error/lifetime
coverage and representative diagnostics. Preserve the default target/dependency/publication
policy. Verify actual source and independent published consumers. CI success and merge are
separate from remote package publication. Workstreams advance only after the previous tested
HEAD is confirmed in fetched main. Future worktrees/branches are retained unless separately
authorized for cleanup.
