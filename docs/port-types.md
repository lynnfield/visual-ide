# M4 step 1: real port types

M4 is review mode: the user reads the flow Claude wrote instead of the code. A flow whose boxes say
`T1 → T2` can't be reviewed, so the first step makes the engine keep the types the code actually
has. `show_flow` as an MCP App, `flow_diff` and the review skill/agent build on this.

## What was added

- **`DeclaredTypes`** (`engine/…/analysis/DeclaredTypes.kt`), a new field on the `ClassInfo` IR: the
  class's type parameters, the `Action<In, Out>` it extends and every primary-constructor parameter
  of type `Action<In, Out>` (a port). Types are Kotlin source text, classes fully qualified, type
  parameters bare: `kotlin.Pair<kotlin.Int, T1>`. Imported or written in full, the text is the same.
- **The standalone adapter fills it** (`StandaloneKotlinAnalysis.declaredTypesOf`), rendering the
  resolved `KaType`s with the Analysis API's qualified-name renderer. The IntelliJ plugin's UAST
  adapter leaves it null (the plugin is frozen); it then behaves exactly as before.
- **`ActionDefinition.declaredTypes`**, set by `parse`. `signature()` starts from it: the declared
  ports are seeded into the inference map (the first entry for a port wins, so an `Action` node
  takes its declared types), the input is the declared input, the output the declared output.
  Inference only mints a variable for what the class leaves open, named `T1`, `T2`… skipping names
  the class already uses. Without declared types nothing changes: `Input`, `T1`…`Tn` as before.
  A port call shows the input its port declares, also after a property read, whose own type stays a variable.
- **Generation follows**: `generate`, `generateAssembly` and `generateUiStateFlow` write the real
  types, and drop the `<…>` list when there are no type parameters. The UI-state flow keeps the
  type parameters its T-function ports use, now also when nested (`List<B>` uses `B`).
- **Every node's types in the graph**: `inferType` takes a `TypeObserver` that sees each node's
  input and output as the walk passes it (nodes implement `inferOwnType`; the interface's
  `inferType` calls it and reports). `FlowGraph` records them by identity and puts `inputType` /
  `outputType` in every node's `attrs`; the definition's `inputType` is the class's own.
