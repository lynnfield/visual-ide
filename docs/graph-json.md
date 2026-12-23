# Graph JSON (`visual-ide.graph`, version 1)

What the engine hands to anything that draws a flow outside an IDE: the standalone viewer
(`viewer/`, `docs/viewer.md`), M4's `show_flow` MCP App, later a WebXR scene. Produced by
`FlowGraph`/`GraphJson` in `engine/` (`com.genovich.visualide.graph`) and printed by
`visual-ide-engine --graph <gradle project dir>`. `viewer/examples/guess-game.graph.json` is the real
output for `demo/GuessGameDemo`.

## Shape

```jsonc
{
  "format": "visual-ide.graph",
  "version": 1,
  "definitions": [ {
    "name": "GuessGame",
    "file": "src/main/kotlin/specimen/GuessGame.kt",   // relative to the project, or null
    "drifted": false,          // @Diagram checksum doesn't match: the body was hand-edited
    "error": null,             // why the body didn't parse (then root is null)
                               // "leaf": true, only on a class with no ports (error says so)
    "typeParameters": [],      // the class's own; ["Input", "T1", …] when it leaves types open
    "inputType": "kotlin.Int", "outputType": "kotlin.Unit",
    "ports": [ { "name": "askGuess", "inputType": "kotlin.Int", "outputType": "kotlin.Int",
                 "tFunction": true, "default": "Show" } ],
    "root": "0",
    "nodes": [ { "id": "0.0.1", "kind": "Tuple", "label": "pair", "parent": "0.0",
                 "slot": "step 2", "children": ["0.0.1.0", "0.0.1.1"],
                 "attrs": { "inputType": "kotlin.Int",
                            "outputType": "kotlin.Pair<kotlin.Int, kotlin.Int>" } } ],
    "edges": [ { "from": "0.0.0", "to": "0.0.1", "kind": "flow", "label": null },
               { "from": "0", "to": "0.0.1.0", "kind": "value", "label": "state" } ],
    "code": { "function": "…", "assembly": "…", "uiStateFlow": "…" }
  } ],
  "palette": { "scopes": ["com.genovich.components.whileActive"],
               "loops": ["com.genovich.components.updateLoopUntil"],
               "endlessLoops": ["com.genovich.components.updateLoop"],
               "races": ["com.genovich.components.parallel"] },
  "wiring": [ { "definition": "Shop", "file": "app/src/wasmJsMain/kotlin/main.kt", "line": 12,
                "ports": { "createItem": 1 }, "via": { "createItem": "remember" } },
              { "definition": "Form", "file": "…", "line": 14, "ports": {} } ]
}
```

## Rules

- **A compound graph, no coordinates.** Nodes are a flat list; `parent` and the ordered `children`
  give the nesting, `slot` the role in the parent (`step 2`, `case specimen.TooLow`, `first`,
  `second`, `body`, `step`). Layout belongs to the renderer, so the same JSON serves a 2D page and a
  3D scene (the project's VR goal).
- **Ids are structural paths** from the body root: `0`, `0.0`, `0.0.3.2`. The same code always gives
  the same ids, so a viewer keeps its selection and folds across reloads, and an edit can name its
  target (`docs/viewer.md`, "Editing"). An edit that inserts a step renumbers its later siblings;
  that is acceptable while ids are only used within one graph version.
- **Types** are Kotlin source text, classes fully qualified and type parameters bare
  (`kotlin.Pair<kotlin.Int, T1>`), so the same class gives the same JSON with or without imports.
  The definition's, the ports' and every node's `inputType`/`outputType` attrs (all kinds but
  `Todo`) come from the class's declared types where it has them and from structural inference
  where it leaves them open (`docs/port-types.md`). A renderer shortens them for display.
