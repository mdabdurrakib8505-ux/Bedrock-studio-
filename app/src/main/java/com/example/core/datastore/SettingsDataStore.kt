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
import com.example.core.model.AccentTheme
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationSeverity
import com.example.core.model.ValidationTargetMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "studio_settings")

@Serializable
data class SavedEditorTabState(
    val relativePath: String,
    val cursorOffset: Int = 0,
    val scrollLine: Int = 0
)

@Serializable
data class SavedEditorSession(
    val projectId: String,
    val tabs: List<SavedEditorTabState> = emptyList(),
    val activeIndex: Int = -1
)

@Serializable
data class ProjectValidationOverride(
    val detectedVersionLabel: String = "",
    val validationModeOverride: ValidationTargetMode? = null,
    val pinnedVersionOverride: String? = null,
    val ignoredRuleCodes: Set<String> = emptySet()
)

@Serializable
data class SavedModelViewerState(
    val selectedModelPath: String? = null,
    val animationByModel: Map<String, Pair<String, String>> = emptyMap(), // modelPath -> (animFile, animName)
    val textureByModel: Map<String, String> = emptyMap(),
    val controllerStates: Map<String, String> = emptyMap()
)

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) {
    private object Keys {
        val EDITOR_THEME = stringPreferencesKey("editor_theme")
        val ACCENT_THEME = stringPreferencesKey("accent_theme")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val FONT_SIZE_SP = floatPreferencesKey("font_size_sp")
        val LINE_SPACING = floatPreferencesKey("line_spacing_mult")
        val LIGATURES = booleanPreferencesKey("ligatures_enabled")
        val WORD_WRAP = booleanPreferencesKey("word_wrap")
        val AUTO_SAVE = booleanPreferencesKey("auto_save")
        val FORMAT_ON_SAVE = booleanPreferencesKey("format_on_save")
        val DEFAULT_EOL = stringPreferencesKey("default_eol")
        val DEFAULT_ENCODING = stringPreferencesKey("default_encoding")
        val LARGE_FILE_THRESHOLD = longPreferencesKey("large_file_threshold_bytes")
        val INDENT_GUIDES = booleanPreferencesKey("indent_guides")
        val RAINBOW_BRACKETS = booleanPreferencesKey("rainbow_brackets")
        val WHITESPACE_MARKERS = booleanPreferencesKey("whitespace_markers")
        val INLINE_AI_SUGGESTIONS = booleanPreferencesKey("inline_ai_suggestions")
        val AUTO_FALLBACK_MODEL = booleanPreferencesKey("auto_fallback_model")
        val SHOW_PERF_HUD = booleanPreferencesKey("show_perf_hud")
        val TARGET_MC_VERSION = stringPreferencesKey("target_mc_version")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val TELEMETRY = booleanPreferencesKey("telemetry_enabled")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val TOOLBAR_ACTIONS = stringPreferencesKey("toolbar_actions")
        val CUSTOM_TEMPLATES = stringPreferencesKey("custom_prompt_templates")
        val TOTAL_TOKENS_USED = longPreferencesKey("total_tokens_used")
        val TOTAL_ESTIMATED_COST_MILLIS = longPreferencesKey("total_estimated_cost_micros")
        val CUSTOM_SNIPPETS_JSON = stringPreferencesKey("custom_snippets_json")
        val CHAT_MODEL_MAP_JSON = stringPreferencesKey("chat_model_map_json")
        val EDITOR_SESSIONS_JSON = stringPreferencesKey("editor_sessions_json")
        val KEYBINDINGS_JSON = stringPreferencesKey("keybindings_json")
        val VALIDATION_MODE = stringPreferencesKey("validation_target_mode")
        val PINNED_VALIDATION_VERSION = stringPreferencesKey("pinned_validation_version")
        val RULE_SEVERITY_OVERRIDES_JSON = stringPreferencesKey("rule_severity_overrides_json")
        val IGNORED_RULES_EVERYWHERE_JSON = stringPreferencesKey("ignored_rules_everywhere_json")
        val PROJECT_VALIDATION_OVERRIDES_JSON = stringPreferencesKey("project_validation_overrides_json")
        val MODEL_VIEWER_STATES_JSON = stringPreferencesKey("model_viewer_states_json")
    }

    val settingsFlow: Flow<StudioSettings> = context.studioDataStore.data.map { prefs ->
        val theme = prefs[Keys.EDITOR_THEME]?.let { runCatching { EditorTheme.valueOf(it) }.getOrNull() }
            ?: EditorTheme.DARK
        val accent = prefs[Keys.ACCENT_THEME]?.let { runCatching { AccentTheme.valueOf(it) }.getOrNull() }
            ?: AccentTheme.EMERALD
        val mcVersion = prefs[Keys.TARGET_MC_VERSION]?.let {
            runCatching { MinecraftTargetVersion.valueOf(it) }.getOrNull()
        } ?: MinecraftTargetVersion.MC_1_21_0
        val valMode = prefs[Keys.VALIDATION_MODE]?.let {
            runCatching { ValidationTargetMode.valueOf(it) }.getOrNull()
        } ?: ValidationTargetMode.AUTO
        val pinnedVer = prefs[Keys.PINNED_VALIDATION_VERSION] ?: "1.26.60"
        val sevOverrides = prefs[Keys.RULE_SEVERITY_OVERRIDES_JSON]?.let {
            runCatching { json.decodeFromString<Map<String, ValidationSeverity>>(it) }.getOrNull()
        } ?: emptyMap()
        val ignoredRules = prefs[Keys.IGNORED_RULES_EVERYWHERE_JSON]?.let {
            runCatching { json.decodeFromString<Set<String>>(it) }.getOrNull()
        } ?: emptySet()
        val toolbar = prefs[Keys.TOOLBAR_ACTIONS]?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
        } ?: listOf("save", "format", "validate", "find", "ai_fix")
        val templates = prefs[Keys.CUSTOM_TEMPLATES]?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
        } ?: StudioSettings().customPromptTemplates

        StudioSettings(
            editorTheme = theme,
            accentTheme = accent,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            fontSizeSp = prefs[Keys.FONT_SIZE_SP] ?: 13f,
            lineSpacingMultiplier = prefs[Keys.LINE_SPACING] ?: 1.45f,
            ligaturesEnabled = prefs[Keys.LIGATURES] ?: true,
            wordWrap = prefs[Keys.WORD_WRAP] ?: false,
            autoSaveEnabled = prefs[Keys.AUTO_SAVE] ?: true,
            formatOnSave = prefs[Keys.FORMAT_ON_SAVE] ?: false,
            defaultEol = prefs[Keys.DEFAULT_EOL] ?: "LF",
            defaultEncoding = prefs[Keys.DEFAULT_ENCODING] ?: "UTF-8",
            largeFileThresholdBytes = prefs[Keys.LARGE_FILE_THRESHOLD] ?: (512 * 1024L),
            indentGuidesEnabled = prefs[Keys.INDENT_GUIDES] ?: true,
            rainbowBracketsEnabled = prefs[Keys.RAINBOW_BRACKETS] ?: true,
            whitespaceMarkersEnabled = prefs[Keys.WHITESPACE_MARKERS] ?: false,
            inlineAiSuggestions = prefs[Keys.INLINE_AI_SUGGESTIONS] ?: false,
            autoFallbackModelEnabled = prefs[Keys.AUTO_FALLBACK_MODEL] ?: true,
            showPerformanceHud = prefs[Keys.SHOW_PERF_HUD] ?: false,
            targetMinecraftVersion = mcVersion,
            validationMode = valMode,
            pinnedValidationVersion = pinnedVer,
            ruleSeverityOverrides = sevOverrides,
            ignoredRulesEverywhere = ignoredRules,
            languageCode = prefs[Keys.LANGUAGE_CODE] ?: "en",
            telemetryEnabled = prefs[Keys.TELEMETRY] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            showToolbarActions = toolbar,
            customPromptTemplates = templates
        )
    }

    val projectValidationOverridesFlow: Flow<Map<String, ProjectValidationOverride>> =
        context.studioDataStore.data.map { prefs ->
            prefs[Keys.PROJECT_VALIDATION_OVERRIDES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, ProjectValidationOverride>>(it) }.getOrNull()
            } ?: emptyMap()
        }

    val modelViewerStatesFlow: Flow<Map<String, SavedModelViewerState>> =
        context.studioDataStore.data.map { prefs ->
            prefs[Keys.MODEL_VIEWER_STATES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, SavedModelViewerState>>(it) }.getOrNull()
            } ?: emptyMap()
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

    val chatModelMapFlow: Flow<Map<String, String>> = context.studioDataStore.data.map { prefs ->
        prefs[Keys.CHAT_MODEL_MAP_JSON]?.let {
            runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
        } ?: emptyMap()
    }

    val editorSessionsFlow: Flow<Map<String, SavedEditorSession>> = context.studioDataStore.data.map { prefs ->
        prefs[Keys.EDITOR_SESSIONS_JSON]?.let {
            runCatching { json.decodeFromString<Map<String, SavedEditorSession>>(it) }.getOrNull()
        } ?: emptyMap()
    }

    val keybindingsFlow: Flow<Map<String, String>> = context.studioDataStore.data.map { prefs ->
        prefs[Keys.KEYBINDINGS_JSON]?.let {
            runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
        } ?: mapOf(
            "save" to "Ctrl+S",
            "find" to "Ctrl+F",
            "command_palette" to "Ctrl+Shift+P",
            "ai_assist" to "Ctrl+K",
            "format" to "Ctrl+Alt+L",
            "duplicate_line" to "Ctrl+D"
        )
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

    suspend fun setAccentTheme(accent: AccentTheme) {
        context.studioDataStore.edit { it[Keys.ACCENT_THEME] = accent.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setFontSize(sizeSp: Float) {
        context.studioDataStore.edit { it[Keys.FONT_SIZE_SP] = sizeSp.coerceIn(9f, 24f) }
    }

    suspend fun setLineSpacing(mult: Float) {
        context.studioDataStore.edit { it[Keys.LINE_SPACING] = mult.coerceIn(1.1f, 2.0f) }
    }

    suspend fun setLigatures(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.LIGATURES] = enabled }
    }

    suspend fun setWordWrap(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.WORD_WRAP] = enabled }
    }

    suspend fun setAutoSave(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.AUTO_SAVE] = enabled }
    }

    suspend fun setFormatOnSave(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.FORMAT_ON_SAVE] = enabled }
    }

    suspend fun setDefaultEol(eol: String) {
        context.studioDataStore.edit { it[Keys.DEFAULT_EOL] = eol }
    }

    suspend fun setDefaultEncoding(encoding: String) {
        context.studioDataStore.edit { it[Keys.DEFAULT_ENCODING] = encoding }
    }

    suspend fun setIndentGuides(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.INDENT_GUIDES] = enabled }
    }

    suspend fun setRainbowBrackets(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.RAINBOW_BRACKETS] = enabled }
    }

    suspend fun setWhitespaceMarkers(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.WHITESPACE_MARKERS] = enabled }
    }

    suspend fun setInlineAiSuggestions(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.INLINE_AI_SUGGESTIONS] = enabled }
    }

    suspend fun setAutoFallbackModel(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.AUTO_FALLBACK_MODEL] = enabled }
    }

    suspend fun setShowPerfHud(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.SHOW_PERF_HUD] = enabled }
    }

    suspend fun setTargetMinecraftVersion(version: MinecraftTargetVersion) {
        context.studioDataStore.edit { it[Keys.TARGET_MC_VERSION] = version.name }
    }

    suspend fun setValidationMode(mode: ValidationTargetMode) {
        context.studioDataStore.edit { it[Keys.VALIDATION_MODE] = mode.name }
    }

    suspend fun setPinnedValidationVersion(version: String) {
        context.studioDataStore.edit { it[Keys.PINNED_VALIDATION_VERSION] = version.trim() }
    }

    suspend fun setRuleSeverityOverride(ruleCode: String, severity: ValidationSeverity?) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.RULE_SEVERITY_OVERRIDES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, ValidationSeverity>>(it) }.getOrNull()
            } ?: emptyMap()
            val updated = if (severity == null) current - ruleCode else current + (ruleCode to severity)
            prefs[Keys.RULE_SEVERITY_OVERRIDES_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun setRuleIgnoredEverywhere(ruleCode: String, ignored: Boolean) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.IGNORED_RULES_EVERYWHERE_JSON]?.let {
                runCatching { json.decodeFromString<Set<String>>(it) }.getOrNull()
            } ?: emptySet()
            val updated = if (ignored) current + ruleCode else current - ruleCode
            prefs[Keys.IGNORED_RULES_EVERYWHERE_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun updateProjectValidationOverride(
        projectId: String,
        updater: (ProjectValidationOverride) -> ProjectValidationOverride
    ) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.PROJECT_VALIDATION_OVERRIDES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, ProjectValidationOverride>>(it) }.getOrNull()
            } ?: emptyMap()
            val prev = current[projectId] ?: ProjectValidationOverride()
            prefs[Keys.PROJECT_VALIDATION_OVERRIDES_JSON] = json.encodeToString(current + (projectId to updater(prev)))
        }
    }

    suspend fun clearProjectState(projectId: String) {
        context.studioDataStore.edit { prefs ->
            val sessions = prefs[Keys.EDITOR_SESSIONS_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, SavedEditorSession>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.EDITOR_SESSIONS_JSON] = json.encodeToString(sessions - projectId)

            val overrides = prefs[Keys.PROJECT_VALIDATION_OVERRIDES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, ProjectValidationOverride>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.PROJECT_VALIDATION_OVERRIDES_JSON] = json.encodeToString(overrides - projectId)

            val mv = prefs[Keys.MODEL_VIEWER_STATES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, SavedModelViewerState>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.MODEL_VIEWER_STATES_JSON] = json.encodeToString(mv - projectId)
        }
    }

    suspend fun updateModelViewerState(
        projectId: String,
        updater: (SavedModelViewerState) -> SavedModelViewerState
    ) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.MODEL_VIEWER_STATES_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, SavedModelViewerState>>(it) }.getOrNull()
            } ?: emptyMap()
            val prev = current[projectId] ?: SavedModelViewerState()
            prefs[Keys.MODEL_VIEWER_STATES_JSON] = json.encodeToString(current + (projectId to updater(prev)))
        }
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

    suspend fun setChatModel(scopeId: String, profileId: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.CHAT_MODEL_MAP_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.CHAT_MODEL_MAP_JSON] = json.encodeToString(current + (scopeId to profileId))
        }
    }

    suspend fun saveEditorSession(session: SavedEditorSession) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.EDITOR_SESSIONS_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, SavedEditorSession>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.EDITOR_SESSIONS_JSON] = json.encodeToString(current + (session.projectId to session))
        }
    }

    suspend fun saveKeybinding(action: String, binding: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.KEYBINDINGS_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.KEYBINDINGS_JSON] = json.encodeToString(current + (action to binding))
        }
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

    suspend fun deleteCustomSnippet(name: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_SNIPPETS_JSON]?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            } ?: emptyMap()
            prefs[Keys.CUSTOM_SNIPPETS_JSON] = json.encodeToString(current - name)
        }
    }

    suspend fun exportBackupJson(): String {
        var result = "{}"
        context.studioDataStore.edit { prefs ->
            val map = mapOf(
                "theme" to (prefs[Keys.EDITOR_THEME] ?: EditorTheme.DARK.name),
                "accent" to (prefs[Keys.ACCENT_THEME] ?: AccentTheme.EMERALD.name),
                "dynamicColor" to (prefs[Keys.DYNAMIC_COLOR]?.toString() ?: "false"),
                "fontSizeSp" to (prefs[Keys.FONT_SIZE_SP]?.toString() ?: "13.0"),
                "wordWrap" to (prefs[Keys.WORD_WRAP]?.toString() ?: "false"),
                "autoSave" to (prefs[Keys.AUTO_SAVE]?.toString() ?: "true"),
                "formatOnSave" to (prefs[Keys.FORMAT_ON_SAVE]?.toString() ?: "false"),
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
            map["accent"]?.let { prefs[Keys.ACCENT_THEME] = it }
            map["dynamicColor"]?.toBooleanStrictOrNull()?.let { prefs[Keys.DYNAMIC_COLOR] = it }
            map["fontSizeSp"]?.toFloatOrNull()?.let { prefs[Keys.FONT_SIZE_SP] = it }
            map["wordWrap"]?.toBooleanStrictOrNull()?.let { prefs[Keys.WORD_WRAP] = it }
            map["autoSave"]?.toBooleanStrictOrNull()?.let { prefs[Keys.AUTO_SAVE] = it }
            map["formatOnSave"]?.toBooleanStrictOrNull()?.let { prefs[Keys.FORMAT_ON_SAVE] = it }
            map["mcVersion"]?.let { prefs[Keys.TARGET_MC_VERSION] = it }
            map["language"]?.let { prefs[Keys.LANGUAGE_CODE] = it }
        }
    }
}
