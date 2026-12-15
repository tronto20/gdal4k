package dev.gdal4k.internal

import dev.gdal4k.*
import dev.gdal4k.runtime.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.io.encoding.Base64

internal class RuntimeEngine(private val transport: GdalTransport) {
    val supportsBinaryCoordinates: Boolean get() = transport.supportsBinaryCoordinates
    val supportsBinaryColumns: Boolean get() = transport.supportsBinaryColumns
    val supportsBinaryMD: Boolean get() = transport.supportsBinaryMD
    val supportsBinaryFiles: Boolean get() = transport.supportsBinaryFiles
    val supportsBinaryRaster: Boolean get() = transport.supportsBinaryRaster
    val supportsMDJsonStringSubtype: Boolean get() = transport.supportsMDJsonStringSubtype
    val supportsHttpInputPolicy: Boolean get() = transport.supportsHttpInputPolicy
    private val mutex = Mutex()
    // Native IDs increase monotonically and are never reused, including after close/rollback.
    // An atomic watermark protects every known earlier handle without retaining wrappers or IDs.
    private val knownHandleHighWatermark = MutableStateFlow(0uL)
    internal fun observeHandleId(id: String) {
        val number = canonicalHandleId(id) ?: return
        while (true) {
            val known = knownHandleHighWatermark.value
            if (number <= known || knownHandleHighWatermark.compareAndSet(known, number)) return
        }
    }
    private fun canonicalHandleId(id: String): ULong? = id.toULongOrNull()?.takeIf {
        it > 0uL && it.toString() == id
    }
    private fun canonicalHandleId(value: JsonElement): ULong? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::canonicalHandleId)
    private var closed = false
    suspend fun close() = withContext(NonCancellable) { mutex.withLock {
        if (!closed) { transport.close(); closed = true }
    } }
    suspend fun invoke(type: String, handle: String, method: String, parameters: Map<String, JsonElement>, attachment: Any? = null, binary: GdalBinaryCall? = null): JsonElement {
        val caller = currentCoroutineContext()
        if (method != "close") caller.ensureActive()
        val name = method.substringBefore('_')
        val ownedMDView = type == "MDArray" && (method == "transpose_IntArray" || method == "getUnscaled" ||
            method == "getView_String" || method == "getMask_List_String" || name == "getResampled")
        val ownedMDResampled = type == "MDArray" && name == "getResampled"
        val ownedMDList = type == "MDArray" && method == "getCoordinateVariables"
        val mdStatistics = type == "MDArray" && name in setOf("getStatistics", "computeStatistics")
        val mdPlanning = type == "MDArray" && name in setOf("getTotalElementsCount", "getProcessingChunkSize")
        val mdSetter = type == "MDArray" && method in setOf("setSpatialRef_SpatialReference", "setScale_Double_Int", "setOffset_Double_Int")
        val detachedMDValue = mdPlanning || mdSetter
        val cancellable = ownedMDView || ownedMDList || mdStatistics || detachedMDValue || transport.supportsHttpInputPolicy || ((type == "MDArray" || type == "Attribute") && name in setOf("read", "write", "readValues", "writeValues")) || type == "FeatureColumnStream" || name in setOf("writeMemoryFile", "readMemoryFile", "openColumnStream", "openDataset", "translate", "translateTo", "warp", "warpTo", "translateVector", "translateVectorTo",
            "demProcessing", "demProcessingTo", "rasterize", "rasterizeTo", "polygonize", "polygonizeTo", "footprint", "footprintTo", "tileIndex", "tileIndexTo", "multiDimTranslate", "multiDimTranslateFiles", "multiDimTranslateTo", "buildVRT",
            "sieveTo", "proximityTo", "fillNoData", "contour", "contourTo", "grid", "gridTo", "viewshed", "viewshedTo", "overlayTo",
            "transformPoints", "buildOverviews", "createCopy", "computeStatistics", "getHistogram", "getDefaultHistogram", "readRaster", "writeRaster", "readBlock", "writeBlock")
        val control = if (method != "close" && (cancellable || caller[GdalProgressContext] != null))
            GdalCallControl(caller[Job], caller[GdalProgressContext], "$type.$name") else null
        return mutex.withLock {
        // Snapshot under operation serialization, before observing this call's allocations.
        val freshHandleFloor = if (ownedMDList || ownedMDResampled || detachedMDValue) knownHandleHighWatermark.value else null
        if (method != "close") { caller.ensureActive(); check(!closed) { "GDAL runtime is closed" } }
        // Queued calls hold only caller references and metadata, never eagerly packed large buffers.
        val input = binary?.prepare?.invoke()
        val response = withContext(NonCancellable) {
        if (closed) {
            check(method == "close") { "GDAL runtime is closed" }
            return@withContext buildJsonObject { putJsonObject("result") { put("value", JsonNull) } }
        }
        val request = buildJsonObject {
            put("op", "runtime")
            putJsonObject("args") {
                put("type", type); put("handle", handle); put("method", method)
                put("parameters", JsonObject(parameters))
            }
        }
        if ((parameters["options"] as? JsonObject)?.containsKey("httpInputPolicy") == true) {
            require(type == "GdalRuntime" && method == "openDataset_String_DatasetOpenOptions" &&
                parameters["source"]?.jsonPrimitive?.content?.let { it.startsWith("http://", true) || it.startsWith("https://", true) } == true) {
                "HTTP input policy requires a direct HTTP(S) URL"
            }
        }
        val response = try {
            val text = if (binary == null) transport.call(request.toString(), attachment, control)
                else transport.callBinary(request.toString(), input, control).let { binary.output = it.bytes; it.json }
            Json.parseToJsonElement(text).jsonObject
        }
        catch (transportFailure: Throwable) {
            val cancelled = control?.cancellation()
            if (cancelled != null) { if (cancelled !== transportFailure) cancelled.addSuppressed(transportFailure); throw cancelled }
            throw transportFailure
        }
        // These detached metadata values allocate no registered output resources.
        // Fence ordinary calls too, before unvalidated IDs could affect handle bookkeeping.
        if (detachedMDValue) {
            try {
                check((response["allocatedHandles"] as? JsonArray)?.isEmpty() == true) {
                    "GDAL $name returned an invalid detached allocation ledger"
                }
            } catch (failure: Throwable) {
                val cancelled = try { control?.cancellation() } catch (observerFailure: Throwable) { observerFailure }
                val primary = cancelled ?: try {
                    response["error"]?.let { GdalException(it.jsonPrimitive.content) } ?: failure
                } catch (malformedError: Throwable) {
                    failure.addSuppressed(malformedError)
                    failure
                }
                if (primary !== failure) primary.addSuppressed(failure)
                closeAllocated(response, primary, freshHandleFloor, includeReturnedHandles = false)
                throw primary
            }
        }
        // Every native response carries its allocation ledger, even for ordinary non-controlled
        // getters. Observe it before unlock: another call may start before generated wrapping.
        (response["allocatedHandles"] as? JsonArray)?.forEach { id ->
            canonicalHandleId(id)?.let { observeHandleId(it.toString()) }
        }
        val failure = try {
            control?.cancellation() ?: response["error"]?.let { GdalException(it.jsonPrimitive.content) }
        } catch (failure: Throwable) {
            if (ownedMDView || ownedMDList || detachedMDValue) closeAllocated(response, failure, freshHandleFloor, includeReturnedHandles = !detachedMDValue)
            throw failure
        }
        if (failure != null) {
            closeAllocated(response, failure, freshHandleFloor, includeReturnedHandles = !detachedMDValue)
            throw failure
        }
        response
        }
        // Decode under the same lock in the original cancellable context. Multiple queued
        // reads cannot accumulate one decoded staging buffer each while another read starts.
        try {
            if (ownedMDView || ownedMDList || mdStatistics || detachedMDValue) caller.ensureActive()
            val value = response.getValue("result").jsonObject.getValue("value")
            if (mdSetter) {
                val accepted = value as? JsonPrimitive
                check(accepted != null && !accepted.isString && accepted.booleanOrNull != null) {
                    "GDAL $name returned an invalid metadata acceptance result"
                }
            }
            if (ownedMDView) {
                // Validate before the generated wrapper can claim the owned result. The
                // native registry encodes positive UInt64 IDs as canonical decimal strings.
                val id = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                val number = id?.toULongOrNull()
                check(number != null && number > 0uL && number.toString() == id &&
                    (response["allocatedHandles"] as? JsonArray)?.contains(value) == true) {
                    "GDAL $name returned an invalid owned handle"
                }
                if (ownedMDResampled) {
                    val allocated = response["allocatedHandles"] as? JsonArray
                    check(number > checkNotNull(freshHandleFloor) && allocated == JsonArray(listOf(value))) {
                        "GDAL $name returned an invalid fresh owned handle"
                    }
                }
            }
            if (ownedMDList) {
                val values = value as? JsonArray
                val allocated = response["allocatedHandles"] as? JsonArray
                val floor = checkNotNull(freshHandleFloor)
                check(values != null && allocated != null &&
                    values.all { canonicalHandleId(it)?.let { id -> id > floor } == true } &&
                    allocated.all { canonicalHandleId(it)?.let { id -> id > floor } == true } &&
                    values.size == values.toSet().size && allocated.size == allocated.toSet().size &&
                    values.toSet() == allocated.toSet()) {
                    "GDAL $name returned an invalid owned handle list"
                }
            }
            if (binary != null) binary.complete(value, binary.output)
            value
        } catch (failure: Throwable) {
            // A malformed binary reply or cancellation while decoding an input-open reply
            // must release the newly allocated dataset and its isolated file workspace too.
            withContext(NonCancellable) { closeAllocated(response, failure, freshHandleFloor, includeReturnedHandles = !detachedMDValue) }
            throw failure
        }
    }
    }
    private suspend fun closeAllocated(response: JsonObject, failure: Throwable, freshHandleFloor: ULong? = null, includeReturnedHandles: Boolean = true) {
        val allocated = try { response["allocatedHandles"]?.jsonArray.orEmpty() }
        catch (cleanup: Throwable) {
            failure.addSuppressed(cleanup)
            if (freshHandleFloor == null) return
            emptyList()
        }
        val cleanupIds = if (freshHandleFloor != null) {
            // An omitted/malformed ledger can still leave identifiable fresh IDs in the exact
            // top-level owned result. Never guess IDs recursively or accept earlier/noncanonical IDs.
            val returned = if (!includeReturnedHandles) emptyList() else when (val value = (response["result"] as? JsonObject)?.get("value")) {
                is JsonArray -> value.toList()
                is JsonPrimitive -> listOf(value)
                else -> emptyList()
            }
            (allocated + returned).mapNotNull { canonicalHandleId(it)?.takeIf { id -> id > freshHandleFloor } }
                .toSet().sortedDescending().map { JsonPrimitive(it.toString()) }
        } else allocated.asReversed()
        for (id in cleanupIds) {
            if (freshHandleFloor != null) observeHandleId(id.jsonPrimitive.content)
            try {
                val close = buildJsonObject {
                    put("op", "runtime")
                    putJsonObject("args") { put("type", "Handle"); put("handle", id); put("method", "close"); putJsonObject("parameters") {} }
                }
                val closed = Json.parseToJsonElement(transport.call(close.toString())).jsonObject
                closed["error"]?.let { throw GdalException(it.jsonPrimitive.content) }
            } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
        }
    }
}