- **Kinds** are the engine's nodes: `Action`, `Passing`, `Tuple`, `Ref`, `Branch`, `ScopeCall`,
  `StateLoop`, `EndlessLoop`, `Race`, `Construct`, `Copy`, `Project`, `Literal`, plus `Todo` for an empty branch arm or race branch. `attrs` are strings:
  - `Action`: `port`, `tFunction` (`"true"`/`"false"`).
  - `Ref`: `name`, `source` (id of the node that binds the name, or `"input"` for the definition's own
    input).
  - `Branch`: `case0…caseN` (sealed case FQNs), `binds` (`branch`).
  - `ScopeCall`: `fqName`, `returns` (`Nothing` or `BlockResult`).
  - `StateLoop`: `fqName`, `again`, `exit` (the case constructors' FQNs), `binds` (`state`).
  - `EndlessLoop`: `fqName`, `binds` (`state`); its child's slot is `step`.
  - `Race`: `fqName`, and `binds` (the branch lambdas' parameter names, comma-separated) when any
    is named; its children's slots are `branch 1…N`.
  - `Project`: `property`.
  - `Copy`: `fields` (the replaced fields' names, comma-separated); its children's slots are `source`,
    the value copied, then each field's name.
  - `Literal`: `text` (a constant: `kotlin.Unit`, `42`, `"text"`); its label shows `Unit` for `kotlin.Unit`.
  - `Passing`: `names` (comma-separated, one per step) only when the code named a step itself
    (`val next = …`); `binds` on a loop or branch is the code's own name for its state or subject.
  - `Construct`: `fqName`, and `role` (`again`/`exit`) plus `loop` (the loop's id) inside a loop.
    Built from several values (`ArticleState(post, favorite)`), its children are those values'
    nodes, slots `argument 1`, `argument 2`, …
- **Edges**: `flow` joins consecutive steps of a sequence (a step's result is the next one's input);
  `value` goes from the node that binds a name (a step, the loop for `state`, the branch for
  `branch`, `"input"`) to the `Ref` that reads it, labelled with the name. Nesting is not an edge.
- **T-functions** are marked twice on purpose: on the port (`tFunction`, `default`) and on every
  `Action` that calls it, so a renderer can draw the boundary without joining tables.
- **Safe to inline in HTML**: `GraphJson` escapes `<` as `<`, so the JSON can sit inside a
  `<script>` element as is.
- **Wiring** (only when some was read): which flow each port runs, as the code that builds the app has
  it. An entry is one flow as it is built in one place, so a definition wired in two places has two. Its
  `ports` name only the ports known to run another flow, each with that flow's index in the list; the
  list has no cycles. `via` names what a port gets its flow inside of, when it isn't passed as it is (an
  adapter lambda's `Adapter { … }`, a decorator class). See [below](#where-the-wiring-comes-from).
- **Diff** (only in a `flow_diff` graph): an added or changed node has `attrs.diff` (`added`,
  `changed`), and the definition a `diff` object: `status`, `signature` (`[before, after]` or null),
  `ports` (`name`, `status`, `before`, `after`) and `nodes` (`status`, `id`, `oldId`, `kind`,
  `label`, `parent`, `details`); removed nodes are only there, with their old id and the new id of
  the parent they left. See `docs/flow-diff.md`.
- **Run** (only in a `trace_run` graph, M5): the definition gets a `run` object: `definition`,
  `status` (`finished`, `stopped`, `diverged`), `stoppedAt` (node id or null), `divergence`
  (`node`, `call`, `reason`, or null), `visits` (node id → how many times it ran; absent ids never
  ran) and `calls` (`index`, `node`, `port`, `tFunction`, `input` and `output` as text, `output`
  null when the call didn't return). See `docs/record-replay.md`.
- **Versioning**: additive changes (new attrs, kinds, keys) keep `version: 1`; a viewer ignores what
  it doesn't know and draws an unknown kind as a plain box. A breaking change bumps `version`.

## Where the wiring comes from

`WiringReader` (`engine-standalone/`) reads the expressions that build flows,
`ManageItems(createItem = CreateItem(…))`, in every source file, and also in the source folders of
Multiplatform targets the engine can't open (`WIRING` in the init script): a wasmJs app usually wires
itself in `wasmJsMain`. Only syntax and names are used, because nothing resolves there.

It follows named and positional arguments and defaults, a flow's own wiring function
(`fun CreateItem(…) = CreateItem(…) to state`), typealiases, local and top-level `val`s and functions,
destructured `Pair`s (the flow comes first), `::invoke`, and a lambda or an anonymous `Action` ending in a
call to a flow. A port handed the library's `Show(…)` along any of these is a T-function: that sets the
port's `tFunction`, not an entry here (`docs/port-types.md`).
Something that isn't a flow counts as running the one it is handed only if that is the one piece of code
it takes; `via` then names it.

Left out rather than guessed: a flow chosen by an `if` or `when`, one read from another object's
property (`graph.signIn`), one from a dependency injection framework, and anything handed several flows.
Two flow classes with the same simple name aren't told apart.
