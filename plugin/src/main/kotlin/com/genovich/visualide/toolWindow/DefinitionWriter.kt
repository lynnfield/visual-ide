@file:OptIn(ExperimentalUuidApi::class)

package com.genovich.visualide.toolWindow

import com.genovich.visualide.actions.ActionDefinition
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleManager
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import kotlin.uuid.ExperimentalUuidApi

/**
 * Writes a definition's generated files into the project, where the user's code already lives:
 *
 * - the function class goes back into [origin] (the file it was parsed from, or the file that was
 *   open when it was created), replacing the class of the same name in place, so other
 *   declarations in that file survive, or into a new `<Name>.kt` next to it if there's no such
 *   class yet;
 * - `<Name>Assembly.kt` and `<Name>UiStateFlow.kt` (design.md §2.8, §3.3) are written next to it,
 *   in the same package, replacing any previous version.
 *
 * Every written element is reformatted. Must be called inside a write command.
 */
class DefinitionWriter(private val project: Project) {

    /** Returns the file holding the function class, for the caller to open. */
    fun write(definition: ActionDefinition, origin: KtFile): PsiFile {
        val directory = checkNotNull(origin.containingDirectory) { "${origin.name} is not in a directory" }
        val packageFqName = origin.packageFqName
        val name = definition.name.value
        val factory = KtPsiFactory(project)

        val existingClass = origin.declarations.filterIsInstance<KtClass>().firstOrNull { it.name == name }
        val functionFile = if (existingClass != null) {
            reformat(existingClass.replace(factory.createClass(definition.generate())))
            origin
        } else {
            writeFile(directory, packageFqName, "$name.kt") { factory.createClass(definition.generate()) }
        }

        writeFile(directory, packageFqName, "$name${ActionDefinition.ASSEMBLY_SUFFIX}.kt") {
            factory.createFunction(definition.generateAssembly())
        }

        // only present when the definition has at least one T-function port (design.md §3.3)
        definition.generateUiStateFlow()?.let { code ->
            writeFile(directory, packageFqName, "$name${ActionDefinition.UI_STATE_FLOW_SUFFIX}.kt") {
                factory.createClass(code)
            }
        }

        return functionFile
    }

    private fun writeFile(
        directory: PsiDirectory,
        packageFqName: FqName,
        fileName: String,
        declaration: () -> PsiElement,
    ): PsiFile {
        val factory = KtPsiFactory(project)
        val file = factory.createFile(fileName, "")
        if (!packageFqName.isRoot) {
            file.add(factory.createPackageDirective(packageFqName))
            file.add(factory.createNewLine(2))
        }
        file.add(declaration())

        directory.findFile(fileName)?.delete()
        return (directory.add(file) as PsiFile).also { reformat(it) }
    }

    private fun reformat(element: PsiElement) {
        val psiFile = element.containingFile
        val documentManager = PsiDocumentManager.getInstance(project)
        documentManager.getDocument(psiFile)?.let { documentManager.doPostponedOperationsAndUnblockDocument(it) }
        documentManager.commitAllDocuments()
        CodeStyleManager.getInstance(project).reformat(element)
    }
}
