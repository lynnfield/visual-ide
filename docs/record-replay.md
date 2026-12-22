# Record and replay at T-functions (M5)

M5 of the Claude plugin roadmap: record a real run of an `Action` class at its ports, place it on the
flow, and replay it in a test. The positioning's claim is that replay "comes almost free" once every
effect is a port; this is where that gets checked. State restore (the 2026-11-16 brainstorm) is a
later use of the same journal and is out of scope here.

Built as stacked steps:

1. **Journal + trace**: the `visual-ide.journal` format, `RunTrace` in the engine, the `trace_run`
   MCP tool.
2. **Recorder**: the `record` tool writes a generated `RunJournal.kt` and `<Name>Recording.kt` into
   the project's tests, which write journals; no runtime library.
3. **Run view**: `trace_run` is an MCP App too: the flow with the run on it (how often each step
   ran, what never ran, the divergence), and `build/visual-ide/run.html`.
4. **Replay**: `replay` writes a test that plays a journal back through the real code and fails
   at the first call that differs; the `replay` skill; the planted-bug demo. Engine 0.2.0.

## The idea: record port calls, derive the path

Nothing in the flow is instrumented. A journal holds the port calls of one run, in order, with what
went in and what came back. Everything between port calls is the flow's own code, which is the same
on every run, so the only thing that can send a run down a different path is a value a port
returned. The engine walks the flow graph the way the generated code runs it and takes each port's
result from the journal instead of calling it:

| Node | What the walk does |
| --- | --- |
| `Action` | The journal's next call must be to this port, with the input the walk computed (when it knows it); its recorded output is the step's value. |
| `Passing` | Steps in order, each one's value bound as `stepN`. |
| `Tuple` | Both sides; the pair prints like Kotlin's `Pair` (`(a, b)`), so it compares with a recorded input. |
| `Ref` | The value bound to the name (`input`, `stepN`, `state`, `branch`). |
| `Branch` | The arm whose case the recorded value is an instance of (its runtime class or one of its recorded supertypes). |
| `StateLoop` | Round again on the `again` case, return the `exit` case's value. |
| `ScopeCall` | Once, or forever for one that never returns (`whileActive`) until the journal runs out. |
| `Construct` | Remembers which case it built, for the loop. |
| `Copy` | The source, then each new field value in order; the copy itself has no text, so it isn't compared. |

So every recorded call lands on the node that made it (its structural id, `docs/graph-json.md`) with
no call-site key in the journal, and the recorder needs to know nothing about the flow.

### How a trace ends

- **Finished**: the flow returned after exactly the recorded calls.
- **Stopped**: the recording ends while the flow waits at a port: the run was cancelled there (a
  player who never answered) or the port threw. `stoppedAt` is that node.
- **Diverged**: the flow would do something the recording doesn't show: call another port, pass a
  different input, take an arm none of the cases match (`else -> TODO`), keep going after a finished
  run, or return while the recording goes on. `divergence` names the node and the recorded call.

Divergence is the useful one. Walking an old journal over changed code shows the first call the new
code makes differently, at the node where it happens: swap `state.to(step1)` for `step1.to(state)`
in GuessGame and the demo's winning run diverges at `0.0.2`, "`compare` gets (50, 42) here, the
recording has (42, 50)" (`McpServerTest`).

## Journal format (`visual-ide.journal`, version 1)

```jsonc
{
  "format": "visual-ide.journal",
  "version": 1,
  "definition": "specimen.GuessGame",              // the class, fully qualified
  "input":  { "type": "kotlin.Int", "text": "42", "kotlin": "42" },   // what invoke() got
  "output": { "type": "kotlin.Unit", "text": "kotlin.Unit", "kotlin": "kotlin.Unit" },  // null: didn't finish
  "calls": [
    { "port": "askGuess", "input": { … }, "output": { "type": "kotlin.Int", "text": "50", "kotlin": "50" } },
    { "port": "compare",  "input": { "type": "kotlin.Pair", "text": "(42, 50)", … },
      "output": { "type": "specimen.TooHigh", "text": "TooHigh",
                  "supertypes": ["specimen.Comparison"], "kotlin": "specimen.TooHigh" } },
    { "port": "askGuess", "input": { … }, "output": null }    // waiting when the run stopped
  ]
}
```

- A **value** is opaque on purpose: `type` (runtime class, Kotlin-style FQN; null for `null`), `text`
  (`toString()`), `supertypes` (for branch matching against a sealed parent) and `kotlin` (an
  expression that rebuilds it, when the recorder can write one; replay uses it). The engine never
  needs the value itself.
