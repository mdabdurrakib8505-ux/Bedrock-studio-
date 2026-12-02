package com.example.feature.editor

data class BedrockDocEntry(
    val title: String,
    val category: String,
    val summary: String,
    val snippet: String
)

data class EditorSnippet(
    val name: String,
    val description: String,
    val body: String
)

object BedrockDocsCatalog {

    val docs: List<BedrockDocEntry> = listOf(
        BedrockDocEntry(
            title = "minecraft:health",
            category = "Entity Component",
            summary = "Sets entity current and maximum health points.",
            snippet = "\"minecraft:health\": { \"value\": 40, \"max\": 40 }"
        ),
        BedrockDocEntry(
            title = "minecraft:collision_box",
            category = "Entity Component",
            summary = "Defines physical hitbox width and height in blocks.",
            snippet = "\"minecraft:collision_box\": { \"width\": 0.9, \"height\": 1.8 }"
        ),
        BedrockDocEntry(
            title = "minecraft:behavior.melee_attack",
            category = "Entity AI Goal",
            summary = "Allows entity to pursue and melee attack targets.",
            snippet = "\"minecraft:behavior.melee_attack\": { \"priority\": 3, \"speed_multiplier\": 1.2 }"
        ),
        BedrockDocEntry(
            title = "minecraft:behavior.nearest_attackable_target",
            category = "Entity AI Goal",
            summary = "Selects nearest matching entity target using filters.",
            snippet = "\"minecraft:behavior.nearest_attackable_target\": { \"priority\": 2, \"entity_types\": [{ \"filters\": { \"test\": \"is_family\", \"subject\": \"other\", \"value\": \"player\" } }] }"
        ),
        BedrockDocEntry(
            title = "minecraft:entity_spawned",
            category = "Entity Event",
            summary = "Built-in event fired when an entity first spawns into the world.",
            snippet = "\"minecraft:entity_spawned\": { \"add\": { \"component_groups\": [\"studio:adult\"] } }"
        ),
        BedrockDocEntry(
            title = "minecraft:max_stack_size",
            category = "Item Component",
            summary = "Maximum items held in a single inventory slot (1..64).",
            snippet = "\"minecraft:max_stack_size\": 16"
        ),
        BedrockDocEntry(
            title = "minecraft:icon",
            category = "Item Component (1.21+)",
            summary = "Maps item inventory icon key from RP/textures/item_texture.json.",
            snippet = "\"minecraft:icon\": { \"textures\": { \"default\": \"studio_item_icon\" } }"
        ),
        BedrockDocEntry(
            title = "minecraft:destructible_by_mining",
            category = "Block Component",
            summary = "Configures seconds required to break the block.",
            snippet = "\"minecraft:destructible_by_mining\": { \"seconds_to_destroy\": 2.0 }"
        ),
        BedrockDocEntry(
            title = "query.is_moving / query.ground_speed",
            category = "Molang Query",
            summary = "Returns movement state or horizontal ground velocity for animations.",
            snippet = "query.is_moving ? math.sin(query.anim_time * 360) * 20 : 0"
        ),
        BedrockDocEntry(
            title = "world.afterEvents.itemUse",
            category = "Script API (@minecraft/server)",
            summary = "Subscribes to player right-click / long-tap item usage events.",
            snippet = "world.afterEvents.itemUse.subscribe((ev) => {\n  if (ev.itemStack.typeId === \"studio:wand\") {\n    ev.source.sendMessage(\"Activated!\");\n  }\n});"
        ),
        BedrockDocEntry(
            title = "system.runInterval",
            category = "Script API (@minecraft/server)",
            summary = "Schedules a callback every N game ticks (20 ticks = 1 second).",
            snippet = "system.runInterval(() => {\n  for (const p of world.getAllPlayers()) {\n    // tick\n  }\n}, 20);"
        )
    )

    val builtInSnippets: List<EditorSnippet> = listOf(
        EditorSnippet(
            name = "Entity Component Group + Event",
            description = "Adds a switchable phase group and trigger event",
            body = """"component_groups": {
  "studio:enraged": {
    "minecraft:movement": { "value": 0.42 },
    "minecraft:attack": { "damage": 12 }
  }
},
"events": {
  "studio:enter_enraged": {
    "add": { "component_groups": ["studio:enraged"] }
  }
}"""
        ),
        EditorSnippet(
            name = "Script API Item Use Handler",
            description = "Listens for custom item use in @minecraft/server",
            body = """import { world } from "@minecraft/server";

world.afterEvents.itemUse.subscribe((event) => {
  const { source, itemStack } = event;
  if (itemStack.typeId === "studio:custom_item") {
    source.sendMessage("Item activated!");
  }
});"""
        ),
        EditorSnippet(
            name = "Shaped Crafting Recipe",
            description = "Standard 3x3 Bedrock shaped recipe JSON",
            body = """{
  "format_version": "1.20.10",
  "minecraft:recipe_shaped": {
    "description": { "identifier": "studio:custom_recipe" },
    "tags": ["crafting_table"],
    "pattern": [" X ", " X ", " S "],
    "key": {
      "X": { "item": "minecraft:emerald" },
      "S": { "item": "minecraft:stick" }
    },
    "result": { "item": "studio:serum", "count": 1 }
  }
}"""
        ),
        EditorSnippet(
            name = "Loot Table Pool",
            description = "Weighted loot table with emerald drops",
            body = """{
  "pools": [
    {
      "rolls": 1,
      "entries": [
        {
          "type": "item",
          "name": "minecraft:emerald",
          "weight": 1,
          "functions": [
            { "function": "set_count", "count": { "min": 1, "max": 3 } }
          ]
        }
      ]
    }
  ]
}"""
        )
    )

    val autocompleteKeywords: List<String> = listOf(
        "format_version",
        "minecraft:entity",
        "minecraft:item",
        "minecraft:block",
        "minecraft:client_entity",
        "minecraft:geometry",
        "minecraft:health",
        "minecraft:collision_box",
        "minecraft:movement",
        "minecraft:attack",
        "minecraft:type_family",
        "minecraft:navigation.walk",
        "minecraft:behavior.random_stroll",
        "minecraft:behavior.look_at_player",
        "minecraft:behavior.melee_attack",
        "minecraft:behavior.nearest_attackable_target",
        "minecraft:max_stack_size",
        "minecraft:icon",
        "minecraft:destructible_by_mining",
        "minecraft:light_emission",
        "minecraft:entity_spawned",
        "component_groups",
        "events",
        "query.is_moving",
        "query.ground_speed",
        "query.anim_time",
        "query.health",
        "math.sin",
        "math.cos",
        "world.afterEvents",
        "world.beforeEvents",
        "system.runInterval",
        "@minecraft/server"
    )
}
