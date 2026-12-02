package com.example.data.workspace

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ProjectTemplate
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

object ProjectTemplates {

    fun generateDefaultPackIconPng(accentColor: Int = 0xFF2EE59D.toInt()): ByteArray {
        val size = 64
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF0E191F.toInt())

        val borderPaint = Paint().apply {
            color = accentColor
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRect(4f, 4f, size - 4f, size - 4f, borderPaint)

        val fillPaint = Paint().apply {
            color = accentColor
            style = Paint.Style.FILL
        }
        canvas.drawRect(18f, 18f, 46f, 46f, fillPaint)

        val innerPaint = Paint().apply {
            color = 0xFF0E191F.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawRect(26f, 26f, 38f, 38f, innerPaint)

        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    fun generateEntityTexturePng(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(34, 48, 60))
        val paint = Paint().apply { color = Color.rgb(46, 229, 157) }
        canvas.drawRect(0f, 0f, 32f, 16f, paint)
        paint.color = Color.rgb(56, 189, 248)
        canvas.drawRect(4f, 6f, 10f, 10f, paint)
        canvas.drawRect(20f, 6f, 26f, 10f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    fun generateItemTexturePng(): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)
        val paint = Paint().apply { color = Color.rgb(46, 229, 157) }
        canvas.drawRect(5f, 4f, 11f, 14f, paint)
        paint.color = Color.rgb(56, 189, 248)
        canvas.drawRect(6f, 2f, 10f, 5f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    fun buildBpManifestJson(
        name: String,
        description: String,
        rpHeaderUuid: String,
        mcVersion: MinecraftTargetVersion,
        includeScriptApi: Boolean,
        version: List<Int> = listOf(1, 0, 0)
    ): String {
        val headerUuid = UUID.randomUUID().toString()
        val dataUuid = UUID.randomUUID().toString()
        val scriptUuid = UUID.randomUUID().toString()
        val minEng = mcVersion.minEngineVersion.joinToString(", ")
        val ver = version.joinToString(", ")

        val modulesBlock = if (includeScriptApi) {
            """    { "type": "data", "uuid": "$dataUuid", "version": [$ver] },
    {
      "type": "script",
      "language": "javascript",
      "uuid": "$scriptUuid",
      "version": [$ver],
      "entry": "scripts/main.js"
    }"""
        } else {
            """    { "type": "data", "uuid": "$dataUuid", "version": [$ver] }"""
        }

        val depsBlock = if (includeScriptApi) {
            """    { "uuid": "$rpHeaderUuid", "version": [$ver] },
    { "module_name": "@minecraft/server", "version": "${mcVersion.scriptServerVersion}" }"""
        } else {
            """    { "uuid": "$rpHeaderUuid", "version": [$ver] }"""
        }

        return """{
  "format_version": 2,
  "header": {
    "name": "${escapeJson(name)} BP",
    "description": "${escapeJson(description)}",
    "uuid": "$headerUuid",
    "version": [$ver],
    "min_engine_version": [$minEng]
  },
  "modules": [
$modulesBlock
  ],
  "dependencies": [
$depsBlock
  ]
}
"""
    }

    fun buildRpManifestJson(
        name: String,
        description: String,
        rpHeaderUuid: String,
        mcVersion: MinecraftTargetVersion,
        version: List<Int> = listOf(1, 0, 0)
    ): String {
        val resUuid = UUID.randomUUID().toString()
        val minEng = mcVersion.minEngineVersion.joinToString(", ")
        val ver = version.joinToString(", ")
        return """{
  "format_version": 2,
  "header": {
    "name": "${escapeJson(name)} RP",
    "description": "${escapeJson(description)}",
    "uuid": "$rpHeaderUuid",
    "version": [$ver],
    "min_engine_version": [$minEng]
  },
  "modules": [
    { "type": "resources", "uuid": "$resUuid", "version": [$ver] }
  ]
}
"""
    }

    fun populateTemplate(
        bpDir: File,
        rpDir: File,
        projectName: String,
        description: String,
        template: ProjectTemplate,
        mcVersion: MinecraftTargetVersion
    ) {
        bpDir.mkdirs()
        rpDir.mkdirs()
        val rpHeaderUuid = UUID.randomUUID().toString()

        File(bpDir, "manifest.json").writeText(
            buildBpManifestJson(projectName, description, rpHeaderUuid, mcVersion, template.includesScriptApi)
        )
        File(rpDir, "manifest.json").writeText(
            buildRpManifestJson(projectName, description, rpHeaderUuid, mcVersion)
        )

        val iconBytes = generateDefaultPackIconPng()
        File(bpDir, "pack_icon.png").writeBytes(iconBytes)
        File(rpDir, "pack_icon.png").writeBytes(iconBytes)

        val textsDir = File(rpDir, "texts").apply { mkdirs() }
        File(textsDir, "languages.json").writeText("""["en_US"]\n""")

        when (template) {
            ProjectTemplate.BLANK -> {
                File(textsDir, "en_US.lang").writeText("pack.name=$projectName\npack.description=$description\n")
            }

            ProjectTemplate.CUSTOM_ENTITY -> {
                File(bpDir, "entities").mkdirs()
                File(bpDir, "entities/titan.json").writeText(sampleEntityBpJson(mcVersion.formatVersion))

                File(rpDir, "entity").mkdirs()
                File(rpDir, "entity/titan.entity.json").writeText(sampleEntityRpJson())

                File(rpDir, "models/entity").mkdirs()
                File(rpDir, "models/entity/titan.geo.json").writeText(sampleEntityGeoJson())

                File(rpDir, "render_controllers").mkdirs()
                File(rpDir, "render_controllers/titan.render_controllers.json").writeText(sampleRenderControllerJson())

                File(rpDir, "textures/entity").mkdirs()
                File(rpDir, "textures/entity/titan.png").writeBytes(generateEntityTexturePng())

                File(textsDir, "en_US.lang").writeText(
                    "pack.name=$projectName\n" +
                        "pack.description=$description\n" +
                        "entity.studio:titan.name=Titan Guardian\n" +
                        "item.spawn_egg.entity.studio:titan.name=Spawn Titan Guardian\n"
                )
            }

            ProjectTemplate.CUSTOM_ITEM -> {
                File(bpDir, "items").mkdirs()
                File(bpDir, "items/energy_serum.json").writeText(sampleItemJson(mcVersion.formatVersion))

                File(rpDir, "textures/items").mkdirs()
                File(rpDir, "textures/items/energy_serum.png").writeBytes(generateItemTexturePng())
                File(rpDir, "textures/item_texture.json").writeText(
                    """{
  "resource_pack_name": "$projectName RP",
  "texture_name": "atlas.items",
  "texture_data": {
    "studio_energy_serum": {
      "textures": "textures/items/energy_serum"
    }
  }
}
"""
                )
                File(textsDir, "en_US.lang").writeText(
                    "pack.name=$projectName\n" +
                        "pack.description=$description\n" +
                        "item.studio:energy_serum=Energy Serum\n"
                )
            }

            ProjectTemplate.CUSTOM_BLOCK -> {
                File(bpDir, "blocks").mkdirs()
                File(bpDir, "blocks/emerald_core.json").writeText(sampleBlockJson(mcVersion.formatVersion))

                File(rpDir, "textures/blocks").mkdirs()
                File(rpDir, "textures/blocks/emerald_core.png").writeBytes(generateDefaultPackIconPng(0xFF38BDF8.toInt()))
                File(rpDir, "textures/terrain_texture.json").writeText(
                    """{
  "resource_pack_name": "$projectName RP",
  "texture_name": "atlas.terrain",
  "padding": 8,
  "num_mip_levels": 4,
  "texture_data": {
    "studio_emerald_core": {
      "textures": "textures/blocks/emerald_core"
    }
  }
}
"""
                )
                File(rpDir, "blocks.json").writeText(
                    """{
  "format_version": "1.21.0",
  "studio:emerald_core": {
    "textures": "studio_emerald_core",
    "sound": "stone"
  }
}
"""
                )
                File(textsDir, "en_US.lang").writeText(
                    "pack.name=$projectName\n" +
                        "pack.description=$description\n" +
                        "tile.studio:emerald_core.name=Emerald Core\n"
                )
            }

            ProjectTemplate.SCRIPT_API -> {
                File(bpDir, "scripts").mkdirs()
                File(bpDir, "scripts/main.js").writeText(sampleScriptMainJs())
                File(bpDir, "items").mkdirs()
                File(bpDir, "items/serum.json").writeText(
                    """{
  "format_version": "${mcVersion.formatVersion}",
  "minecraft:item": {
    "description": {
      "identifier": "studio:serum",
      "menu_category": { "category": "items" }
    },
    "components": {
      "minecraft:max_stack_size": 16,
      "minecraft:icon": { "textures": { "default": "studio_serum" } }
    }
  }
}
"""
                )
                File(rpDir, "textures/items").mkdirs()
                File(rpDir, "textures/items/serum.png").writeBytes(generateItemTexturePng())
                File(rpDir, "textures/item_texture.json").writeText(
                    """{
  "resource_pack_name": "$projectName RP",
  "texture_name": "atlas.items",
  "texture_data": {
    "studio_serum": { "textures": "textures/items/serum" }
  }
}
"""
                )
                File(textsDir, "en_US.lang").writeText(
                    "pack.name=$projectName\n" +
                        "pack.description=$description\n" +
                        "item.studio:serum=Power Serum\n"
                )
            }
        }
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    fun sampleEntityBpJson(formatVersion: String = "1.21.0") = """{
  "format_version": "$formatVersion",
  "minecraft:entity": {
    "description": {
      "identifier": "studio:titan",
      "is_spawnable": true,
      "is_summonable": true
    },
    "components": {
      "minecraft:type_family": { "family": ["titan", "mob"] },
      "minecraft:health": { "value": 200, "max": 200 },
      "minecraft:collision_box": { "width": 2.0, "height": 4.0 },
      "minecraft:movement": { "value": 0.25 },
      "minecraft:navigation.walk": { "can_path_over_water": false },
      "minecraft:movement.basic": {},
      "minecraft:jump.static": {},
      "minecraft:behavior.random_stroll": { "priority": 6 },
      "minecraft:behavior.look_at_player": { "priority": 7 }
    }
  }
}
"""

    fun sampleEntityRpJson() = """{
  "format_version": "1.10.0",
  "minecraft:client_entity": {
    "description": {
      "identifier": "studio:titan",
      "materials": { "default": "entity_alphatest" },
      "textures": { "default": "textures/entity/titan" },
      "geometry": { "default": "geometry.studio.titan" },
      "render_controllers": ["controller.render.studio.titan"],
      "spawn_egg": {
        "base_color": "#0E191F",
        "overlay_color": "#2EE59D"
      }
    }
  }
}
"""

    fun sampleEntityGeoJson() = """{
  "format_version": "1.12.0",
  "minecraft:geometry": [
    {
      "description": {
        "identifier": "geometry.studio.titan",
        "texture_width": 64,
        "texture_height": 64,
        "visible_bounds_width": 3,
        "visible_bounds_height": 4,
        "visible_bounds_offset": [0, 2, 0]
      },
      "bones": [
        {
          "name": "body",
          "pivot": [0, 14, 0],
          "cubes": [
            { "origin": [-6, 14, -4], "size": [12, 16, 8], "uv": [0, 16] }
          ]
        },
        {
          "name": "head",
          "parent": "body",
          "pivot": [0, 30, 0],
          "cubes": [
            { "origin": [-4, 30, -4], "size": [8, 8, 8], "uv": [0, 0] }
          ]
        },
        {
          "name": "leftArm",
          "parent": "body",
          "pivot": [7, 28, 0],
          "cubes": [
            { "origin": [6, 14, -2], "size": [4, 16, 4], "uv": [40, 16] }
          ]
        },
        {
          "name": "rightArm",
          "parent": "body",
          "pivot": [-7, 28, 0],
          "cubes": [
            { "origin": [-10, 14, -2], "size": [4, 16, 4], "uv": [40, 16] }
          ]
        },
        {
          "name": "leftLeg",
          "pivot": [3, 14, 0],
          "cubes": [
            { "origin": [1, 0, -2], "size": [4, 14, 4], "uv": [0, 40] }
          ]
        },
        {
          "name": "rightLeg",
          "pivot": [-3, 14, 0],
          "cubes": [
            { "origin": [-5, 0, -2], "size": [4, 14, 4], "uv": [0, 40] }
          ]
        }
      ]
    }
  ]
}
"""

    fun sampleRenderControllerJson() = """{
  "format_version": "1.8.0",
  "render_controllers": {
    "controller.render.studio.titan": {
      "geometry": "Geometry.default",
      "materials": [{ "*": "Material.default" }],
      "textures": ["Texture.default"]
    }
  }
}
"""

    fun sampleItemJson(formatVersion: String = "1.21.0") = """{
  "format_version": "$formatVersion",
  "minecraft:item": {
    "description": {
      "identifier": "studio:energy_serum",
      "menu_category": { "category": "equipment" }
    },
    "components": {
      "minecraft:max_stack_size": 16,
      "minecraft:use_modifiers": { "use_duration": 1.6, "movement_modifier": 0.4 },
      "minecraft:icon": { "textures": { "default": "studio_energy_serum" } }
    }
  }
}
"""

    fun sampleBlockJson(formatVersion: String = "1.21.0") = """{
  "format_version": "$formatVersion",
  "minecraft:block": {
    "description": {
      "identifier": "studio:emerald_core",
      "menu_category": { "category": "construction" }
    },
    "components": {
      "minecraft:destructible_by_mining": { "seconds_to_destroy": 2.5 },
      "minecraft:light_emission": 12,
      "minecraft:map_color": "#2EE59D"
    }
  }
}
"""

    fun sampleScriptMainJs() = """import { world, system } from "@minecraft/server";

world.afterEvents.itemUse.subscribe((event) => {
  const { source: player, itemStack } = event;
  if (itemStack.typeId === "studio:serum") {
    player.sendMessage("§a[Bedrock Studio] Serum activated!");
    player.addEffect("strength", 600, { amplifier: 1 });
  }
});

system.runInterval(() => {
  for (const player of world.getAllPlayers()) {
    // Periodic player tick hook
  }
}, 20);
"""
}
