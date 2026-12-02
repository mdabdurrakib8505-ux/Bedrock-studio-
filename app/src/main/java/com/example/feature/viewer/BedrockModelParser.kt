package com.example.feature.viewer

import com.example.core.model.BoneAnimationChannel
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelBone
import com.example.core.model.ModelCube
import com.example.core.model.ModelGeometry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

data class ModelParseResult(
    val geometry: ModelGeometry? = null,
    val errorMessage: String? = null,
    val errorLine: Int = 1
)

@Singleton
class BedrockModelParser @Inject constructor(
    private val json: Json
) {
    private val prettyJson = Json { prettyPrint = true }

    fun parseGeometry(rawJson: String): ModelParseResult {
        if (rawJson.isBlank()) {
            return ModelParseResult(errorMessage = "Model JSON is empty.", errorLine = 1)
        }
        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val formatVersion = root["format_version"]?.jsonPrimitive?.content ?: "1.12.0"

            // Support .bbmodel
            if (root.containsKey("elements")) {
                val res = root["resolution"]?.jsonObject
                val tw = res?.get("width")?.jsonPrimitive?.intOrNull ?: 64
                val th = res?.get("height")?.jsonPrimitive?.intOrNull ?: 64
                val cubes = root["elements"]?.jsonArray?.mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val from = o["from"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f, 0f)
                    val to = o["to"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(4f, 4f, 4f)
                    val size = listOf(
                        (to.getOrElse(0) { 0f } - from.getOrElse(0) { 0f }),
                        (to.getOrElse(1) { 0f } - from.getOrElse(1) { 0f }),
                        (to.getOrElse(2) { 0f } - from.getOrElse(2) { 0f })
                    )
                    val uv = o["uv_offset"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f)
                    ModelCube("cube_$idx", from, size, uv)
                } ?: emptyList()

                return ModelParseResult(
                    geometry = ModelGeometry(
                        identifier = root["name"]?.jsonPrimitive?.content ?: "bbmodel",
                        formatVersion = "bbmodel",
                        textureWidth = tw,
                        textureHeight = th,
                        bones = listOf(ModelBone(name = "root", cubes = cubes, jsonLine = 1))
                    )
                )
            }

            val geoObj: JsonObject
            val identifier: String
            val tw: Int
            val th: Int
            val bw: Float
            val bh: Float

            if (root.containsKey("minecraft:geometry")) {
                val arr = root["minecraft:geometry"]?.jsonArray
                    ?: return ModelParseResult(errorMessage = "minecraft:geometry must be an array.", errorLine = findLine(rawJson, "minecraft:geometry"))
                geoObj = arr.firstOrNull()?.jsonObject
                    ?: return ModelParseResult(errorMessage = "minecraft:geometry array is empty.", errorLine = findLine(rawJson, "minecraft:geometry"))
                val desc = geoObj["description"]?.jsonObject
                identifier = desc?.get("identifier")?.jsonPrimitive?.content ?: "geometry.unknown"
                tw = desc?.get("texture_width")?.jsonPrimitive?.intOrNull ?: 64
                th = desc?.get("texture_height")?.jsonPrimitive?.intOrNull ?: 64
                bw = desc?.get("visible_bounds_width")?.jsonPrimitive?.floatOrNull ?: 2f
                bh = desc?.get("visible_bounds_height")?.jsonPrimitive?.floatOrNull ?: 2f
            } else {
                val legacyKey = root.keys.firstOrNull { it.startsWith("geometry.") }
                    ?: return ModelParseResult(errorMessage = "Missing 'minecraft:geometry' or 'geometry.*' root key.", errorLine = 1)
                geoObj = root[legacyKey]?.jsonObject
                    ?: return ModelParseResult(errorMessage = "Invalid geometry block.", errorLine = 1)
                identifier = legacyKey
                tw = geoObj["texturewidth"]?.jsonPrimitive?.intOrNull ?: 64
                th = geoObj["textureheight"]?.jsonPrimitive?.intOrNull ?: 64
                bw = geoObj["visible_bounds_width"]?.jsonPrimitive?.floatOrNull ?: 2f
                bh = geoObj["visible_bounds_height"]?.jsonPrimitive?.floatOrNull ?: 2f
            }

            val bones = geoObj["bones"]?.jsonArray?.mapIndexed { bIdx, bEl ->
                val bObj = bEl.jsonObject
                val boneName = bObj["name"]?.jsonPrimitive?.content ?: "bone_$bIdx"
                val parent = bObj["parent"]?.jsonPrimitive?.content
                val pivot = bObj["pivot"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f, 0f)
                val rotation = bObj["rotation"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f, 0f)
                val cubes = bObj["cubes"]?.jsonArray?.mapIndexed { cIdx, cEl ->
                    val cObj = cEl.jsonObject
                    val origin = cObj["origin"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f, 0f)
                    val size = cObj["size"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(1f, 1f, 1f)
                    val uv = (cObj["uv"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: listOf(0f, 0f)
                    val cRot = cObj["rotation"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }
                    val cPiv = cObj["pivot"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }
                    val inflate = cObj["inflate"]?.jsonPrimitive?.floatOrNull ?: 0f
                    ModelCube(
                        id = "${boneName}_$cIdx",
                        origin = origin,
                        size = size,
                        uv = uv,
                        rotation = cRot,
                        pivot = cPiv,
                        inflate = inflate
                    )
                } ?: emptyList()

                ModelBone(
                    name = boneName,
                    parent = parent,
                    pivot = pivot,
                    rotation = rotation,
                    cubes = cubes,
                    jsonLine = findLine(rawJson, "\"$boneName\"")
                )
            } ?: emptyList()

            ModelParseResult(
                geometry = ModelGeometry(
                    identifier = identifier,
                    formatVersion = formatVersion,
                    textureWidth = tw,
                    textureHeight = th,
                    visibleBoundsWidth = bw,
                    visibleBoundsHeight = bh,
                    bones = bones
                )
            )
        } catch (t: Throwable) {
            val lineMatch = Regex("line\\s+(\\d+)", RegexOption.IGNORE_CASE).find(t.message ?: "")
            ModelParseResult(
                errorMessage = t.message?.lineSequence()?.firstOrNull() ?: "Failed to parse geometry JSON",
                errorLine = lineMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
            )
        }
    }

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

    fun parseAnimations(rawJson: String): List<ModelAnimation> {
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val animsObj = root["animations"]?.jsonObject ?: return emptyList()
            animsObj.map { (name, el) ->
                val ao = el.jsonObject
                val loop = ao["loop"]?.jsonPrimitive?.content == "true"
                val length = ao["animation_length"]?.jsonPrimitive?.floatOrNull ?: 2.0f
                val bonesMap = ao["bones"]?.jsonObject?.mapValues { (_, bEl) ->
                    val bo = bEl.jsonObject
                    BoneAnimationChannel(
                        rotationKeyframes = parseKeyframes(bo["rotation"]),
                        positionKeyframes = parseKeyframes(bo["position"]),
                        scaleKeyframes = parseKeyframes(bo["scale"])
                    )
                } ?: emptyMap()
                ModelAnimation(name, loop, length, bonesMap)
            }
        }.getOrElse { emptyList() }
    }

    private fun parseKeyframes(element: kotlinx.serialization.json.JsonElement?): Map<Float, List<Float>> {
        if (element == null) return emptyMap()
        if (element is JsonArray) {
            val vec = element.mapNotNull { it.jsonPrimitive.floatOrNull }
            return if (vec.size >= 3) mapOf(0f to vec.take(3)) else emptyMap()
        }
        if (element is JsonObject) {
            return element.mapNotNull { (k, v) ->
                val t = k.toFloatOrNull() ?: return@mapNotNull null
                val vec = (v as? JsonArray)?.mapNotNull { it.jsonPrimitive.floatOrNull }
                    ?: (v as? JsonObject)?.get("post")?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }
                    ?: return@mapNotNull null
                if (vec.size >= 3) t to vec.take(3) else null
            }.toMap()
        }
        return emptyMap()
    }

    private fun findLine(text: String, token: String): Int {
        text.lines().forEachIndexed { idx, line ->
            if (line.contains(token)) return idx + 1
        }
        return 1
    }
}
