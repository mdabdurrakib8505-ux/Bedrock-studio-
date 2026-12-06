package com.example.feature.viewer

import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import com.example.core.model.AnimationLoopMode
import com.example.core.model.BoneAnimationChannel
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelBone
import com.example.core.model.ModelCube
import com.example.core.model.ModelFaceDirection
import com.example.core.model.ModelGeometry
import com.example.core.model.ModelLocator
import com.example.core.model.ModelUvFace
import com.example.core.model.MolangKeyframe
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FilterReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.util.zip.ZipInputStream
import kotlin.math.max

data class StreamingModelResult(
    val mesh: BakedModelMesh? = null,
    val geometry: ModelGeometry? = null,
    val availableGeometries: List<String> = emptyList(),
    val selectedGeometryId: String? = null,
    val totalCubesInSource: Int = 0,
    val totalPolysInSource: Int = 0,
    val locatorsCount: Int = 0,
    val recommendSimplified: Boolean = false,
    val warnings: List<String> = emptyList(),
    val diagnosticsNote: String = "",
    val errorMessage: String? = null,
    val errorLine: Int = 1
)

/**
 * Character-stream wrapper tracking exact 1-based line numbers during single-pass [JsonReader] parsing.
 */
class LineCountingReader(reader: Reader) : FilterReader(reader) {
    var lineNumber: Int = 1
        private set
    private var lastWasCr = false

    override fun read(): Int {
        val c = super.read()
        if (c != -1) countChar(c)
        return c
    }

    override fun read(cbuf: CharArray, off: Int, len: Int): Int {
        val n = super.read(cbuf, off, len)
        if (n > 0) {
            for (i in off until off + n) {
                countChar(cbuf[i].code)
            }
        }
        return n
    }

    private fun countChar(ch: Int) {
        when (ch) {
            '\n'.code -> {
                if (!lastWasCr) lineNumber++
                lastWasCr = false
            }
            '\r'.code -> {
                lineNumber++
                lastWasCr = true
            }
            else -> lastWasCr = false
        }
    }
}

/**
 * Streaming zero-DOM parser for Bedrock `minecraft:geometry` (1.12+), legacy `geometry.*` (1.8.0),
 * `.bbmodel`, and Bedrock `.animation.json` files.
 *
 * Streams tokens straight into [MeshBatchBuilder]'s compact primitive arrays so 25,000+ cube models
 * load smoothly on mid-range phones without allocating a full JSON AST in heap memory.
 */
object StreamingModelLoader {

    const val MAX_FILE_BYTES: Long = 128L * 1024L * 1024L
    const val HARD_MAX_CUBES: Int = 65_000
    const val HARD_MAX_POLYS: Int = 120_000
    const val SIMPLIFY_RECOMMEND_THRESHOLD: Int = 15_000
    const val UI_CUBE_META_CAP: Int = 5_000

    fun parseModelFile(
        file: File,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false
    ): StreamingModelResult {
        if (!file.exists()) {
            return StreamingModelResult(errorMessage = "Model file does not exist: ${file.name}")
        }
        val size = file.length()
        if (size > MAX_FILE_BYTES) {
            return StreamingModelResult(
                errorMessage = "Model file exceeds ${MAX_FILE_BYTES / (1024 * 1024)} MB safety limit (${size / (1024 * 1024)} MB)."
            )
        }
        if (file.name.endsWith(".zip", ignoreCase = true)) {
            return parseArchivedGeoZip(file, targetGeometryId, simplifiedView)
        }
        return FileInputStream(file).use { fis ->
            parseModelStream(
                inputStream = fis,
                targetGeometryId = targetGeometryId,
                simplifiedView = simplifiedView,
                isBbModelHint = file.name.endsWith(".bbmodel", ignoreCase = true)
            )
        }
    }

    private fun parseArchivedGeoZip(
        file: File,
        targetGeometryId: String?,
        simplifiedView: Boolean
    ): StreamingModelResult {
        return runCatching {
            ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
                var entry = zis.nextEntry
                var chosenName: String? = null
                var chosenJson: String? = null
                while (entry != null) {
                    val name = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && !name.contains("..") &&
                        (name.endsWith(".geo.json", ignoreCase = true) || name.endsWith(".json", ignoreCase = true))
                    ) {
                        val baos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var totalRead = 0L
                        var n: Int
                        while (zis.read(buf).also { n = it } > 0) {
                            totalRead += n
                            if (totalRead > 32L * 1024L * 1024L) break
                            baos.write(buf, 0, n)
                        }
                        chosenName = name.substringAfterLast('/')
                        chosenJson = baos.toString(Charsets.UTF_8.name())
                        if (name.endsWith(".geo.json", ignoreCase = true)) break
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
                if (chosenJson == null) {
                    StreamingModelResult(
                        errorMessage = "No .geo.json model found inside ${file.name}."
                    )
                } else {
                    val parsed = parseModelString(
                        rawJson = chosenJson,
                        targetGeometryId = targetGeometryId,
                        simplifiedView = simplifiedView
                    )
                    val note = "Loaded inner geometry '$chosenName' from compressed .geo.zip archive."
                    parsed.copy(
                        diagnosticsNote = note,
                        warnings = (parsed.warnings + note).distinct(),
                        mesh = parsed.mesh?.copy(diagnosticsNote = note)
                    )
                }
            }
        }.getOrElse { t ->
            StreamingModelResult(
                errorMessage = "Failed to read archived model ${file.name}: ${t.message}"
            )
        }
    }

    fun parseModelString(
        rawJson: String,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false
    ): StreamingModelResult {
        if (rawJson.isBlank()) {
            return StreamingModelResult(errorMessage = "Model JSON is empty.", errorLine = 1)
        }
        return parseModelReader(
            reader = StringReader(rawJson),
            targetGeometryId = targetGeometryId,
            simplifiedView = simplifiedView,
            isBbModelHint = false
        )
    }