internal open class RuntimeHandle(val engine: RuntimeEngine, private val id: String, private val parent: RuntimeHandle?) {
    init { engine.observeHandleId(id) }
    @kotlin.concurrent.Volatile private var closed = false
    internal val runtimeId: String get() = id
    fun checkOpen() { check(!closed) { "GDAL handle is closed" }; parent?.checkOpen() }
    suspend fun invoke(type: String, method: String, parameters: Map<String, JsonElement>): JsonElement {
        checkOpen()
        // GDAL 3.12.4 GNMFileNetwork::Delete dereferences a null VSIReadDir
        // result after removing the last file from an in-memory network.
        if (method == "delete_String" && this is Driver &&
            parameters.getValue("name").jsonPrimitive.content.startsWith("/vsimem/") &&
            getShortName() == "GNMFile"
        ) {
            throw GdalException("GNMFile cannot safely delete a /vsimem/ network. Use deleteMemoryFile on the owned directory.")
        }
        return engine.invoke(type, id, method, parameters)
    }
    suspend fun closeHandle() = withContext(NonCancellable) {
        if (!closed) {
            // Closing a borrowed handle never destroys the parent's GDAL object.
            engine.invoke("Handle", id, "close", emptyMap())
            closed = true
        }
    }
    fun handle(value: Any?): JsonElement {
        if (value == null) return JsonNull
        val h = value as? RuntimeHandle ?: error("Handle was not created by the bundled GDAL runtime")
        require(h.engine === engine) { "Handle belongs to another GDAL runtime" }
        h.checkOpen()
        val type = when(value) {
            is ColorTable -> "ColorTable"; is RasterAttributeTable -> "RasterAttributeTable"
            is Attribute -> "Attribute"; is Group -> "Group"; is MDArray -> "MDArray"; is Dimension -> "Dimension"
            is FieldDomain -> "FieldDomain"; is Relationship -> "Relationship"
            is Dataset -> "Dataset"; is Driver -> "Driver"; is Band -> "Band"
            is SpatialReference -> "SpatialReference"; is CoordinateTransformation -> "CoordinateTransformation"
            is GCP -> "GCP"; is Layer -> "Layer"; is Feature -> "Feature"
            is FeatureDefn -> "FeatureDefn"; is FieldDefn -> "FieldDefn"; is GeomFieldDefn -> "GeomFieldDefn"
            is Geometry -> "Geometry"; else -> error("Unknown GDAL handle")
        }
        return buildJsonObject { put("handle", h.id); put("type", type) }
    }
    fun encode(value: Any?): JsonElement = when(value) {
        null -> JsonNull
        is ViewshedOptions -> buildJsonObject {
            put("observerX", encode(value.observerX)); put("observerY", encode(value.observerY))
            put("observerHeight", encode(value.observerHeight)); put("targetHeight", encode(value.targetHeight))
            put("maxDistance", encode(value.maxDistance)); put("curvatureCoefficient", encode(value.curvatureCoefficient))
            put("mode", value.mode.code); put("output", value.output.code)
            put("visibleValue", value.visibleValue); put("invisibleValue", value.invisibleValue)
            put("outOfRangeValue", value.outOfRangeValue); put("noDataValue", encode(value.noDataValue))
        }
        is MDDataType -> encodeMDType(value)
        is MDValue -> encodeMDValue(value)
        is CodedFieldValue -> buildJsonObject { put("code", encode(value.code)); put("label", encode(value.label)) }
        is FieldDomainBound -> buildJsonObject { put("value", encode(value.value)); put("inclusive", value.inclusive) }
        is ColorEntry -> JsonArray(listOf(value.c1, value.c2, value.c3, value.c4).map(::JsonPrimitive))
        is ULong -> JsonPrimitive(value.toString())
        is BandRasterIOOptions -> buildJsonObject {
            put("xOffset", value.xOffset); put("yOffset", value.yOffset)
            put("xSize", value.xSize); put("ySize", value.ySize)
            put("bufferWidth", value.bufferWidth); put("bufferHeight", value.bufferHeight)
            put("resampling", value.resampling.code)
        }
        is RasterIOOptions -> buildJsonObject {
            put("xOffset", value.xOffset); put("yOffset", value.yOffset)
            put("xSize", value.xSize); put("ySize", value.ySize)
            put("bufferWidth", value.bufferWidth); put("bufferHeight", value.bufferHeight)
            put("bands", encode(value.bands)); put("resampling", value.resampling.code)
        }
        is String -> { require('\u0000' !in value) { "GDAL strings cannot contain NUL" }; JsonPrimitive(value) }
        is Boolean -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value.toString()) // JavaScript numbers cannot represent every Int64.
        is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonPrimitive(value.toString())
        is Float -> encode(value.toDouble())
        is Number -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.map { if (it is RuntimeHandle) handle(it) else encode(requireNotNull(it)) })
        is Array<*> -> JsonArray(value.map { encode(requireNotNull(it)) })
        is ByteArray -> JsonArray(value.map(::JsonPrimitive))
        is ShortArray -> JsonArray(value.map(::JsonPrimitive))
        is IntArray -> JsonArray(value.map(::JsonPrimitive))
        is LongArray -> JsonArray(value.map { encode(it) })
        is FloatArray -> JsonArray(value.map { encode(it) })
        is DoubleArray -> JsonArray(value.map { encode(it) })
        is DatasetOpenOptions -> buildJsonObject {
            put("update", value.accessMode == DatasetAccessMode.Update)
            put("kind", when(value.kind) { DatasetKind.Any -> 0; DatasetKind.Raster -> 2; DatasetKind.Vector -> 4; DatasetKind.Multidimensional -> 16 })
            put("options", encode(value.openOptions))
            value.httpInputPolicy?.let { policy ->
                require(engine.supportsHttpInputPolicy) { "HTTP input policy requires an HTTP-enabled engine (JS/wasmJs or the optional native HTTP profile)" }
                putJsonObject("httpInputPolicy") {
                    put("requestTimeoutMillis", policy.requestTimeoutMillis); put("maxRetries", policy.maxRetries)
                    put("retryDelayMillis", policy.retryDelayMillis); put("maxRetryDelayMillis", policy.maxRetryDelayMillis)
                    put("requireStrongETag", policy.requireStrongETag)
                }
            }
        }
        is DatasetInfoOptions -> buildJsonObject { put("arguments", encode(value.arguments)) }
        is GdalFiles -> buildJsonObject {
            put("main", value.main)
            put("files", JsonArray(value.files.map { file -> buildJsonObject {
                put("name", file.name); put("data", Base64.encode(file.bytes))
            } }))
        }
        else -> error("Unsupported GDAL argument: $value")
    }
}

internal fun decodeFiles(value: JsonElement): GdalFiles = value.jsonObject.let { files ->
    GdalFiles(files.getValue("main").jsonPrimitive.content, files.getValue("files").jsonArray.map { entry ->
        entry.jsonObject.let { file -> GdalFile(file.getValue("name").jsonPrimitive.content, Base64.decode(file.getValue("data").jsonPrimitive.content)) }
    })
}