- A call's `output` is null when it didn't return; `error` holds `Class: message` when it threw.
- Ports only, in call order. A port called from several places (GuessGame's `showResult`, once per
  arm) needs no call-site key: the walk knows which arm it is in.
- `demo/GuessGameDemo/journals/win.journal.json` is a three-guess win (50, 25, 42), recorded by
  the demo's `GuessGameRecordingTest`.

## The recorder (step 2)

No library to depend on, in keeping with the palette decision (no hardcoded library, no runtime):
the MCP tool **`record`** (`class`, optional `test_dir`) writes two generated files into the
project's tests, in the class's package (`src/main/…` → `src/test/…`, or the
JVM test folder in a [Multiplatform module](multiplatform.md#where-generated-tests-go)):

- **`RunJournal.kt`**, the same for every class (`engine/src/main/resources/visual-ide/RunJournal.kt.txt`):
  `port(name, action)` wraps a port so each call is logged when it starts (input) and filled in
  when it returns (output) or throws (error); a cancelled call stays without output, which is how
  a run cut while waiting at a T-function reads as **Stopped**. `run(action)` logs the invocation.
  `toJson()` / `writeTo(file)` write the journal by hand (no JSON library), one call per line.
  Values: `type` from `KClass.qualifiedName` (no kotlin-reflect needed), `supertypes` from the Java
  class hierarchy without `java.*`, `text` is `toString()` except the default `Class@hash`, which
  becomes the simple name so object cases record the same on every run, and `kotlin` for
  primitives, strings, `Unit`, objects, enums, and `Pair`/`Triple`/`List` of those.
- **`<Name>Recording.kt`** (`Recording.generate`): `<Name>Assembly`'s parameters and defaults
  (`ActionDefinition.assemblyParameters`, shared with the assembly generator) after a `journal`
  parameter, every port passed through `journal.port("name", …)` and the result through
  `journal.run(…)`. A test swaps `<Name>Assembly(…)` for `<Name>Recording(journal = …, …)`.

```kotlin
val journal = RunJournal("specimen.GuessGame")
val game = GuessGameRecording(journal = journal, uiStateFlow = ui, compare = …)
try { withTimeout(5_000) { game(42) } }
finally { journal.writeTo(File("build/visual-ide/journals/win.journal.json")) }
```

`demo/GuessGameDemo` holds both generated files (an engine test and `McpServerTest` check they are
what the engine writes, byte for byte) and `GuessGameRecordingTest`, which plays the scripted win
through the recorder and compares the journal with `journals/win.journal.json`. CI runs it, so the
committed journal is always a real recording, and `McpServerTest` traces that same file.

## Where it lives

- `engine/…/run/Journal.kt`: the journal model.
- `engine/…/run/RunTrace.kt`: the walk over a `FlowGraph.Definition` (the same graph and node ids
  every viewer gets), and `format()`, the agent-facing report. `engine/src/test/…/RunTraceTest.kt`.
- `engine-standalone/…/JournalJson.kt`: reads the JSON (the engine itself has no JSON parser).
- MCP tool **`trace_run`** (`journal`, optional `path`): the report, e.g.

  ```
  Run of specimen.GuessGame: 9 recorded call(s) placed on the flow
    #0 0.0.0 askGuess [T]: 42 -> 50
    #1 0.0.2 compare: (42, 50) -> TooHigh
    #2 0.0.3.1.0 showResult [T]: TooHigh -> kotlin.Unit
    …
  Finished: the flow returned after exactly the recorded calls.
  ```

## The run view (step 3)

`trace_run` returns the project's graph with the traced definition first and a `run` object on it
(`docs/graph-json.md`), as `structuredContent` for the MCP App (`ui://visual-ide/flow`, the same
viewer as `show_flow` and `flow_diff`) and as `<project>/build/visual-ide/run.html` for hosts
without MCP Apps. The viewer (`docs/viewer.md`) puts `×n` on each step that ran, fades what never
ran (GuessGame's arms show which answers the player got), outlines the diverging step in red or
the step it stopped at in dashed blue, and lists the calls in the side panel, each linked to its
box. The planted bug above draws as: `askGuess` ran once, `compare` outlined red with the reason,
everything after it faded.

## Replay (step 4)

The MCP tool **`replay`** (`journal`, optional `name`, `test_dir`) writes
`<Name><Run>ReplayTest.kt` (run name from the file: `win.journal.json` → `GuessGameWinReplayTest`)
and refreshes `RunJournal.kt`, whose second class, `RunReplay`, plays a journal back:

- `replay.port("x")` is an `Action` that expects the recording's next call to be to `x`, with the
  same input text, and answers with the recorded output, rebuilt from the value's `kotlin` field;
  a value the recorder couldn't write becomes a `TODO("rebuild …")` the tool lists.
- `replay.check { <Name>Assembly(x = replay.port("x"), …)(input) }` runs the real class and then
  checks that every recorded call was made and the result's text matches. A call recorded without
  a result (the run stopped there) ends the replay as a pass, the way `trace_run` reads Stopped.
- A mismatch fails with `Replay of specimen.GuessGame: call #1: `compare` gets (50, 42), the
  recording has (42, 50)`: the same call and wording `trace_run` reports from the graph, found here
  by running the code.

Every port answers from the recording, the logic ports too, so the generated test needs nothing
but the class and its assembly, and checks the flow alone. The tool also traces the journal and says
up front whether the test will pass against the code as it is now.

**The planted-bug demo** (the talk's arc): record the win, `replay` it into
`GuessGameWinReplayTest` (in the demo, green in CI), plant `step1.to(state)` in `GuessGame`, and the
test fails with the line above; `trace_run` draws the same divergence at `0.0.2` with everything
after it faded. Revert the plant and both are green again. Checked by hand on a copy of the demo,
and by `McpServerTest` (the tool's verdict before and after the plant).

The `replay` skill (`claude-plugin/skills/replay/`) gives the agent the order: `check`, `record`,
a test that records the run (scripted player, journal written in a `finally`), `trace_run`,
`replay`, then fix and prove, and what each divergence message means.

## On a hand-written app (M6, JetNews)

`record` and `replay` first assumed generated wiring (`<Name>Assembly`). JetNews wires its classes
by hand, so a class with no `<Name>Assembly.kt` next to it is now recorded and replayed through its
own constructor (every port a parameter). The replay test takes the `@Test` the project's tests
already import (`org.junit.Test` there). The recorder rebuilds sets, maps and public data classes
(`TopicSelection("Topics-Android-Kotlin", true)`) too, so a JetNews replay has no `TODO`s.

`ShowInterests` in `lynnfield/compose-samples` (PR 5): `ShowInterestsRecordingTest` records a user
selecting two topics and deselecting one (11 calls, stopped at the screen),
`ShowInterestsSelectTopicsReplayTest` is the generated replay. Planting "forgot to store the
selection" (`selectTopic` dropped) fails the replay with `call #2: the code calls
`getSelectedTopics`, the recording has `selectTopic`` and `trace_run` diverges at the same call.
The first trace diverged at call #0 for no reason: `getSelectedTopics(Unit)` read as "the value
flowing in", which is why constants are now `Literal` steps.

### Races

A race (`parallel`) runs its branches side by side, so their calls interleave in a journal (logged as
they start), and a losing branch's call was cancelled: it has no result, like a stop. `RunTrace`
walks each branch as its own coroutine (the walk is a `sequence`): a port call waits, the race waits
for any of its branches' ports at once, and the journal's next call resumes the branch it belongs to.
A call without a result parks its branch; when every branch is parked the run has stopped there.
Once a branch wins, the calls the losers had already started (later in the journal, no result) are
placed before the race moves on. In the replay, a call without a result waits to be cancelled unless
it is the recording's last call, which ends the run with an exception that isn't a cancellation, so
it ends a race too and not only its branch.

JetNews's Home (`ShowHome`, PR 5): `ShowHomeRecordingTest` bookmarks a post, opens another and closes
it, then pulls to refresh, 16 calls across the three branches; `ShowHomeBookmarkOpenRefreshReplayTest`
replays it. Planting "keep the old posts after a refresh" fails the replay at call #13 (`showHome` gets
the old posts) and the trace at #14 (`openArticle` gets the old posts: `showHome`'s `HomeState` is
built by the flow, see the first limit).

## Limits

- Input checks compare `toString()` texts, and only where the walk can compute the input (a port's
  output, a `Ref` to one, a pair of those). A value built by `Construct` has no text, so it isn't
  checked.
- A branch on a value that didn't come from a port (nothing recorded it) can't be decided: that is a
  divergence with a reason, not a guess. Every `when` GuessGame-shaped code writes switches on a port
  result.
- A loop that goes round 1000 times without calling a port is reported, not walked forever.
- A recording of a buggy run records the bug: its replay pins the buggy behaviour down, and only
  turns into the fix's test once it is re-recorded after the fix or its expected calls are edited
  (the skill says so).
- Replay answers every port, so it checks the flow, not the ports' own implementations.
- A value built by `Construct` from several values (`HomeState(p, favorites)`) has no text either, so
  the trace checks the next port whose input it knows, and can name a later call than the replay.
