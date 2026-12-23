---
name: functions-based
description: Write or change functions-based Kotlin, where logic is Action classes from com.genovich.components and every UI or outside-world interaction is a T-function port. Use when editing a class extending com.genovich.components.Action, its <Name>Assembly or <Name>UiStateFlow, or when asked to build a feature in this architecture, so the Visual IDE engine can read the code as a flow diagram.
---

# Functions-based Kotlin

The app's logic is the core, and everything else is built around it. Every logic step is a
function, and functions combine into bigger functions. Every interaction with the outside world (a
screen, the network, a sensor) is a **T-function**: it blocks the flow, hands its input plus a
callback to something outside, and the flow continues when that outside part answers.

In code, a function is an `Action<In, Out>` from `com.genovich.components` (a `suspend (In) -> Out`
object). A composite `Action` takes the `Action`s it uses as constructor parameters, its **ports**,
and composes them in `invoke`. The Visual IDE engine reads `invoke` as a flow diagram, so the body
has to follow a small grammar. Anything outside it doesn't parse, and the edit hook tells you where.

## The files of one feature

Taking `GuessGame` (the reference specimen) as the example, in one package:

| File | What it holds |
|---|---|
| `Comparison.kt` | Domain types. A choice is a `sealed interface` whose cases are top-level `object`s or classes. |
| `GuessGame.kt` | The `Action` class: ports in the constructor, the flow in `invoke`. |
| `GuessGameAssembly.kt` | `fun GuessGameAssembly(...)`: wires the ports. A T-function port defaults to `Show(uiStateFlow.<port>Flow)`. |
| `GuessGameUiStateFlow.kt` | One `MutableStateFlow<UiState<In, Out>?>` per T-function, plus a `screen` flow: what the UI renders. |

Write the domain types and the `Action` class yourself, then let the `generate` tool write the
assembly and the UI-state flow (see "Workflow").

## The shape of `invoke`

```kotlin
class GuessGame(
    val askGuess: Action<Int, Int>,
    val compare: Action<Pair<Int, Int>, Comparison>,
    val showResult: Action<Comparison, Unit>,
) : Action<Int, Unit>() {
    override suspend operator fun invoke(input: Int): Unit =
        updateLoopUntil(input) { state ->
            run {
                val step1 = askGuess(state)
                val step2 = state.to(step1)
                val step3 = compare(step2)
                val step4 = when (val branch = step3) {
                    is TooLow -> run {
                        val step1 = showResult(branch)
                        val step2 = state
                        val step3 = OneOf.First(step2)
                        step3
                    }
                    is TooHigh -> run {
                        val step1 = showResult(branch)
                        val step2 = state
                        val step3 = OneOf.First(step2)
                        step3
                    }
                    is Correct -> run {
                        val step1 = showResult(branch)
                        val step2 = OneOf.Second(step1)
                        step2
                    }
                    else -> TODO("implement body")
                }
                step4
            }
        }
}
```

`invoke` is an expression body (`= ...`) built only from these nodes:

1. **Port call**: `port(x)` where `port` is a constructor `val` of type `Action<In, Out>`.
2. **Sequence**: `run { val step1 = ...; val step2 = ...; step2 }`. Every statement but the last is a
   `val`, and the block ends with the name of its last `val`. No bare statements, no `return`.
3. **Implicit input**: a step's input is the previous step's value. The first step of a block reads
   the enclosing input: `input` at the top of `invoke`, `state` inside a loop step, `branch` inside
   a `when` arm. A port call, a constructor, a loop's initial value and a `when` subject must pass
   exactly that value. To feed an earlier value, re-read it as a step of its own (`val step2 = state`)
   and pass that.
4. **Ref**: `val stepN = name` re-reads a value already in scope (`state`, `branch`, `input`, an
   earlier step).
5. **Pair**: `a.to(b)`, a dot call. Never infix `a to b`.
6. **Branch**: `when (val branch = previous) { is CaseA -> ...; is CaseB -> ...; else -> TODO("implement body") }`
   over a sealed type, one `is` check per arm. The generated form binds `branch` and ends with
   `else -> TODO(...)`; `when (val loaded = load(x))`, `when (next)` and arms that are blocks of
   steps read the same.
7. **Construct**: a one-argument constructor call such as `OneOf.First(x)`.
   **Copy**: `form.copy(link = editLink(form.link))` on a data class, every field named. A new value
   may be a name, a property, a constant or a port call, as here.
8. **Library nodes** (call the `palette` tool for what the classpath offers):
   - `updateLoopUntil(previous) { state -> ... }`: a loop with state. The step lambda's parameter is
     `state` as generated (any name reads), its body one expression or a block of steps, and each step ends in
     `OneOf.First(nextState)` to loop again or `OneOf.Second(result)` to exit.
   - `whileActive { ... }`: repeats its block until the coroutine is cancelled.
   - `updateLoop(previous) { state -> ... }`: a loop that never returns; whatever the step returns
     is the next `state`. A step that ignores the state may leave the parameter out.
   - `parallel(previous, { ... }, { ... }, ...)`: a race. Every branch gets the same input, the
     first to finish wins and the others are cancelled (a screen waiting for one of several user
     actions). Each branch is one expression or a block; name its parameter freely or use `it`.

Nested calls read as steps: `f(g(x))` is `g`, then `f`, and `show(loaded.first)` reads the
property, then calls `show`. A port call the flow can't place, inside a constructor with several
arguments or an operator (`ArticleState(post, post.id in getFavorites(Unit))`), is reported: bind it
as a step of its own and build the value in a port.