- **The viewer** shows a port call's types under its name, packages dropped (`Pair<Int, Int> →
  Comparison`), with the full text in a tooltip, the inspector and the ports panel.
- **GuessGame is written with real types** in `demo/GuessGameDemo` (`Action<Int, Int>`,
  `Action<Pair<Int, Int>, Comparison>`, `Action<Comparison, Unit>`), its assembly and UI-state flow
  regenerated, and the demo tests lost their `<Int, Int, Comparison, Unit>` arguments and unchecked
  casts. `GuessGameWithImports` (plugin test data) stays generic, so both forms are tested.
- **The skill** teaches writing ports with their real types.

## Expected output

For the demo's GuessGame the assembly is now:

```kotlin
fun `GuessGameAssembly`(
    `uiStateFlow`: `GuessGameUiStateFlow` = `GuessGameUiStateFlow`(),
    `askGuess`: com.genovich.components.Action<kotlin.Int, kotlin.Int> = com.genovich.components.Show(`uiStateFlow`.`askGuessFlow`),
    `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>,
    `showResult`: com.genovich.components.Action<specimen.Comparison, kotlin.Unit> = com.genovich.components.Show(`uiStateFlow`.`showResultFlow`),
): `GuessGame` =
    `GuessGame`(
        `askGuess` = `askGuess`,
        `compare` = `compare`,
        `showResult` = `showResult`,
    )
```

and the graph's `compare` node carries `"inputType": "kotlin.Pair<kotlin.Int, kotlin.Int>",
"outputType": "specimen.Comparison"`.

## Which classes are flows, and what is a port

Until engine 0.3.6 only `Action` counted, for the class and for its ports. A project written by hand
on the same library had 1 of its classes read, because the rest use `ActionBase` through an alias.

- **The supertype marks a flow.** A class extending `Action` or `ActionBase` (its parent in the library;
  an alias is followed) is one the engine must read: `check` reports it when it can't. A class
  extending a `suspend` function type is data code and is left alone. An interface is only a type.
- **A port is whatever the flow calls and waits for**: `Action`, `ActionBase`, a `suspend` function
  type, or a type with a `suspend operator fun invoke` (a project's own `fun interface`). Recognized by
  shape, like the palette. `suspend () -> Out` takes `Unit`, so `load()` reads as `Unit`, then `load`.
- **A port takes one input.** `remove(items, item)` used to read as `remove` with the other input
  dropped, without a warning. Now it doesn't parse, and `check` says to give the port one input class.
- **A leaf has no ports**, by the same rule, so a class whose ports are all `suspend` functions is no
  longer taken for one.
- **Compiler errors are reported in every file with a flow**, also one that names only the alias.

On that project: 23 classes extend `Action` or `ActionBase`. 7 are leaves, 2 are read as flows, and 14
are refused, each with a line and a reason. JetNews reads exactly as before.

## T-functions wired by hand, in pairs

`generateAssembly` marks a T-function with a `Show(…)` default. Code written by hand often passes the
port together with the flow its screen reads instead:

```kotlin
fun EditForm(
    editLink: Pair<Action<String, String>, StateFlow<UiState<String, String>?>>,
    save: Action<Form, Form>,
): Pair<EditForm, StateFlow<…>> = …
```

A function named like the class, in the same package, marks a port as a T-function when its parameter
of the same name has that type, aliases followed (`ActionDefinition.parsePairedWiring`). Only the
type is read, not the function's body. `<Name>Assembly` is still looked at first.

A pair with any other state (`StateFlow<EditScreens?>`) isn't marked: that port is a flow with screens of its
own. Neither is one whose state is a type parameter, since nothing says it is a `UiState`.

`record` builds such a class through its constructor, as any class without a generated assembly.

## T-functions wired where the app is built

Since engine 0.3.10 a port is also a T-function when the code that builds the app hands it the library's
`Show`, whatever its wiring function looks like and without one:

```kotlin
val shop = Shop(browse = Browse(show = Show(connection.browse)), pay = Show(connection.pay))
```

`WiringReader` finds it while it reads which flow each port runs (`docs/graph-json.md`, "Where the wiring
comes from"), so it follows `Show(…)` the same way: through `val`s, helpers (`fun <I, O> show() =
Show(state) to state`), pairs, `::invoke`, lambdas, anonymous `Action`s and decorators, also in source
folders the engine can't open. Only `com.genovich.components.Show` counts, by the file's imports or its
full name.

What the app hands a port wins over the pair's type: a flow whose own state is a single `UiState` looks
like a T-function by type, and isn't marked when the wiring hands the port that flow. The mark is per
definition, so a port handed `Show` in one place and a flow in another is a T-function.

Before this, an app that passes `Show` straight to its flows' constructors showed no T-functions at all.
A call to a network or database client isn't marked: in the code it is a plain `suspend` call.

## A trap found on the way

`ActionLayout.inferType` became a default method, and a JVM class that implements an interface with
default methods initializes that interface first. The dispatcher's eager list of node companions
(`ActionLayout.parsers`) then saw a companion still being initialized, as `null`, and every parse
failed with an NPE, depending on which class was touched first (the CLI happened to work, the tests
didn't). The list is `by lazy` now.

## Verification

- `./gradlew :engine:test`: `DeclaredTypesTest` (signature, the three generated files, partly
  declared classes, nested type parameters, per-node graph types, unchanged behaviour without
  declared types).
- `cd engine-standalone && ./gradlew test`: GuessGame regenerates byte for byte with its real types,
  `realPortTypesComeFromTheClass`, `typesWrittenWithImportsReadFullyQualified`, the MCP `parse`
  output shows real port types.
- `demo/GuessGameDemo`: `./gradlew test` (plays to a win, scripted player).
- `./gradlew :plugin:test` (the UAST adapter, unchanged behaviour).
- `viewer/examples/` regenerated; checked in a browser with Playwright.

## Limits

- A port declared with anything but `Action` or `ActionBase` reads, but `record`, `replay` and `generate`
  with `write` refuse the class: the code they write passes `Action`s.
- Inside a `when` arm the subject is shown with the `when`'s type (`Comparison`), not the arm's
  smart-cast case (`TooLow`).
- The declared types are trusted: if the body contradicts them, the compiler (the edit hook's first
  check) says so, not the engine.
- The engine changed, so the version is 0.1.2 (`engine-standalone/build.gradle.kts`,
  `claude-plugin/scripts/engine-version`, `plugin.json`); tag `engine-v0.1.2` goes out after merge.
