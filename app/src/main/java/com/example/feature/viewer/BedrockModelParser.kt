package com.example.feature.viewer

import com.example.core.model.ModelAnimation
import com.example.core.model.ModelGeometry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ModelParseResult(
    val geometry: ModelGeometry? = null,
    val mesh: BakedModelMesh? = null,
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

@Singleton
class BedrockModelParser @Inject constructor(
    private val json: Json
) {
    private val prettyJson = Json { prettyPrint = true }

    fun parseGeometry(
        rawJson: String,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false
    ): ModelParseResult = StreamingModelLoader.parseModelString(
        rawJson = rawJson,
        targetGeometryId = targetGeometryId,
        simplifiedView = simplifiedView
    ).toModelParseResult()

    fun parseGeometryFile(
        file: File,
        targetGeometryId: String? = null,
        simplifiedView: Boolean = false
    ): ModelParseResult = StreamingModelLoader.parseModelFile(
        file = file,
        targetGeometryId = targetGeometryId,
        simplifiedView = simplifiedView
    ).toModelParseResult()

    fun updateCubeAndBoneInJson(
        rawJson: String,
        boneIndex: Int,
        cubeIndex: Int,
        newPivot: List<Float>,
        newOrigin: List<Float>,
        newSize: List<Float>
    ): Result<String> = runCatching {
        val root = json.parseToJsonElement(rawJson).jsonObject.toMutableMap()
        val geoArr = root["minecraft:geometry"]?.jsonArray?.toMutableList()
            ?: throw IllegalStateException("Only minecraft:geometry 1.12+ format supports inline writeback")
        val geo0 = geoArr.first().jsonObject.toMutableMap()
        val bones = geo0["bones"]?.jsonArray?.toMutableList() ?: throw IllegalStateException("No bones")
        val bone = bones[boneIndex].jsonObject.toMutableMap()
        bone["pivot"] = JsonArray(newPivot.map { JsonPrimitive(it) })

        val cubes = bone["cubes"]?.jsonArray?.toMutableList()
        if (cubes != null && cubeIndex in cubes.indices) {
            val cube = cubes[cubeIndex].jsonObject.toMutableMap()
            cube["origin"] = JsonArray(newOrigin.map { JsonPrimitive(it) })
            cube["size"] = JsonArray(newSize.map { JsonPrimitive(it) })
            cubes[cubeIndex] = JsonObject(cube)
            bone["cubes"] = JsonArray(cubes)
        }
        bones[boneIndex] = JsonObject(bone)
        geo0["bones"] = JsonArray(bones)
        geoArr[0] = JsonObject(geo0)
        root["minecraft:geometry"] = JsonArray(geoArr)
        prettyJson.encodeToString(JsonObject.serializer(), JsonObject(root)) + "\n"
    }

    fun parseAnimations(rawJson: String, sourceFile: String = ""): List<ModelAnimation> =
        StreamingModelLoader.parseAnimationsString(rawJson, sourceFile)

    fun parseAnimationsFile(file: File, sourceFile: String = ""): List<ModelAnimation> =
        StreamingModelLoader.parseAnimationsFile(file, sourceFile)

    private fun StreamingModelResult.toModelParseResult() = ModelParseResult(
        geometry = geometry,
        mesh = mesh,
        availableGeometries = availableGeometries,
        selectedGeometryId = selectedGeometryId,
        totalCubesInSource = totalCubesInSource,
        totalPolysInSource = totalPolysInSource,
        locatorsCount = locatorsCount,
        recommendSimplified = recommendSimplified,
        warnings = warnings,
        diagnosticsNote = diagnosticsNote,
        errorMessage = errorMessage,
        errorLine = errorLine
    )
}
