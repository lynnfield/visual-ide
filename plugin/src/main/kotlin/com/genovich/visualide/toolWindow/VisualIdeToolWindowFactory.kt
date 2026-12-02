@file:OptIn(ExperimentalUuidApi::class)

package com.genovich.visualide.toolWindow

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.analysis.KotlinAnalysis
import com.genovich.visualide.ui.App
import com.genovich.visualide.ui.LocalNodePalette
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.messages.impl.subscribeAsFlow
import kotlinx.coroutines.flow.map
import org.jetbrains.jewel.bridge.addComposeTab
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.uast.UFile
import org.jetbrains.uast.toUElementOfType
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class VisualIdeToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(
        project: Project,
        toolWindow: ToolWindow
    ) {
        val fileEditorManagerEvents =
            project.messageBus.subscribeAsFlow(FileEditorManagerListener.FILE_EDITOR_MANAGER) {
                object : FileEditorManagerListener {
                    override fun selectionChanged(event: FileEditorManagerEvent) {
                        trySend(event)
                    }
                }
            }

        toolWindow.addComposeTab("Visual IDE") {
            val currentFile by fileEditorManagerEvents
                .map { it.newFile }
                .collectAsState(FileEditorManager.getInstance(project).selectedFiles.firstOrNull())

            val actions = remember { mutableStateMapOf<Uuid, ActionDefinition>() }
            val currentActionId = remember(actions) { mutableStateOf(actions.keys.firstOrNull()) }
            val palette = remember { mutableStateOf(NodePalette.Empty) }
            // Where each definition is saved back to: the file it came from, or (for one created in
            // the tool window) the file that was open at the time.
            val origins = remember { mutableMapOf<Uuid, VirtualFile>() }

            LaunchedEffect(currentFile) {
                val definitions = smartReadAction(project) {
                    currentFile
                        ?.toPsiFile(project)
                        ?.toUElementOfType<UFile>()
                        ?.classes
                        .orEmpty()
                        .mapNotNull { ActionDefinition.parse(KotlinAnalysis.parseClass(it)) }
                        .map { definition -> withRecoveredPortDefaults(definition, currentFile, project) }
                }

                // Node kinds come from whatever libraries the project has attached (design.md D9).
                palette.value = smartReadAction(project) {
                    NodePalette.of(
                        KotlinAnalysis.discoverTopLevelFunctions(project, GlobalSearchScope.allScope(project))
                    )
                }

                actions.clear()
                origins.clear()
                definitions.forEach { definition ->
                    actions[definition.id] = definition
                    currentFile?.let { origins[definition.id] = it }
                }
                currentActionId.value = definitions.firstOrNull()?.id
            }


            CompositionLocalProvider(LocalNodePalette provides palette.value) {
                App(
                    actions = actions,
                    currentActionId = currentActionId,
                    onSave = { save(it, origins[it.id] ?: currentFile, project) },
                )
            }
        }
    }
}

/**
 * design.md §2.8's dependency-plane round-trip: looks for [definition]'s sibling
 * `<Name>Assembly.kt` next to [definitionFile] and recovers its T-function port attachment
 * ([ActionDefinition.parseAssembly]) — otherwise a reopened project would show every port as a
 * plain required dependency, forgetting which ones were marked as T-functions. Returns
 * [definition] unchanged if there's no sibling assembly file, or it doesn't parse (best-effort,
 * matching every other parser in this package).
 */
private fun withRecoveredPortDefaults(
    definition: ActionDefinition,
    definitionFile: VirtualFile?,
    project: Project,
): ActionDefinition {
    val functionInfo = definitionFile
        ?.parent
        ?.findChild("${definition.name.value}${ActionDefinition.ASSEMBLY_SUFFIX}.kt")
        ?.toPsiFile(project)
        ?.toUElementOfType<UFile>()
        ?.classes
        ?.firstOrNull()
        ?.methods
        ?.firstOrNull()
        ?.let { KotlinAnalysis.parseFunction(it) }
        ?: return definition

    return ActionDefinition.parseAssembly(functionInfo, definition) ?: definition
}

/**
 * Writes [actionDefinition] next to [origin] (the file it was parsed from, or the file that was open
 * when it was created), in that file's package — see [DefinitionWriter]. Nothing is written when
 * there's no Kotlin file to anchor to: the plugin never guesses a source root or package.
 */
private fun save(actionDefinition: ActionDefinition, origin: VirtualFile?, project: Project) {
    val originFile = origin?.toPsiFile(project) as? KtFile ?: run {
        logger<VisualIdeToolWindowFactory>().warn("Not saving `${actionDefinition.name.value}`: open a Kotlin file to save it next to")
        return
    }

    WriteCommandAction.runWriteCommandAction(project, "Save ${actionDefinition.name.value}", null, {
        val functionFile = DefinitionWriter(project).write(actionDefinition, originFile)
        functionFile.virtualFile?.let { FileEditorManager.getInstance(project).openFile(it, true) }
    })
}
