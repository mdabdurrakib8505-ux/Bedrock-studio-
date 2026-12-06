package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.core.database.StudioDatabase
import com.example.core.datastore.SettingsDataStore
import com.example.data.archive.AddonArchiveManager
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.validation.VersionConverter
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.ui.StudioSharedState
import com.example.ui.projects.ProjectsScreen
import com.example.ui.projects.ProjectsViewModel
import com.example.ui.theme.BedrockStudioTheme
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileManagerUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var db: StudioDatabase
    private lateinit var viewModel: ProjectsViewModel

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = SettingsDataStore(context, json)
        val workspace = ProjectWorkspaceManager(context, db.projectDao(), db.filePinDao(), settings, json)
        val validator = AddonValidator(json)
        val converter = VersionConverter(workspace, json)
        val archive = AddonArchiveManager(context, workspace, validator, settings, json)
        val history = VersionHistoryManager(db.snapshotDao(), workspace, archive)
        val shared = StudioSharedState(workspace, settings)
        viewModel = ProjectsViewModel(workspace, archive, validator, converter, history, settings, shared)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun createProjectAndBrowseFileTree() {
        composeTestRule.setContent {
            BedrockStudioTheme {
                ProjectsScreen(
                    onOpenInEditor = { _, _, _ -> },
                    onAskAiFix = { _, _ -> },
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("create_project_fab").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("new_project_name_input").performTextInput(" Demo")
        composeTestRule.onNodeWithTag("confirm_create_project_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("manifest.json", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("project_file_tree").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("manifest.json", substring = true)[0].assertIsDisplayed()
    }
}
