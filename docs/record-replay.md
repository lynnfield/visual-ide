# Record and replay at T-functions (M5)

M5 of the Claude plugin roadmap: record a real run of an `Action` class at its ports, place it on the
flow, and replay it in a test. The positioning's claim is that replay "comes almost free" once every
effect is a port; this is where that gets checked. State restore (the 2026-11-16 brainstorm) is a
later use of the same journal and is out of scope here.

Built as stacked steps:

1. **Journal + trace** (this doc's first part): the `visual-ide.journal` format, `RunTrace` in the
   engine, the `trace_run` MCP tool.
2. **Recorder**: a generated `<Name>Recording.kt` in the project's tests writes journals; no runtime
   library.
3. **Run view**: `show_flow` lights up a recorded run's path, with the values at each T-function.
4. **Replay**: a generated test answers T-functions from a journal and asserts what they were shown;
   the `replay` skill; the planted-bug demo.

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
- `demo/GuessGameDemo/journals/win.journal.json` is a three-guess win (50, 25, 42).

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

## Limits

- Input checks compare `toString()` texts, and only where the walk can compute the input (a port's
  output, a `Ref` to one, a pair of those). A value built by `Construct` has no text, so it isn't
  checked.
- A branch on a value that didn't come from a port (nothing recorded it) can't be decided: that is a
  divergence with a reason, not a guess. Every `when` GuessGame-shaped code writes switches on a port
  result.
- A loop that goes round 1000 times without calling a port is reported, not walked forever.
- The engine's model passes the previous step to a port call whatever argument the code writes
  (`docs/claude-plugin.md`); the hook flags code where they differ, and so would the trace.
