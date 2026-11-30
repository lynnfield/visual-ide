package com.genovich.components

/**
 * The only remaining stubs: `@Node`/`@Diagram` (design.md §2.4), which generated classes carry but
 * the published `com.genovich.components` 0.2.0 library doesn't define (they are planned as a tiny
 * source-retention annotations artifact). Everything else generated code uses — `Action`, `Show`,
 * `UiState`, `whileActive`, `updateLoopUntil`, `OneOf`, `combine`, `emitSelfWhenHaveValue`, and
 * kotlinx.coroutines' `StateFlow` — comes from the real published jars the tests attach (see
 * `ComponentsProjectDescriptor`).
 */

/** Face + interface, every node (design.md §2.4, D8); descriptor is inferred from the Kotlin
 * signature (D9) — these fields are cosmetics only, not modeled by the engine yet. */
annotation class Node(val label: String = "", val category: String = "")

/** Composite bodies only (design.md §2.4): identity ([checksum], a hash of the normalized body,
 * for drift detection) and optional cosmetic [layout]. */
annotation class Diagram(val version: Int = 1, val checksum: String = "", val layout: String = "")
