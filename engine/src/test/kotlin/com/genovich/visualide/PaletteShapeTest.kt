package com.genovich.visualide

import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.analysis.TypeShape
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** The palette's shape rules, on hand-built signatures (discovery from real jars is tested per adapter). */
class PaletteShapeTest {

    @Test
    fun scopeShapeRules() {
        assertThat(ScopeKind.of(signature())).isEqualTo(ScopeKind("lib.f", ScopeKind.Returns.Nothing))
        assertThat(ScopeKind.of(signature(isInline = false))).isNull()
        assertThat(ScopeKind.of(signature(fqName = "kotlin.run"))).isNull()
        assertThat(ScopeKind.of(signature(parameters = listOf(TypeShape.Function(1, TypeShape.Nothing))))).isNull()
        assertThat(ScopeKind.of(signature(returnType = TypeShape.Other("kotlin.Int")))).isNull()
    }

    @Test
    fun internalFunctionsAreNotNodes() {
        // kotlinx.coroutines.internal.loop has the whileActive shape but is `internal`.
        val internalLoop = signature(fqName = "kotlinx.coroutines.internal.loop", isPublic = false)
        assertThat(ScopeKind.of(internalLoop)).isNull()
        assertThat(NodePalette.of(listOf(internalLoop, signature(fqName = WHILE_ACTIVE.fqName))).scopeKinds)
            .containsExactly(WHILE_ACTIVE)
    }
}
