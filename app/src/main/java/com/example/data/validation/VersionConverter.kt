package com.example.data.validation

import com.example.core.model.AddonProject
import com.example.core.model.MinecraftTargetVersion
import com.example.data.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VersionConverter @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val json: Json
) {
    private val prettyJson = Json { prettyPrint = true }

    suspend fun migrateProjectToVersion(
        project: AddonProject,
        target: MinecraftTargetVersion
    ): List<String> = withContext(Dispatchers.IO) {
        val updatedFiles = mutableListOf<String>()
        val root = File(project.rootPath)
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                runCatching {
                    val obj = json.parseToJsonElement(file.readText()).jsonObject
                    var changed = false
                    val mutable = obj.toMutableMap()

                    if (file.name == "manifest.json") {
                        obj["header"]?.jsonObject?.let { header ->
                            val newHeader = header.toMutableMap()
                            newHeader["min_engine_version"] = JsonArray(target.minEngineVersion.map { JsonPrimitive(it) })
                            mutable["header"] = JsonObject(newHeader)
                            changed = true
                        }
                    } else if (obj["format_version"] is JsonPrimitive && obj["format_version"]?.toString()?.contains(".") == true) {
                        if (!rel.contains("/models/") && !rel.contains("/entity/") && !rel.contains("/render_controllers/")) {
                            mutable["format_version"] = JsonPrimitive(target.formatVersion)
                            changed = true
                        }
                    }

                    // Migrate deprecated item icon string -> textures object on 1.21+
                    if (target.minEngineVersion[1] >= 21) {
                        obj["minecraft:item"]?.jsonObject?.let { item ->
                            val comps = item["components"]?.jsonObject
                            val icon = comps?.get("minecraft:icon")
                            if (icon is JsonPrimitive && icon.isString) {
                                val newComps = comps.toMutableMap()
                                newComps["minecraft:icon"] = JsonObject(
                                    mapOf("textures" to JsonObject(mapOf("default" to icon)))
                                )
                                val newItem = item.toMutableMap()
                                newItem["components"] = JsonObject(newComps)
                                mutable["minecraft:item"] = JsonObject(newItem)
                                changed = true
                            }
                        }
                    }

                    if (changed) {
                        file.writeText(prettyJson.encodeToString(JsonObject.serializer(), JsonObject(mutable)))
                        updatedFiles += rel
                    }
                }
            }

        workspaceManager.updateProjectTargetVersion(project.id, target)
        updatedFiles
    }
}