Write the ports and the class with their real types, as above: the engine reads them from the
class and keeps them in everything it generates and in the flow the user reviews (each box shows
what goes in and comes out). Type parameters still work (`class GuessGame<Input, T1>(...)`, also
partly), but a flow of `T1`, `T2` says nothing to a reviewer.

Not in the shape: `if`, operators (`==`, `+`, `!`), property access (`x.name`), method calls on
values (except `copy`), literals, lambdas other than the ones above, `try`. Each of those is logic, so it goes into
a port: a small `Action` of its own (a pure function is an `Action` too), passed in through the
constructor and wired in the assembly. Imports are fine (`updateLoopUntil(...)` reads the same as
`com.genovich.components.updateLoopUntil(...)`), and backticks and `@Node`/`@Diagram` are optional.

## T-functions

A port is a T-function when the assembly gives it a default of
`com.genovich.components.Show(uiStateFlow.<port>Flow)`: calling it publishes a `UiState(input,
callback)` to the UI and suspends until the UI calls back. Ports without a default are plain
dependencies (pure logic, repositories, network) that the caller provides. Decide which ports are
T-functions and pass them to `generate`. In an app wired by hand, a port is one when the code that
builds the app hands it a `Show(…)`; the engine finds that by itself.

## Testing a flow: a scripted player answers the T-functions

A test plays the UI's part. The generated `<Name>UiStateFlow` has one `<port>Flow` per T-function, a
`MutableStateFlow<UiState<In, Out>?>`. While the flow waits in that port, the flow holds a
`com.genovich.components.UiState<In, Out>`, which is just two things: `input` (what the UI is asked
to show) and `action: (Out) -> Unit` (the callback; calling it answers the T-function and the flow
continues). So a test collects each T-function's flow and calls `action`. Wire the assembly with that
`UiStateFlow` and give the other ports plain `Action { ... }` lambdas:

```kotlin
@Test
fun scriptedPlayerWins() = runBlocking {
    val ui = GuessGameUiStateFlow()
    val game = GuessGameAssembly(
        uiStateFlow = ui,
        compare = Action { (secret, guess) ->
            when {
                guess < secret -> TooLow
                guess > secret -> TooHigh
                else -> Correct
            }
        },
    )
    val guesses = ArrayDeque(listOf(50, 25, 42))
    val shown = mutableListOf<Comparison>()

    val player = launch {
        // askGuess: Action<Int, Int>. Answer with the next scripted guess.
        launch { ui.askGuessFlow.filterNotNull().collect { it.action(guesses.removeFirst()) } }
        // showResult: Action<Comparison, Unit>. Record what is shown, then let the flow go on.
        launch { ui.showResultFlow.filterNotNull().collect { shown += it.input; it.action(Unit) } }
    }
    withTimeout(5_000) { game(42) }
    player.cancel()

    assertEquals(listOf(TooHigh, TooLow, Correct), shown)
}
```

Imports: `com.genovich.components.Action`, `kotlinx.coroutines.flow.filterNotNull`,
`kotlinx.coroutines.launch`, `kotlinx.coroutines.runBlocking`, `kotlinx.coroutines.withTimeout`.
When the class has type parameters, `<Name>UiStateFlow` takes the ones its T-function ports use, in
order, as `generate` printed them. Cancel the player at the end (its collectors never finish on their own),
and keep the `withTimeout`, so a flow stuck waiting on an unanswered port fails instead of hanging.
To check the order of screens rather than each port alone, collect `ui.screen` instead: its
`Screen.<Port>` case holds the `UiState` as `state.value`.

## Workflow

1. Write the domain types and the `Action` class in the shape above.
2. Every save runs the edit hook. If it reports problems, fix them: each one has a file, line and a
   hint. Compiler errors come first, since an unresolved call also fails the shape.
3. Call the `parse` tool to confirm the engine reads the flow you meant (ports, T-functions, outline).
4. Call `generate` with `class` and `t_functions` and `write: true` to write `<Name>Assembly.kt` and
   `<Name>UiStateFlow.kt` next to the class. It never rewrites the class file.
5. Build and run the project's tests (`./gradlew test`, or the project's own command).
6. Call `flow_diff` to see what your change did to the flow (against `HEAD`, or the branch's base
   with `base`), and say it in the summary: steps and ports added, removed or changed.
7. Call `show_flow` so the user can review the flow. Where the host shows MCP Apps the diagram
   appears in the conversation; otherwise give the user the HTML file it wrote. In a cloud session
   (claude.ai, a project chat) they can't open files on your machine: publish that file unchanged as a
   private artifact, or attach it to your reply. Publish later views to the same artifact.

## Recording a run

To reproduce a bug, prove a fix or explain what a run did, record its port calls and replay them:
the `replay` skill (`record`, `trace_run`, `replay`).

## Limits of this version

- A class extending `ActionBase` (`Action`'s parent, also through a type alias) is read as a flow. A
  class extending a `suspend` function type is not: keep that for code that only converts or stores data.
- A port may also be a `suspend (In) -> Out`, `suspend () -> Out`, or a type with a `suspend operator fun
  invoke`, but it takes one input: give a port that needs two values one input class. `record`,
  `replay` and `generate` with `write` need every port to be an `Action` or `ActionBase`.
- Only the grammar above is read. Code outside it is not wrong Kotlin, it just has no diagram.
- Android projects resolve through the Gradle init script; multi-module apps are untested.
- The engine runs on Java 21+. The launcher finds one by itself (`JAVA_HOME`, `java` on PATH,
  Gradle's own JDKs, the usual install places); if it reports that none was found, tell the user to
  install one or set `VISUAL_IDE_JAVA_HOME`, rather than working around the failing check.