    fun parseModelStream(
        inputStream: InputStream,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false,
        isBbModelHint: Boolean = false
    ): StreamingModelResult = parseModelReader(
        reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 64 * 1024),
        targetGeometryId = targetGeometryId,
        simplifiedView = simplifiedView,
        isBbModelHint = isBbModelHint
    )

    fun parseModelReader(
        reader: Reader,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false,
        isBbModelHint: Boolean = false
    ): StreamingModelResult {
        val startNs = System.nanoTime()
        val lineReader = LineCountingReader(reader)
        val jr = JsonReader(lineReader).apply { isLenient = true }
        val warnings = LinkedHashSet<String>()

        return try {
            if (jr.peek() != JsonToken.BEGIN_OBJECT) {
                return StreamingModelResult(
                    errorMessage = "Model root must be a JSON object.",
                    errorLine = lineReader.lineNumber
                )
            }

            var formatVersion = if (isBbModelHint) "bbmodel" else "1.12.0"
            var foundGeoKey = false
            var isBbModel = false
            var detectedNonGeoType: String? = null
            val availableGeos = ArrayList<String>(4)
            var selectedMesh: BakedModelMesh? = null
            var selectedModelGeo: ModelGeometry? = null
            var selectedId: String? = null
            var totalCubesSeenInSelected = 0
            var totalPolysSeenInSelected = 0
            var bbResW = 64
            var bbResH = 64
            var bbName = "bbmodel"
            val bbElements = ArrayList<BbElementTemp>()
            val bbBoneAssignments = HashMap<String, String>() // elementUuid -> boneName
            val bbBones = ArrayList<BbBoneTemp>()

            jr.beginObject()
            while (jr.hasNext()) {
                val key = jr.nextName()
                when {
                    key == "format_version" -> {
                        formatVersion = readScalarString(jr) ?: "1.12.0"
                    }
                    key == "minecraft:client_entity" || key == "minecraft:attachable" -> {
                        detectedNonGeoType = key
                        jr.skipValue()
                    }
                    key == "minecraft:geometry" -> {
                        foundGeoKey = true
                        if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                            jr.beginArray()
                            var idx = 0
                            while (jr.hasNext()) {
                                if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                                    // Stream each geometry entry; bake full mesh if it matches targetGeometryId (or first if null)
                                    val peekRes = parseModernGeometryEntry(
                                        jr = jr,
                                        lineReader = lineReader,
                                        formatVersion = formatVersion,
                                        targetGeometryId = targetGeometryId,
                                        alreadyHaveSelected = selectedMesh != null,
                                        isFirstEntry = idx == 0,
                                        simplifiedView = simplifiedView,
                                        warnings = warnings,
                                        startNs = startNs
                                    )
                                    availableGeos += peekRes.identifier
                                    if (peekRes.baked != null) {
                                        selectedMesh = peekRes.baked
                                        selectedModelGeo = peekRes.uiGeo
                                        selectedId = peekRes.identifier
                                        totalCubesSeenInSelected = peekRes.totalCubesInGeo
                                        totalPolysSeenInSelected = peekRes.totalPolysInGeo
                                    }
                                    idx++
                                } else {
                                    jr.skipValue()
                                }
                            }
                            jr.endArray()
                        } else {
                            return StreamingModelResult(
                                errorMessage = "'minecraft:geometry' must be an array.",
                                errorLine = lineReader.lineNumber
                            )
                        }
                    }
                    key.startsWith("geometry.") -> {
                        foundGeoKey = true
                        availableGeos += key
                        val shouldBake = (targetGeometryId != null && geoIdsMatch(key, targetGeometryId)) ||
                            (targetGeometryId == null && selectedMesh == null)
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            if (shouldBake) {
                                val legacyRes = parseGeometryObjectBody(
                                    jr = jr,
                                    lineReader = lineReader,
                                    defaultId = key,
                                    formatVersion = formatVersion,
                                    isLegacy180 = true,
                                    simplifiedView = simplifiedView,
                                    warnings = warnings,
                                    startNs = startNs
                                )
                                selectedMesh = legacyRes.baked
                                selectedModelGeo = legacyRes.uiGeo
                                selectedId = legacyRes.identifier
                                totalCubesSeenInSelected = legacyRes.totalCubesInGeo
                                totalPolysSeenInSelected = legacyRes.totalPolysInGeo
                            } else {
                                jr.skipValue()
                            }
                        } else {
                            jr.skipValue()
                        }
                    }
                    key == "elements" -> {
                        isBbModel = true
                        foundGeoKey = true
                        if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                            parseBbElements(jr, lineReader, bbElements)
                        } else {
                            jr.skipValue()
                        }
                    }
                    key == "outliner" -> {
                        isBbModel = true
                        if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                            parseBbOutliner(jr, lineReader, parentBone = null, bbBones = bbBones, uuidToBone = bbBoneAssignments)
                        } else {
                            jr.skipValue()
                        }
                    }
                    key == "resolution" -> {
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            jr.beginObject()
                            while (jr.hasNext()) {
                                when (jr.nextName()) {
                                    "width" -> bbResW = readFloatSafe(jr, 64f).toInt().coerceAtLeast(1)
                                    "height" -> bbResH = readFloatSafe(jr, 64f).toInt().coerceAtLeast(1)
                                    else -> jr.skipValue()
                                }
                            }
                            jr.endObject()
                        } else {
                            jr.skipValue()
                        }
                    }
                    key == "name" -> {
                        bbName = readScalarString(jr)?.ifBlank { "bbmodel" } ?: bbName
                    }
                    key == "meta" -> {
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            jr.beginObject()
                            while (jr.hasNext()) {
                                val mk = jr.nextName()
                                if (mk == "model_format") {
                                    readScalarString(jr)
                                    isBbModel = true
                                } else {
                                    jr.skipValue()
                                }
                            }
                            jr.endObject()
                        } else {
                            jr.skipValue()
                        }
                    }
                    else -> jr.skipValue()
                }
            }
            jr.endObject()

            if (isBbModel && selectedMesh == null) {
                val bbBaked = bakeBbModel(
                    name = bbName,
                    texW = bbResW,
                    texH = bbResH,
                    elements = bbElements,
                    bones = bbBones,
                    uuidToBone = bbBoneAssignments,
                    simplifiedView = simplifiedView,
                    warnings = warnings,
                    startNs = startNs
                )
                availableGeos += bbBaked.identifier
                selectedMesh = bbBaked.baked
                selectedModelGeo = bbBaked.uiGeo
                selectedId = bbBaked.identifier
                totalCubesSeenInSelected = bbBaked.totalCubesInGeo
            }

            if (!foundGeoKey || selectedMesh == null) {
                val msg = when {
                    detectedNonGeoType != null && !foundGeoKey ->
                        "This file contains '$detectedNonGeoType' (client entity/attachable), not 3D geometry. Open it in Entity Preview or Editor instead."
                    !foundGeoKey ->
                        "Missing 'minecraft:geometry', 'geometry.*', or Blockbench 'elements' root key."
                    else ->
                        "No matching geometry found (requested '${targetGeometryId ?: "first"}', available: ${availableGeos.joinToString()})."
                }
                return StreamingModelResult(
                    availableGeometries = availableGeos,
                    warnings = warnings.toList(),
                    errorMessage = msg,
                    errorLine = lineReader.lineNumber
                )
            }

            StreamingModelResult(
                mesh = selectedMesh,
                geometry = selectedModelGeo,
                availableGeometries = availableGeos,
                selectedGeometryId = selectedId,
                totalCubesInSource = totalCubesSeenInSelected,
                totalPolysInSource = totalPolysSeenInSelected,
                locatorsCount = selectedMesh.locators.size,
                recommendSimplified = !simplifiedView &&
                    (totalCubesSeenInSelected + totalPolysSeenInSelected) > SIMPLIFY_RECOMMEND_THRESHOLD,
                warnings = warnings.toList(),
                diagnosticsNote = selectedMesh.diagnosticsNote,
                errorMessage = null,
                errorLine = 1
            )
        } catch (oom: OutOfMemoryError) {
            System.gc()
            StreamingModelResult(
                warnings = warnings.toList(),
                errorMessage = "Out of memory while baking model geometry (try Simplified View or close other tabs).",
                errorLine = lineReader.lineNumber
            )
        } catch (malformed: MalformedJsonException) {
            StreamingModelResult(
                warnings = warnings.toList(),
                errorMessage = malformed.message ?: "Malformed JSON syntax",
                errorLine = lineReader.lineNumber
            )
        } catch (eof: EOFException) {
            StreamingModelResult(
                warnings = warnings.toList(),
                errorMessage = "Unexpected end of JSON file",
                errorLine = lineReader.lineNumber
            )
        } catch (t: Throwable) {
            StreamingModelResult(
                warnings = warnings.toList(),
                errorMessage = t.message?.lineSequence()?.firstOrNull() ?: "Failed to stream model JSON",
                errorLine = lineReader.lineNumber
            )
        } finally {
            runCatching { jr.close() }
        }
    }

    private fun geoIdsMatch(actual: String, target: String?): Boolean {
        if (target.isNullOrBlank()) return false
        if (actual == target || actual.equals(target, ignoreCase = true)) return true
        val actualBase = actual.substringBefore(':').trim()
        val targetBase = target.substringBefore(':').trim()
        return actualBase.isNotEmpty() && actualBase.equals(targetBase, ignoreCase = true)
    }

    private data class GeoParseInternal(
        val identifier: String,
        val baked: BakedModelMesh?,
        val uiGeo: ModelGeometry?,
        val totalCubesInGeo: Int,
        val totalPolysInGeo: Int = 0
    )

    private fun parseModernGeometryEntry(
        jr: JsonReader,
        lineReader: LineCountingReader,
        formatVersion: String,
        targetGeometryId: String?,
        alreadyHaveSelected: Boolean,
        isFirstEntry: Boolean,
        simplifiedView: Boolean,
        warnings: MutableSet<String>,
        startNs: Long
    ): GeoParseInternal {
        var identifier = "geometry.unknown"
        var tw = 64
        var th = 64
        var bw = 2f
        var bh = 2f

        val builder = MeshBatchBuilder(256)
        val uiBones = ArrayList<ModelBone>(32)
        var totalCubesInGeo = 0
        var totalPolysInGeo = 0
        var skippedBones = false

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "description" -> {
                    if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                        jr.beginObject()
                        while (jr.hasNext()) {
                            when (jr.nextName()) {
                                "identifier" -> identifier = readScalarString(jr)?.ifBlank { "geometry.unknown" } ?: identifier
                                "texture_width" -> tw = readFloatSafe(jr, 64f).toInt()
                                "texture_height" -> th = readFloatSafe(jr, 64f).toInt()
                                "visible_bounds_width" -> bw = readFloatSafe(jr, 2f)
                                "visible_bounds_height" -> bh = readFloatSafe(jr, 2f)
                                else -> jr.skipValue()
                            }
                        }
                        jr.endObject()
                    } else {
                        jr.skipValue()
                    }
                    if (tw <= 0 || th <= 0) {
                        warnings += "Texture size ${tw}x$th invalid; defaulted to 64x64."
                        if (tw <= 0) tw = 64
                        if (th <= 0) th = 64
                    }
                }
                "bones" -> {
                    val shouldBake = when {
                        targetGeometryId != null -> geoIdsMatch(identifier, targetGeometryId) || (!alreadyHaveSelected && identifier == "geometry.unknown" && isFirstEntry)
                        else -> !alreadyHaveSelected
                    }
                    if (shouldBake && jr.peek() == JsonToken.BEGIN_ARRAY) {
                        val counts = parseBonesArray(
                            jr = jr,
                            lineReader = lineReader,
                            texW = tw,
                            texH = th,
                            simplifiedView = simplifiedView,
                            builder = builder,
                            uiBones = uiBones,
                            uiCubeBudget = UI_CUBE_META_CAP,
                            warnings = warnings
                        )
                        totalCubesInGeo = counts.cubes
                        totalPolysInGeo = counts.polys
                    } else {
                        skippedBones = true
                        jr.skipValue()
                    }
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        val matchesSelection = if (targetGeometryId != null) {
            geoIdsMatch(identifier, targetGeometryId)
        } else {
            !alreadyHaveSelected && isFirstEntry
        }

        if (!matchesSelection || skippedBones) {
            return GeoParseInternal(identifier, null, null, totalCubesInGeo, totalPolysInGeo)
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val diagNote = if (totalCubesInGeo == 0 && totalPolysInGeo == 0) {
            "Geometry parsed with ${uiBones.size} bones, 0 cubes, and 0 poly_mesh faces."
        } else {
            ""
        }
        val mesh = builder.build(
            identifier = identifier,
            formatVersion = formatVersion,
            textureWidth = tw,
            textureHeight = th,
            visibleBoundsWidth = bw,
            visibleBoundsHeight = bh,
            warnings = warnings.toList(),
            parseBakeMs = elapsedMs,
            isSimplified = simplifiedView && (totalCubesInGeo > builder.bakedCubeCount || totalPolysInGeo > builder.bakedPolyCount),
            diagnosticsNote = diagNote
        )
        val geoMeta = ModelGeometry(
            identifier = identifier,
            formatVersion = formatVersion,
            textureWidth = tw.coerceAtLeast(1),
            textureHeight = th.coerceAtLeast(1),
            visibleBoundsWidth = bw,
            visibleBoundsHeight = bh,
            bones = uiBones
        )
        return GeoParseInternal(identifier, mesh, geoMeta, totalCubesInGeo, totalPolysInGeo)
    }

    private fun parseGeometryObjectBody(
        jr: JsonReader,
        lineReader: LineCountingReader,
        defaultId: String,
        formatVersion: String,
        isLegacy180: Boolean,
        simplifiedView: Boolean,
        warnings: MutableSet<String>,
        startNs: Long
    ): GeoParseInternal {
        var tw = 64
        var th = 64
        var bw = 2f
        var bh = 2f
        var identifier = defaultId
        val builder = MeshBatchBuilder(256)
        val uiBones = ArrayList<ModelBone>(32)
        var totalCubesInGeo = 0
        var totalPolysInGeo = 0

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "description" -> {
                    if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                        jr.beginObject()
                        while (jr.hasNext()) {
                            when (jr.nextName()) {
                                "identifier" -> identifier = readScalarString(jr)?.ifBlank { defaultId } ?: identifier
                                "texture_width", "texturewidth" -> tw = readFloatSafe(jr, 64f).toInt()
                                "texture_height", "textureheight" -> th = readFloatSafe(jr, 64f).toInt()
                                "visible_bounds_width" -> bw = readFloatSafe(jr, 2f)
                                "visible_bounds_height" -> bh = readFloatSafe(jr, 2f)
                                else -> jr.skipValue()
                            }
                        }
                        jr.endObject()
                    } else jr.skipValue()
                }
                "texturewidth", "texture_width" -> tw = readFloatSafe(jr, 64f).toInt()
                "textureheight", "texture_height" -> th = readFloatSafe(jr, 64f).toInt()
                "visible_bounds_width" -> bw = readFloatSafe(jr, 2f)
                "visible_bounds_height" -> bh = readFloatSafe(jr, 2f)
                "bones" -> {
                    if (tw <= 0 || th <= 0) {
                        warnings += "Texture size ${tw}x$th invalid; defaulted to 64x64."
                        if (tw <= 0) tw = 64
                        if (th <= 0) th = 64
                    }
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        val counts = parseBonesArray(
                            jr = jr,
                            lineReader = lineReader,
                            texW = tw,
                            texH = th,
                            simplifiedView = simplifiedView,
                            builder = builder,
                            uiBones = uiBones,
                            uiCubeBudget = UI_CUBE_META_CAP,
                            warnings = warnings
                        )
                        totalCubesInGeo = counts.cubes
                        totalPolysInGeo = counts.polys
                    } else jr.skipValue()
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        if (tw <= 0) tw = 64
        if (th <= 0) th = 64
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val mesh = builder.build(
            identifier = identifier,
            formatVersion = if (isLegacy180) "1.8.0" else formatVersion,
            textureWidth = tw,
            textureHeight = th,
            visibleBoundsWidth = bw,
            visibleBoundsHeight = bh,
            warnings = warnings.toList(),
            parseBakeMs = elapsedMs,
            isSimplified = simplifiedView && (totalCubesInGeo > builder.bakedCubeCount || totalPolysInGeo > builder.bakedPolyCount)
        )
        val geoMeta = ModelGeometry(
            identifier = identifier,
            formatVersion = if (isLegacy180) "1.8.0" else formatVersion,
            textureWidth = tw,
            textureHeight = th,
            visibleBoundsWidth = bw,
            visibleBoundsHeight = bh,
            bones = uiBones
        )
        return GeoParseInternal(identifier, mesh, geoMeta, totalCubesInGeo, totalPolysInGeo)
    }

    private data class BonesCountResult(val cubes: Int, val polys: Int)

    private class TempPolyMeshData {
        var normalizedUvs = false
        val positions = ArrayList<FloatArray>()
        val normals = ArrayList<FloatArray>()
        val uvs = ArrayList<FloatArray>()
        val polys = ArrayList<List<IntArray>>()
    }

    private fun parseBonesArray(
        jr: JsonReader,
        lineReader: LineCountingReader,
        texW: Int,
        texH: Int,
        simplifiedView: Boolean,
        builder: MeshBatchBuilder,
        uiBones: MutableList<ModelBone>,
        uiCubeBudget: Int,
        warnings: MutableSet<String>
    ): BonesCountResult {
        var totalCubes = 0
        var totalPolys = 0
        var uiCubesCount = 0
        var boneCounter = 0

        jr.beginArray()
        while (jr.hasNext()) {
            if (jr.peek() != JsonToken.BEGIN_OBJECT) {
                jr.skipValue()
                continue
            }
            val boneStartLine = lineReader.lineNumber
            var boneName = "bone_$boneCounter"
            var nameLine = boneStartLine
            var parentName: String? = null
            var px = 0f; var py = 0f; var pz = 0f
            var rx = 0f; var ry = 0f; var rz = 0f
            var brx = 0f; var bry = 0f; var brz = 0f
            var boneMirror = false
            var boneInflate = 0f
            var neverRender = false

            val pendingCubes = ArrayList<TempCubeData>(16)
            val pendingLocators = ArrayList<ModelLocator>(4)
            var pendingPolyMesh: TempPolyMeshData? = null

            jr.beginObject()
            while (jr.hasNext()) {
                when (jr.nextName()) {
                    "name" -> {
                        nameLine = lineReader.lineNumber
                        boneName = readScalarString(jr)?.ifBlank { "bone_$boneCounter" } ?: boneName
                    }
                    "parent" -> parentName = readScalarString(jr)
                    "pivot" -> {
                        val arr = readFloat3(jr, 0f, 0f, 0f)
                        px = arr[0]; py = arr[1]; pz = arr[2]
                    }
                    "rotation" -> {
                        val arr = readFloat3(jr, 0f, 0f, 0f)
                        rx = arr[0]; ry = arr[1]; rz = arr[2]
                    }
                    "bind_pose_rotation" -> {
                        val arr = readFloat3(jr, 0f, 0f, 0f)
                        brx = arr[0]; bry = arr[1]; brz = arr[2]
                    }
                    "mirror" -> boneMirror = readBooleanSafe(jr, false)
                    "inflate" -> boneInflate = readFloatSafe(jr, 0f)
                    "neverRender", "neverrender" -> neverRender = readBooleanSafe(jr, false)
                    "locators" -> {
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            parseLocatorsObject(jr, pendingLocators)
                        } else {
                            jr.skipValue()
                        }
                    }
                    "poly_mesh" -> {
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            pendingPolyMesh = parseSinglePolyMesh(jr, HARD_MAX_POLYS - totalPolys, warnings)
                            totalPolys += pendingPolyMesh.polys.size
                        } else {
                            jr.skipValue()
                        }
                    }
                    "texture_meshes" -> {
                        warnings += "texture_meshes sprite extrusion present in bone (metadata parsed)."
                        jr.skipValue()
                    }
                    "cubes" -> {
                        if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                            jr.beginArray()
                            while (jr.hasNext()) {
                                if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                                    totalCubes++
                                    if (totalCubes <= HARD_MAX_CUBES) {
                                        val cubeData = parseSingleCube(jr)
                                        pendingCubes += cubeData
                                    } else {
                                        if (totalCubes == HARD_MAX_CUBES + 1) {
                                            warnings += "Model exceeded $HARD_MAX_CUBES cubes; extra cubes clipped for GPU stability."
                                        }
                                        jr.skipValue()
                                    }
                                } else {
                                    jr.skipValue()
                                }
                            }
                            jr.endArray()
                        } else jr.skipValue()
                    }
                    else -> jr.skipValue()
                }
            }
            jr.endObject()

            val boneIdx = builder.addBone(
                name = boneName,
                parentName = parentName,
                pivotX = px, pivotY = py, pivotZ = pz,
                rotX = rx, rotY = ry, rotZ = rz,
                bindRotX = brx, bindRotY = bry, bindRotZ = brz,
                neverRender = neverRender,
                cubeCount = pendingCubes.size,
                jsonLine = nameLine,
                minX = 0f, minY = 0f, minZ = 0f,
                maxX = 0f, maxY = 0f, maxZ = 0f,
                polyCount = 0
            )

            for (loc in pendingLocators) {
                val ox = loc.position.getOrElse(0) { 0f }
                val oy = loc.position.getOrElse(1) { 0f }
                val oz = loc.position.getOrElse(2) { 0f }
                builder.addLocator(boneName = boneName, boneIndex = boneIdx, name = loc.name, x = ox, y = oy, z = oz)
            }

            var bMinX = Float.POSITIVE_INFINITY
            var bMinY = Float.POSITIVE_INFINITY
            var bMinZ = Float.POSITIVE_INFINITY
            var bMaxX = Float.NEGATIVE_INFINITY
            var bMaxY = Float.NEGATIVE_INFINITY
            var bMaxZ = Float.NEGATIVE_INFINITY
            val boneUiCubes = if (uiCubesCount < uiCubeBudget) ArrayList<ModelCube>(minOf(pendingCubes.size, 32)) else null

            val stride = if (simplifiedView && pendingCubes.size > 4) 3 else 1
            for (cIdx in pendingCubes.indices) {
                val c = pendingCubes[cIdx]
                val effectiveInflate = if (c.hasInflate) c.inflate else boneInflate
                val effectiveMirror = if (c.hasMirror) c.mirror else boneMirror

                val ex0 = c.ox - effectiveInflate
                val ey0 = c.oy - effectiveInflate
                val ez0 = c.oz - effectiveInflate
                val ex1 = c.ox + c.sx + effectiveInflate
                val ey1 = c.oy + c.sy + effectiveInflate
                val ez1 = c.oz + c.sz + effectiveInflate
                if (ex0 < bMinX) bMinX = ex0; if (ex1 > bMaxX) bMaxX = ex1
                if (ey0 < bMinY) bMinY = ey0; if (ey1 > bMaxY) bMaxY = ey1
                if (ez0 < bMinZ) bMinZ = ez0; if (ez1 > bMaxZ) bMaxZ = ez1

                val keepInSimplify = !simplifiedView || (cIdx % stride == 0) || (c.sx * c.sy * c.sz >= 8f)
                if (keepInSimplify) {
                    builder.emitCube(
                        boneIndex = boneIdx,
                        texW = texW,
                        texH = texH,
                        ox = c.ox, oy = c.oy, oz = c.oz,
                        sx = c.sx, sy = c.sy, sz = c.sz,
                        inflate = effectiveInflate,
                        mirror = effectiveMirror,
                        boxU = c.uvU,
                        boxV = c.uvV,
                        faceUvs = c.faceUvs,
                        cubeRot = c.rot,
                        cubePivot = c.pivot
                    )
                }

                if (boneUiCubes != null && uiCubesCount < uiCubeBudget) {
                    boneUiCubes += ModelCube(
                        id = "${boneName}_$cIdx",
                        origin = listOf(c.ox, c.oy, c.oz),
                        size = listOf(c.sx, c.sy, c.sz),
                        uv = listOf(c.uvU, c.uvV),
                        rotation = c.rot?.toList(),
                        pivot = c.pivot?.toList(),
                        inflate = effectiveInflate,
                        mirror = effectiveMirror,
                        faceUvs = c.faceUvs
                    )
                    uiCubesCount++
                }
            }

            var emittedPolys = 0
            pendingPolyMesh?.let { pm ->
                val polyListToEmit = if (simplifiedView && pm.polys.size > 40) {
                    pm.polys.filterIndexed { idx, _ -> idx % 2 == 0 }
                } else {
                    pm.polys
                }
                emittedPolys = builder.emitPolyMesh(
                    boneIndex = boneIdx,
                    texW = texW,
                    texH = texH,
                    positions = pm.positions,
                    normals = pm.normals,
                    uvs = pm.uvs,
                    normalizedUvs = pm.normalizedUvs,
                    polys = polyListToEmit
                )
                for (pos in pm.positions) {
                    if (pos[0] < bMinX) bMinX = pos[0]; if (pos[0] > bMaxX) bMaxX = pos[0]
                    if (pos[1] < bMinY) bMinY = pos[1]; if (pos[1] > bMaxY) bMaxY = pos[1]
                    if (pos[2] < bMinZ) bMinZ = pos[2]; if (pos[2] > bMaxZ) bMaxZ = pos[2]
                }
            }

            if (pendingCubes.isNotEmpty() || emittedPolys > 0) {
                builder.updateBoneBoundsAndCount(
                    boneIndex = boneIdx,
                    cubeCount = pendingCubes.size,
                    minX = bMinX, minY = bMinY, minZ = bMinZ,
                    maxX = bMaxX, maxY = bMaxY, maxZ = bMaxZ,
                    polyCount = emittedPolys
                )
            }

            uiBones += ModelBone(
                name = boneName,
                parent = parentName,
                pivot = listOf(px, py, pz),
                rotation = listOf(rx, ry, rz),
                bindPoseRotation = listOf(brx, bry, brz),
                mirror = boneMirror,
                inflate = boneInflate,
                neverRender = neverRender,
                cubes = boneUiCubes ?: emptyList(),
                polyCount = emittedPolys,
                locators = pendingLocators,
                jsonLine = nameLine
            )
            boneCounter++
        }
        jr.endArray()
        return BonesCountResult(totalCubes, totalPolys)
    }

    private fun parseLocatorsObject(jr: JsonReader, out: MutableList<ModelLocator>) {
        jr.beginObject()
        while (jr.hasNext()) {
            val locName = jr.nextName()
            when (jr.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    val v = readFloat3(jr, 0f, 0f, 0f)
                    out += ModelLocator(name = locName, position = listOf(v[0], v[1], v[2]))
                }
                JsonToken.BEGIN_OBJECT -> {
                    var offset = floatArrayOf(0f, 0f, 0f)
                    jr.beginObject()
                    while (jr.hasNext()) {
                        when (jr.nextName()) {
                            "offset", "position" -> offset = readFloat3(jr, 0f, 0f, 0f)
                            else -> jr.skipValue()
                        }
                    }
                    jr.endObject()
                    out += ModelLocator(name = locName, position = listOf(offset[0], offset[1], offset[2]))
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()
    }

    private fun parseSinglePolyMesh(
        jr: JsonReader,
        remainingPolyBudget: Int,
        warnings: MutableSet<String>
    ): TempPolyMeshData {
        val pm = TempPolyMeshData()
        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "normalized_uvs" -> pm.normalizedUvs = readBooleanSafe(jr, false)
                "positions" -> {
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        jr.beginArray()
                        while (jr.hasNext()) {
                            pm.positions += readFloat3(jr, 0f, 0f, 0f)
                        }
                        jr.endArray()
                    } else jr.skipValue()
                }
                "normals" -> {
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        jr.beginArray()
                        while (jr.hasNext()) {
                            pm.normals += readFloat3(jr, 0f, 1f, 0f)
                        }
                        jr.endArray()
                    } else jr.skipValue()
                }
                "uvs" -> {
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        jr.beginArray()
                        while (jr.hasNext()) {
                            pm.uvs += readFloat2(jr, 0f, 0f)
                        }
                        jr.endArray()
                    } else jr.skipValue()
                }
                "polys" -> {
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        jr.beginArray()
                        while (jr.hasNext()) {
                            if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                                if (pm.polys.size < remainingPolyBudget.coerceAtLeast(0)) {
                                    val verts = ArrayList<IntArray>(4)
                                    jr.beginArray()
                                    while (jr.hasNext()) {
                                        when (jr.peek()) {
                                            JsonToken.BEGIN_ARRAY -> {
                                                val triple = intArrayOf(0, -1, -1)
                                                jr.beginArray()
                                                var vi = 0
                                                while (jr.hasNext()) {
                                                    if (vi < 3) {
                                                        triple[vi] = readFloatSafe(jr, 0f).toInt()
                                                    } else {
                                                        jr.skipValue()
                                                    }
                                                    vi++
                                                }
                                                jr.endArray()
                                                verts += triple
                                            }
                                            JsonToken.NUMBER -> {
                                                // Fallback flat index array [pIdx, ...]
                                                val pIdx = readFloatSafe(jr, 0f).toInt()
                                                verts += intArrayOf(pIdx, pIdx, pIdx)
                                            }
                                            else -> jr.skipValue()
                                        }
                                    }
                                    jr.endArray()
                                    if (verts.size >= 3) {
                                        pm.polys += verts
                                    }
                                } else {
                                    warnings += "Model exceeded $HARD_MAX_POLYS poly_mesh faces; remaining faces clipped."
                                    jr.skipValue()
                                }
                            } else {
                                jr.skipValue()
                            }
                        }
                        jr.endArray()
                    } else jr.skipValue()
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()
        return pm
    }

    private class TempCubeData {
        var ox = 0f; var oy = 0f; var oz = 0f
        var sx = 1f; var sy = 1f; var sz = 1f
        var uvU = 0f; var uvV = 0f
        var faceUvs: MutableMap<ModelFaceDirection, ModelUvFace>? = null
        var rot: FloatArray? = null
        var pivot: FloatArray? = null
        var inflate = 0f
        var hasInflate = false
        var mirror = false
        var hasMirror = false
    }

    private fun parseSingleCube(jr: JsonReader): TempCubeData {
        val c = TempCubeData()
        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "origin" -> {
                    val v = readFloat3(jr, 0f, 0f, 0f)
                    c.ox = v[0]; c.oy = v[1]; c.oz = v[2]
                }
                "size" -> {
                    val v = readFloat3(jr, 1f, 1f, 1f)
                    c.sx = v[0]; c.sy = v[1]; c.sz = v[2]
                }
                "uv" -> {
                    when (jr.peek()) {
                        JsonToken.BEGIN_ARRAY -> {
                            val uv2 = readFloat2(jr, 0f, 0f)
                            c.uvU = uv2[0]; c.uvV = uv2[1]
                        }
                        JsonToken.BEGIN_OBJECT -> {
                            c.faceUvs = parsePerFaceUvMap(jr)
                        }
                        else -> jr.skipValue()
                    }
                }
                "rotation" -> c.rot = readFloat3(jr, 0f, 0f, 0f)
                "pivot" -> c.pivot = readFloat3(jr, 0f, 0f, 0f)
                "inflate" -> {
                    c.inflate = readFloatSafe(jr, 0f)
                    c.hasInflate = true
                }
                "mirror" -> {
                    c.mirror = readBooleanSafe(jr, false)
                    c.hasMirror = true
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()
        return c
    }

    private fun parsePerFaceUvMap(jr: JsonReader): MutableMap<ModelFaceDirection, ModelUvFace> {
        val map = LinkedHashMap<ModelFaceDirection, ModelUvFace>(6)
        jr.beginObject()
        while (jr.hasNext()) {
            val faceKey = jr.nextName()
            val dir = ModelFaceDirection.entries.firstOrNull { it.jsonKey.equals(faceKey, ignoreCase = true) }
            if (dir != null && jr.peek() == JsonToken.BEGIN_OBJECT) {
                var uv = floatArrayOf(0f, 0f)
                var uvSize: FloatArray? = null
                var rot = 0
                jr.beginObject()
                while (jr.hasNext()) {
                    when (jr.nextName()) {
                        "uv" -> uv = readFloat2(jr, 0f, 0f)
                        "uv_size" -> uvSize = readFloat2(jr, 0f, 0f)
                        "rotation" -> rot = readFloatSafe(jr, 0f).toInt()
                        else -> jr.skipValue()
                    }
                }
                jr.endObject()
                map[dir] = ModelUvFace(
                    uv = listOf(uv[0], uv[1]),
                    uvSize = uvSize?.let { listOf(it[0], it[1]) },
                    rotation = rot
                )
            } else {
                jr.skipValue()
            }
        }
        jr.endObject()
        return map
    }

    // ---- .bbmodel streaming helpers ----

    private class BbElementTemp {
        var uuid = ""
        var name = "cube"
        var ox = 0f; var oy = 0f; var oz = 0f
        var sx = 1f; var sy = 1f; var sz = 1f
        var uvU = 0f; var uvV = 0f
        var faceUvs: MutableMap<ModelFaceDirection, ModelUvFace>? = null
        var rot: FloatArray? = null
        var pivot: FloatArray? = null
        var inflate = 0f
        var mirror = false
        var visible = true
    }

    private data class BbBoneTemp(
        val name: String,
        val parentName: String?,
        val px: Float, val py: Float, val pz: Float,
        val rx: Float, val ry: Float, val rz: Float,
        val mirror: Boolean,
        val visible: Boolean,
        val line: Int
    )

    private fun parseBbElements(
        jr: JsonReader,
        lineReader: LineCountingReader,
        out: MutableList<BbElementTemp>
    ) {
        jr.beginArray()
        while (jr.hasNext()) {
            if (jr.peek() != JsonToken.BEGIN_OBJECT) {
                jr.skipValue(); continue
            }
            val el = BbElementTemp()
            var fx = 0f; var fy = 0f; var fz = 0f
            var tx = 4f; var ty = 4f; var tz = 4f
            var hasBoxUv = true
            jr.beginObject()
            while (jr.hasNext()) {
                when (jr.nextName()) {
                    "uuid" -> el.uuid = readScalarString(jr) ?: ""
                    "name" -> el.name = readScalarString(jr) ?: "cube"
                    "from" -> {
                        val a = readFloat3(jr, 0f, 0f, 0f)
                        fx = a[0]; fy = a[1]; fz = a[2]
                    }
                    "to" -> {
                        val a = readFloat3(jr, 4f, 4f, 4f)
                        tx = a[0]; ty = a[1]; tz = a[2]
                    }
                    "uv_offset" -> {
                        val u = readFloat2(jr, 0f, 0f)
                        el.uvU = u[0]; el.uvV = u[1]
                    }
                    "rotation" -> el.rot = readFloat3(jr, 0f, 0f, 0f)
                    "origin" -> el.pivot = readFloat3(jr, 0f, 0f, 0f)
                    "inflate" -> el.inflate = readFloatSafe(jr, 0f)
                    "mirror_uv" -> el.mirror = readBooleanSafe(jr, false)
                    "box_uv" -> hasBoxUv = readBooleanSafe(jr, true)
                    "visibility" -> el.visible = readBooleanSafe(jr, true)
                    "faces" -> {
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            el.faceUvs = parseBbFacesMap(jr)
                        } else jr.skipValue()
                    }
                    else -> jr.skipValue()
                }
            }
            jr.endObject()
            el.ox = fx; el.oy = fy; el.oz = fz
            el.sx = (tx - fx); el.sy = (ty - fy); el.sz = (tz - fz)
            if (hasBoxUv) {
                // Box-UV .bbmodel projects rely on uv_offset even when faces block exists
                el.faceUvs = null
            }
            if (el.visible && out.size < HARD_MAX_CUBES) {
                out += el
            }
        }
        jr.endArray()
    }

    private fun parseBbFacesMap(jr: JsonReader): MutableMap<ModelFaceDirection, ModelUvFace> {
        val map = LinkedHashMap<ModelFaceDirection, ModelUvFace>(6)
        jr.beginObject()
        while (jr.hasNext()) {
            val k = jr.nextName()
            val dir = ModelFaceDirection.entries.firstOrNull { it.jsonKey.equals(k, ignoreCase = true) }
            if (dir != null && jr.peek() == JsonToken.BEGIN_OBJECT) {
                var u0 = 0f; var v0 = 0f; var u1 = 4f; var v1 = 4f
                var rot = 0
                jr.beginObject()
                while (jr.hasNext()) {
                    when (jr.nextName()) {
                        "uv" -> {
                            if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                                jr.beginArray()
                                if (jr.hasNext()) u0 = readFloatSafe(jr, 0f)
                                if (jr.hasNext()) v0 = readFloatSafe(jr, 0f)
                                if (jr.hasNext()) u1 = readFloatSafe(jr, 4f)
                                if (jr.hasNext()) v1 = readFloatSafe(jr, 4f)
                                while (jr.hasNext()) jr.skipValue()
                                jr.endArray()
                            } else jr.skipValue()
                        }
                        "rotation" -> rot = readFloatSafe(jr, 0f).toInt()
                        else -> jr.skipValue()
                    }
                }
                jr.endObject()
                map[dir] = ModelUvFace(
                    uv = listOf(u0, v0),
                    uvSize = listOf(u1 - u0, v1 - v0),
                    rotation = rot
                )
            } else jr.skipValue()
        }
        jr.endObject()
        return map
    }

    private fun parseBbOutliner(
        jr: JsonReader,
        lineReader: LineCountingReader,
        parentBone: String?,
        bbBones: MutableList<BbBoneTemp>,
        uuidToBone: MutableMap<String, String>
    ) {
        jr.beginArray()
        while (jr.hasNext()) {
            when (jr.peek()) {
                JsonToken.STRING -> {
                    val elemUuid = jr.nextString()
                    if (parentBone != null) {
                        uuidToBone[elemUuid] = parentBone
                    }
                }
                JsonToken.BEGIN_OBJECT -> {
                    val line = lineReader.lineNumber
                    var boneName = "group_${bbBones.size}"
                    var ox = 0f; var oy = 0f; var oz = 0f
                    var rx = 0f; var ry = 0f; var rz = 0f
                    var mirror = false
                    var visible = true
                    var deferredChildToken = false

                    // Remember we may see "children" after "name"; if "children" comes before "name" in exotic files, collect local uuids
                    val localChildUuids = ArrayList<String>()
                    jr.beginObject()
                    while (jr.hasNext()) {
                        when (jr.nextName()) {
                            "name" -> boneName = readScalarString(jr)?.ifBlank { boneName } ?: boneName
                            "origin" -> {
                                val a = readFloat3(jr, 0f, 0f, 0f)
                                ox = a[0]; oy = a[1]; oz = a[2]
                            }
                            "rotation" -> {
                                val a = readFloat3(jr, 0f, 0f, 0f)
                                rx = a[0]; ry = a[1]; rz = a[2]
                            }
                            "mirror_uv" -> mirror = readBooleanSafe(jr, false)
                            "visibility" -> visible = readBooleanSafe(jr, true)
                            "children" -> {
                                deferredChildToken = true
                                if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                                    jr.beginArray()
                                    while (jr.hasNext()) {
                                        if (jr.peek() == JsonToken.STRING) {
                                            localChildUuids += jr.nextString()
                                        } else if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                                            // Nested bone object
                                            parseSingleNestedBbBone(jr, lineReader, boneName, bbBones, uuidToBone)
                                        } else jr.skipValue()
                                    }
                                    jr.endArray()
                                } else jr.skipValue()
                            }
                            else -> jr.skipValue()
                        }
                    }
                    jr.endObject()
                    bbBones += BbBoneTemp(
                        name = boneName,
                        parentName = parentBone,
                        px = ox, py = oy, pz = oz,
                        rx = rx, ry = ry, rz = rz,
                        mirror = mirror,
                        visible = visible,
                        line = line
                    )
                    for (uuid in localChildUuids) {
                        uuidToBone[uuid] = boneName
                    }
                    if (!deferredChildToken && localChildUuids.isEmpty()) {
                        // empty bone group
                    }
                }
                else -> jr.skipValue()
            }
        }
        jr.endArray()
    }

    private fun parseSingleNestedBbBone(
        jr: JsonReader,
        lineReader: LineCountingReader,
        parentBone: String,
        bbBones: MutableList<BbBoneTemp>,
        uuidToBone: MutableMap<String, String>
    ) {
        val line = lineReader.lineNumber
        var boneName = "group_${bbBones.size}"
        var ox = 0f; var oy = 0f; var oz = 0f
        var rx = 0f; var ry = 0f; var rz = 0f
        var mirror = false
        var visible = true
        val localChildUuids = ArrayList<String>()
        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "name" -> boneName = readScalarString(jr)?.ifBlank { boneName } ?: boneName
                "origin" -> {
                    val a = readFloat3(jr, 0f, 0f, 0f); ox = a[0]; oy = a[1]; oz = a[2]
                }
                "rotation" -> {
                    val a = readFloat3(jr, 0f, 0f, 0f); rx = a[0]; ry = a[1]; rz = a[2]
                }
                "mirror_uv" -> mirror = readBooleanSafe(jr, false)
                "visibility" -> visible = readBooleanSafe(jr, true)
                "children" -> {
                    if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                        jr.beginArray()
                        while (jr.hasNext()) {
                            when (jr.peek()) {
                                JsonToken.STRING -> localChildUuids += jr.nextString()
                                JsonToken.BEGIN_OBJECT -> parseSingleNestedBbBone(jr, lineReader, boneName, bbBones, uuidToBone)
                                else -> jr.skipValue()
                            }
                        }
                        jr.endArray()
                    } else jr.skipValue()
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()
        bbBones += BbBoneTemp(boneName, parentBone, ox, oy, oz, rx, ry, rz, mirror, visible, line)
        for (u in localChildUuids) uuidToBone[u] = boneName
    }

    private fun bakeBbModel(
        name: String,
        texW: Int,
        texH: Int,
        elements: List<BbElementTemp>,
        bones: List<BbBoneTemp>,
        uuidToBone: Map<String, String>,
        simplifiedView: Boolean,
        warnings: MutableSet<String>,
        startNs: Long
    ): GeoParseInternal {
        val effectiveBones = if (bones.isEmpty()) {
            listOf(BbBoneTemp("root", null, 0f, 0f, 0f, 0f, 0f, 0f, mirror = false, visible = true, line = 1))
        } else {
            bones
        }
        val builder = MeshBatchBuilder(elements.size.coerceAtLeast(16))
        val boneNameToIndex = HashMap<String, Int>(effectiveBones.size * 2)
        val byBone = HashMap<String, MutableList<BbElementTemp>>()

        for (b in effectiveBones) {
            val idx = builder.addBone(
                name = b.name, parentName = b.parentName,
                pivotX = b.px, pivotY = b.py, pivotZ = b.pz,
                rotX = b.rx, rotY = b.ry, rotZ = b.rz,
                bindRotX = 0f, bindRotY = 0f, bindRotZ = 0f,
                neverRender = !b.visible,
                cubeCount = 0, jsonLine = b.line,
                minX = 0f, minY = 0f, minZ = 0f,
                maxX = 0f, maxY = 0f, maxZ = 0f
            )
            boneNameToIndex[b.name] = idx
            byBone[b.name] = ArrayList()
        }
        val fallbackBone = effectiveBones.first().name
        for (el in elements) {
            val bName = uuidToBone[el.uuid]?.takeIf { boneNameToIndex.containsKey(it) } ?: fallbackBone
            byBone.getValue(bName) += el
        }

        val uiBones = ArrayList<ModelBone>(effectiveBones.size)
        var uiCubes = 0
        val stride = if (simplifiedView && elements.size > 4) 3 else 1
        for (b in effectiveBones) {
            val bIdx = boneNameToIndex.getValue(b.name)
            val list = byBone[b.name].orEmpty()
            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            val uiList = if (uiCubes < UI_CUBE_META_CAP) ArrayList<ModelCube>(minOf(list.size, 32)) else null
            for (i in list.indices) {
                val c = list[i]
                if (c.ox < minX) minX = c.ox; if (c.oy < minY) minY = c.oy; if (c.oz < minZ) minZ = c.oz
                if (c.ox + c.sx > maxX) maxX = c.ox + c.sx
                if (c.oy + c.sy > maxY) maxY = c.oy + c.sy
                if (c.oz + c.sz > maxZ) maxZ = c.oz + c.sz
                val keep = !simplifiedView || (i % stride == 0) || (c.sx * c.sy * c.sz >= 8f)
                if (keep) {
                    builder.emitCube(
                        boneIndex = bIdx,
                        texW = texW, texH = texH,
                        ox = c.ox, oy = c.oy, oz = c.oz,
                        sx = c.sx, sy = c.sy, sz = c.sz,
                        inflate = c.inflate,
                        mirror = c.mirror || b.mirror,
                        boxU = c.uvU, boxV = c.uvV,
                        faceUvs = c.faceUvs,
                        cubeRot = c.rot,
                        cubePivot = c.pivot
                    )
                }
                if (uiList != null && uiCubes < UI_CUBE_META_CAP) {
                    uiList += ModelCube(
                        id = c.name,
                        origin = listOf(c.ox, c.oy, c.oz),
                        size = listOf(c.sx, c.sy, c.sz),
                        uv = listOf(c.uvU, c.uvV),
                        rotation = c.rot?.toList(),
                        pivot = c.pivot?.toList(),
                        inflate = c.inflate,
                        mirror = c.mirror,
                        faceUvs = c.faceUvs
                    )
                    uiCubes++
                }
            }
            if (list.isNotEmpty()) {
                builder.updateBoneBoundsAndCount(bIdx, list.size, minX, minY, minZ, maxX, maxY, maxZ)
            }
            uiBones += ModelBone(
                name = b.name,
                parent = b.parentName,
                pivot = listOf(b.px, b.py, b.pz),
                rotation = listOf(b.rx, b.ry, b.rz),
                mirror = b.mirror,
                neverRender = !b.visible,
                cubes = uiList ?: emptyList(),
                jsonLine = b.line
            )
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val mesh = builder.build(
            identifier = name,
            formatVersion = "bbmodel",
            textureWidth = texW,
            textureHeight = texH,
            visibleBoundsWidth = 2f,
            visibleBoundsHeight = 2f,
            warnings = warnings.toList(),
            parseBakeMs = elapsedMs,
            isSimplified = simplifiedView
        )
        return GeoParseInternal(
            identifier = name,
            baked = mesh,
            uiGeo = ModelGeometry(name, "bbmodel", texW, texH, bones = uiBones),
            totalCubesInGeo = elements.size
        )
    }

    // ---- Streaming animation parser (numeric keyframes + catmullrom/bezier/step + pre/post + Molang) ----

    fun parseAnimationsString(rawJson: String, sourceFile: String = ""): List<ModelAnimation> {
        val cleaned = rawJson.trimStart('\uFEFF')
        if (cleaned.isBlank()) return emptyList()
        return parseAnimationsReader(StringReader(cleaned), sourceFile)
    }

    fun parseAnimationsFile(file: File, sourceFile: String = ""): List<ModelAnimation> {
        if (!file.exists()) return emptyList()
        return FileInputStream(file).use { fis ->
            val raw = BufferedReader(InputStreamReader(fis, Charsets.UTF_8), 32 * 1024).readText().trimStart('\uFEFF')
            if (raw.isBlank()) emptyList() else parseAnimationsReader(StringReader(raw), sourceFile)
        }
    }

    fun parseAnimationsReader(reader: Reader, sourceFile: String = ""): List<ModelAnimation> {
        val lineReader = LineCountingReader(reader)
        val jr = JsonReader(lineReader).apply { isLenient = true }
        val result = ArrayList<ModelAnimation>(8)
        return runCatching {
            if (jr.peek() != JsonToken.BEGIN_OBJECT) return emptyList()
            jr.beginObject()
            while (jr.hasNext()) {
                if (jr.nextName() == "animations" && jr.peek() == JsonToken.BEGIN_OBJECT) {
                    jr.beginObject()
                    while (jr.hasNext()) {
                        val animName = jr.nextName()
                        if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                            result += parseSingleAnimation(jr, animName, sourceFile)
                        } else jr.skipValue()
                    }
                    jr.endObject()
                } else {
                    jr.skipValue()
                }
            }
            jr.endObject()
            result
        }.getOrElse { emptyList() }.also {
            runCatching { jr.close() }
        }
    }

    private fun parseSingleAnimation(jr: JsonReader, animName: String, sourceFile: String): ModelAnimation {
        var loopMode = AnimationLoopMode.NONE
        var explicitLen = -1f
        var maxKeyframeTime = 0f
        var overridePrev = false
        var blendWeightExpr: String? = null
        var animTimeUpdateExpr: String? = null
        val bones = LinkedHashMap<String, BoneAnimationChannel>()
        val warnings = ArrayList<String>(4)

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "loop" -> {
                    val s = readScalarString(jr)?.trim()
                    loopMode = when {
                        s.equals("true", true) -> AnimationLoopMode.LOOP
                        s.equals("hold_on_last_frame", true) -> AnimationLoopMode.HOLD_ON_LAST_FRAME
                        s.equals("false", true) || s.isNullOrBlank() -> AnimationLoopMode.NONE
                        else -> {
                            warnings += "Unsupported loop mode '$s'; treating as Once."
                            AnimationLoopMode.NONE
                        }
                    }
                }
                "override_previous_animation" -> {
                    overridePrev = readBooleanSafe(jr, false)
                }
                "blend_weight" -> {
                    blendWeightExpr = readScalarString(jr)
                }
                "anim_time_update" -> {
                    animTimeUpdateExpr = readScalarString(jr)
                }
                "animation_length" -> explicitLen = readFloatSafe(jr, -1f)
                "bones" -> {
                    if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                        jr.beginObject()
                        while (jr.hasNext()) {
                            val boneName = jr.nextName()
                            if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                                val (ch, boneMaxT) = parseAnimationBoneChannel(jr, boneName, warnings)
                                maxKeyframeTime = max(maxKeyframeTime, boneMaxT)
                                bones[boneName] = ch
                            } else {
                                warnings += "Skipped non-object bone entry '$boneName'."
                                jr.skipValue()
                            }
                        }
                        jr.endObject()
                    } else jr.skipValue()
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()
        val length = when {
            explicitLen > 0f -> explicitLen
            maxKeyframeTime > 0f -> maxKeyframeTime
            else -> 2.0f
        }
        return ModelAnimation(
            name = animName,
            loop = loopMode == AnimationLoopMode.LOOP,
            lengthSeconds = length,
            bones = bones,
            sourceFile = sourceFile,
            loopMode = loopMode,
            overridePreviousAnimation = overridePrev,
            blendWeightExpr = blendWeightExpr,
            animTimeUpdateExpr = animTimeUpdateExpr,
            warnings = warnings.distinct()
        )
    }

    private fun parseAnimationBoneChannel(
        jr: JsonReader,
        boneName: String,
        warnings: MutableList<String>
    ): Pair<BoneAnimationChannel, Float> {
        var rotNum = emptyMap<Float, List<Float>>()
        var posNum = emptyMap<Float, List<Float>>()
        var scaleNum = emptyMap<Float, List<Float>>()
        var rotMol = emptyList<MolangKeyframe>()
        var posMol = emptyList<MolangKeyframe>()
        var scaleMol = emptyList<MolangKeyframe>()
        var maxT = 0f

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "rotation" -> {
                    val (numMap, molList, mt) = parseChannelValues(jr, defaultVal = 0f, boneName = boneName, channel = "rotation", warnings = warnings)
                    rotNum = numMap; rotMol = molList; maxT = max(maxT, mt)
                }
                "position" -> {
                    val (numMap, molList, mt) = parseChannelValues(jr, defaultVal = 0f, boneName = boneName, channel = "position", warnings = warnings)
                    posNum = numMap; posMol = molList; maxT = max(maxT, mt)
                }
                "scale" -> {
                    val (numMap, molList, mt) = parseChannelValues(jr, defaultVal = 1f, boneName = boneName, channel = "scale", warnings = warnings)
                    scaleNum = numMap; scaleMol = molList; maxT = max(maxT, mt)
                }
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        return BoneAnimationChannel(
            rotationKeyframes = rotNum,
            positionKeyframes = posNum,
            scaleKeyframes = scaleNum,
            molangRotation = rotMol,
            molangPosition = posMol,
            molangScale = scaleMol
        ) to maxT
    }

    private fun parseChannelValues(
        jr: JsonReader,
        defaultVal: Float,
        boneName: String,
        channel: String,
        warnings: MutableList<String>
    ): Triple<Map<Float, List<Float>>, List<MolangKeyframe>, Float> {
        val numMap = LinkedHashMap<Float, List<Float>>()
        val molList = ArrayList<MolangKeyframe>(8)
        var maxT = 0f

        fun pushScalarKeyframe(timeSec: Float, rawScalar: String, lerpMode: String) {
            val f = rawScalar.toFloatOrNull()
            if (f != null) {
                val kx = if (channel == "scale") f else f
                numMap[timeSec] = listOf(kx, kx, kx)
                molList += MolangKeyframe(timeSec, constX = kx, constY = kx, constZ = kx, lerpMode = lerpMode)
            } else {
                molList += MolangKeyframe(timeSec, xExpr = rawScalar, yExpr = rawScalar, zExpr = rawScalar, lerpMode = lerpMode)
            }
        }

        when (jr.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                val kf = readMolangTriple(jr, 0f, "linear", defaultVal)
                molList += kf
                if (kf.xExpr == null && kf.yExpr == null && kf.zExpr == null) {
                    numMap[0f] = listOf(kf.constX, kf.constY, kf.constZ)
                }
            }
            JsonToken.NUMBER, JsonToken.STRING -> {
                val scalar = readScalarString(jr) ?: defaultVal.toString()
                pushScalarKeyframe(0f, scalar, "linear")
            }
            JsonToken.BEGIN_OBJECT -> {
                jr.beginObject()
                while (jr.hasNext()) {
                    val timeKey = jr.nextName()
                    val t = timeKey.toFloatOrNull()
                    if (t == null) {
                        warnings += "Bone '$boneName'.$channel has non-numeric keyframe key '$timeKey'."
                        jr.skipValue(); continue
                    }
                    maxT = max(maxT, t)
                    when (jr.peek()) {
                        JsonToken.BEGIN_ARRAY -> {
                            val kf = readMolangTriple(jr, t, "linear", defaultVal)
                            molList += kf
                            if (kf.xExpr == null && kf.yExpr == null && kf.zExpr == null) {
                                numMap[t] = listOf(kf.constX, kf.constY, kf.constZ)
                            }
                        }
                        JsonToken.NUMBER, JsonToken.STRING -> {
                            val scalar = readScalarString(jr) ?: defaultVal.toString()
                            pushScalarKeyframe(t, scalar, "linear")
                        }
                        JsonToken.BEGIN_OBJECT -> {
                            var lerpMode = "linear"
                            var postKf: MolangKeyframe? = null
                            var preKf: MolangKeyframe? = null
                            jr.beginObject()
                            while (jr.hasNext()) {
                                when (jr.nextName()) {
                                    "post", "vector" -> {
                                        postKf = readPreOrPostValue(jr, t, lerpMode, defaultVal)
                                    }
                                    "pre" -> {
                                        preKf = readPreOrPostValue(jr, t, lerpMode, defaultVal)
                                    }
                                    "lerp_mode" -> lerpMode = (readScalarString(jr) ?: "linear").lowercase()
                                    else -> jr.skipValue()
                                }
                            }
                            jr.endObject()
                            val chosen = postKf ?: preKf
                            if (chosen != null) {
                                val updated = chosen.copy(
                                    lerpMode = lerpMode,
                                    hasPre = preKf != null,
                                    preXExpr = preKf?.xExpr,
                                    preYExpr = preKf?.yExpr,
                                    preZExpr = preKf?.zExpr,
                                    preConstX = preKf?.constX ?: chosen.constX,
                                    preConstY = preKf?.constY ?: chosen.constY,
                                    preConstZ = preKf?.constZ ?: chosen.constZ
                                )
                                molList += updated
                                if (updated.xExpr == null && updated.yExpr == null && updated.zExpr == null && !updated.hasPre) {
                                    numMap[t] = listOf(updated.constX, updated.constY, updated.constZ)
                                }
                            } else {
                                warnings += "Bone '$boneName'.$channel @ ${t}s has empty keyframe object."
                            }
                        }
                        else -> {
                            warnings += "Bone '$boneName'.$channel @ ${t}s has unexpected token."
                            jr.skipValue()
                        }
                    }
                }
                jr.endObject()
            }
            else -> {
                warnings += "Bone '$boneName'.$channel has unsupported value shape."
                jr.skipValue()
            }
        }
        molList.sortBy { it.timeSec }
        return Triple(numMap, molList, maxT)
    }

    private fun readPreOrPostValue(
        jr: JsonReader,
        timeSec: Float,
        lerpMode: String,
        defaultVal: Float
    ): MolangKeyframe = when (jr.peek()) {
        JsonToken.BEGIN_ARRAY -> readMolangTriple(jr, timeSec, lerpMode, defaultVal)
        else -> {
            val s = readScalarString(jr) ?: defaultVal.toString()
            val f = s.toFloatOrNull()
            if (f != null) MolangKeyframe(timeSec, constX = f, constY = f, constZ = f, lerpMode = lerpMode)
            else MolangKeyframe(timeSec, xExpr = s, yExpr = s, zExpr = s, lerpMode = lerpMode)
        }
    }

    private fun readMolangTriple(
        jr: JsonReader,
        timeSec: Float,
        lerpMode: String,
        defaultVal: Float
    ): MolangKeyframe {
        val exprs = arrayOfNulls<String>(3)
        val consts = floatArrayOf(defaultVal, defaultVal, defaultVal)
        jr.beginArray()
        var idx = 0
        while (jr.hasNext()) {
            if (idx < 3) {
                val raw = readScalarString(jr)
                val f = raw?.toFloatOrNull()
                if (f != null) {
                    consts[idx] = f
                } else if (!raw.isNullOrBlank()) {
                    exprs[idx] = raw
                }
            } else {
                jr.skipValue()
            }
            idx++
        }
        jr.endArray()
        return MolangKeyframe(
            timeSec = timeSec,
            xExpr = exprs[0],
            yExpr = exprs[1],
            zExpr = exprs[2],
            constX = consts[0],
            constY = consts[1],
            constZ = consts[2],
            lerpMode = lerpMode
        )
    }

    // ---- JsonReader primitive utilities ----

    private fun readFloatSafe(jr: JsonReader, fallback: Float): Float = when (jr.peek()) {
        JsonToken.NUMBER -> runCatching { jr.nextDouble().toFloat() }.getOrElse { fallback }
        JsonToken.STRING -> jr.nextString().toFloatOrNull() ?: fallback
        JsonToken.BOOLEAN -> if (jr.nextBoolean()) 1f else 0f
        else -> {
            jr.skipValue(); fallback
        }
    }

    private fun readBooleanSafe(jr: JsonReader, fallback: Boolean): Boolean = when (jr.peek()) {
        JsonToken.BOOLEAN -> jr.nextBoolean()
        JsonToken.STRING -> jr.nextString().equals("true", ignoreCase = true)
        JsonToken.NUMBER -> jr.nextDouble() != 0.0
        else -> {
            jr.skipValue(); fallback
        }
    }

    private fun readScalarString(jr: JsonReader): String? = when (jr.peek()) {
        JsonToken.STRING -> jr.nextString()
        JsonToken.NUMBER -> jr.nextString()
        JsonToken.BOOLEAN -> jr.nextBoolean().toString()
        JsonToken.NULL -> {
            jr.nextNull(); null
        }
        else -> {
            jr.skipValue(); null
        }
    }

    private fun readFloat2(jr: JsonReader, d0: Float, d1: Float): FloatArray {
        val out = floatArrayOf(d0, d1)
        if (jr.peek() != JsonToken.BEGIN_ARRAY) {
            jr.skipValue()
            return out
        }
        jr.beginArray()
        var i = 0
        while (jr.hasNext()) {
            if (i < 2) out[i] = readFloatSafe(jr, out[i]) else jr.skipValue()
            i++
        }
        jr.endArray()
        return out
    }

    private fun readFloat3(jr: JsonReader, d0: Float, d1: Float, d2: Float): FloatArray {
        val out = floatArrayOf(d0, d1, d2)
        if (jr.peek() != JsonToken.BEGIN_ARRAY) {
            jr.skipValue()
            return out
        }
        jr.beginArray()
        var i = 0
        while (jr.hasNext()) {
            if (i < 3) out[i] = readFloatSafe(jr, out[i]) else jr.skipValue()
            i++
        }
        jr.endArray()
        return out
    }
}
