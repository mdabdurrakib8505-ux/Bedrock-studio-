package com.example.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "studio_settings")

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) {
    private object Keys {
        val EDITOR_THEME = stringPreferencesKey("editor_theme")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val FONT_SIZE_SP = floatPreferencesKey("font_size_sp")
        val WORD_WRAP = booleanPreferencesKey("word_wrap")
        val AUTO_SAVE = booleanPreferencesKey("auto_save")
        val TARGET_MC_VERSION = stringPreferencesKey("target_mc_version")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val TELEMETRY = booleanPreferencesKey("telemetry_enabled")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val TOOLBAR_ACTIONS = stringPreferencesKey("toolbar_actions")
        val CUSTOM_TEMPLATES = stringPreferencesKey("custom_prompt_templates")
        val TOTAL_TOKENS_USED = longPreferencesKey("total_tokens_used")
        val TOTAL_ESTIMATED_COST_MILLIS = longPreferencesKey("total_estimated_cost_micros")
        val RECENT_FILES_JSON = stringPreferencesKey("recent_files_json")
        val CUSTOM_SNIPPETS_JSON = stringPreferencesKey("custom_snippets_json")
    }

    val settingsFlow: Flow<StudioSettings> = context.studioDataStore.data.map { prefs ->
        val theme = prefs[Keys.EDITOR_THEME]?.let { runCatching { EditorTheme.valueOf(it) }.getOrNull() }
            ?: EditorTheme.DARK
        val mcVersion = prefs[Keys.TARGET_MC_VERSION]?.let {
            runCatching { MinecraftTargetVersion.valueOf(it) }.getOrNull()
        } ?: MinecraftTargetVersion.MC_1_21_0
        val toolbar = prefs[Keys.TOOLBAR_ACTIONS]?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
        } ?: listOf("save", "format", "validate", "find", "ai_fix")
        val templates = prefs[Keys.CUSTOM_TEMPLATES]?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
        } ?: StudioSettings().customPromptTemplates

        StudioSettings(
            editorTheme = theme,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            fontSizeSp = prefs[Keys.FONT_SIZE_SP] ?: 13f,
            wordWrap = prefs[Keys.WORD_WRAP] ?: false,
            autoSaveEnabled = prefs[Keys.AUTO_SAVE] ?: true,
            targetMinecraftVersion = mcVersion,
            languageCode = prefs[Keys.LANGUAGE_CODE] ?: "en",
            telemetryEnabled = prefs[Keys.TELEMETRY] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            showToolbarActions = toolbar,
            customPromptTemplates = templates
        )
    }

    val activeProjectIdFlow: Flow<String?> = context.studioDataStore.data.map { it[Keys.ACTIVE_PROJECT_ID] }

    val totalTokensFlow: Flow<Pair<Long, Double>> = context.studioDataStore.data.map { prefs ->
        val tokens = prefs[Keys.TOTAL_TOKENS_USED] ?: 0L
        val micros = prefs[Keys.TOTAL_ESTIMATED_COST_MILLIS] ?: 0L
        tokens to (micros / 1_000_000.0)
    }

    val customSnippetsFlow: Flow<Map<String, String>> = context.studioDataStore.data.map { prefs ->
        prefs[Keys.CUSTOM_SNIPPETS_JSON]?.let {
            runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
        } ?: emptyMap()
    }

    suspend fun setActiveProjectId(projectId: String?) {
        context.studioDataStore.edit { prefs ->
            if (projectId == null) prefs.remove(Keys.ACTIVE_PROJECT_ID)
            else prefs[Keys.ACTIVE_PROJECT_ID] = projectId
        }
    }

    suspend fun updateTheme(theme: EditorTheme) {
        context.studioDataStore.edit { it[Keys.EDITOR_THEME] = theme.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setFontSize(sizeSp: Float) {
        context.studioDataStore.edit { it[Keys.FONT_SIZE_SP] = sizeSp.coerceIn(9f, 24f) }
    }

    suspend fun setWordWrap(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.WORD_WRAP] = enabled }
    }

    suspend fun setAutoSave(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.AUTO_SAVE] = enabled }
    }

    suspend fun setTargetMinecraftVersion(version: MinecraftTargetVersion) {
        context.studioDataStore.edit { it[Keys.TARGET_MC_VERSION] = version.name }
    }

    suspend fun setLanguageCode(code: String) {
        context.studioDataStore.edit { it[Keys.LANGUAGE_CODE] = code }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.studioDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setToolbarActions(actions: List<String>) {
        context.studioDataStore.edit { it[Keys.TOOLBAR_ACTIONS] = json.encodeToString(actions) }
    }

    suspend fun addPromptTemplate(template: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_TEMPLATES]?.let {
                runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
            } ?: StudioSettings().customPromptTemplates
            prefs[Keys.CUSTOM_TEMPLATES] = json.encodeToString((listOf(template) + current).distinct().take(15))
        }
    }

    suspend fun addTokenUsage(tokens: Int, costUsd: Double) {
        context.studioDataStore.edit { prefs ->
            val prevTokens = prefs[Keys.TOTAL_TOKENS_USED] ?: 0L
            val prevMicros = prefs[Keys.TOTAL_ESTIMATED_COST_MILLIS] ?: 0L
            prefs[Keys.TOTAL_TOKENS_USED] = prevTokens + tokens
            prefs[Keys.TOTAL_ESTIMATED_COST_MILLIS] = prevMicros + (costUsd * 1_000_000.0).toLong()
        }
    }

    suspend fun saveCustomSnippet(name: String, body: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_SNIPPETS_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.CUSTOM_SNIPPETS_JSON] = json.encodeToString(current + (name to body))
        }
    }

    suspend fun exportBackupJson(): String {
        var result = "{}"
        context.studioDataStore.edit { prefs ->
            val map = mapOf(
                "theme" to (prefs[Keys.EDITOR_THEME] ?: EditorTheme.DARK.name),
                "dynamicColor" to (prefs[Keys.DYNAMIC_COLOR]?.toString() ?: "false"),
                "fontSizeSp" to (prefs[Keys.FONT_SIZE_SP]?.toString() ?: "13.0"),
                "wordWrap" to (prefs[Keys.WORD_WRAP]?.toString() ?: "false"),
                "autoSave" to (prefs[Keys.AUTO_SAVE]?.toString() ?: "true"),
                "mcVersion" to (prefs[Keys.TARGET_MC_VERSION] ?: MinecraftTargetVersion.MC_1_21_0.name),
                "language" to (prefs[Keys.LANGUAGE_CODE] ?: "en")
            )
            result = json.encodeToString(map)
        }
        return result
    }

    suspend fun restoreBackupJson(raw: String) {
        val map = json.decodeFromString<Map<String, String>>(raw)
        context.studioDataStore.edit { prefs ->
            map["theme"]?.let { prefs[Keys.EDITOR_THEME] = it }
            map["dynamicColor"]?.toBooleanStrictOrNull()?.let { prefs[Keys.DYNAMIC_COLOR] = it }
            map["fontSizeSp"]?.toFloatOrNull()?.let { prefs[Keys.FONT_SIZE_SP] = it }
            map["wordWrap"]?.toBooleanStrictOrNull()?.let { prefs[Keys.WORD_WRAP] = it }
            map["autoSave"]?.toBooleanStrictOrNull()?.let { prefs[Keys.AUTO_SAVE] = it }
            map["mcVersion"]?.let { prefs[Keys.TARGET_MC_VERSION] = it }
            map["language"]?.let { prefs[Keys.LANGUAGE_CODE] = it }
        }
    }
}
