# The standalone flow viewer

`viewer/visual-ide-viewer.html` is one self-contained page (inline CSS and JS, no network, no
libraries, ~40 KB) that draws a Visual IDE flow from the engine's graph JSON (`docs/graph-json.md`).
It is how Claude, or anything else that can show a web page, shows the logic diagram without an IDE,
and it is the foundation of M4's `show_flow` view: M4 adds real port types and flow diffs to the JSON
and to this page, not a second renderer.

## What it shows

- The definition as nested boxes, **left to right** by default: a sequence runs its steps across
  with arrows, a `when` fans out into one row per case, a loop or scope frames its body (a loop gets
  a dashed "again" arrow under it, back to the start), a pair stacks its two values. Entry
  (`input: Input`) and exit (`→ T3`) pills bracket it. "Top to bottom" (or `d`) switches to the
  transposed layout; the choice is remembered in the browser when storage is available.
- **T-functions**, the points where the logic hands control to the outside world, are the visual
  anchor: orange boxes with a `T` gate and an "outside" tag, listed with a badge in the ports panel.
  "T-functions only" dims everything else; a folded box that hides T-functions still shows how many.
- Loop endings: `↻` again (blue) and `⏏` exit (green) on the `Construct`s that end a loop step.
- Values: a `Ref` (dashed purple pill) links to what it reads on hover or selection, or all links at
  once with "Value links".
- **Types**: every port call shows what goes in and comes out under its name (`Pair<Int, Int> →
  Comparison`), packages dropped; the inspector, the ports panel and a hover tooltip give them in
  full. They are the class's own declared types where it has them (`docs/port-types.md`).
- **Changes** (a `flow_diff` graph): added boxes get a teal outline, changed ones amber, and the side
  panel lists every change with a link to its box; removed steps are listed with the box they left.
- **A recorded run** (a `trace_run` graph, M5, `docs/record-replay.md`): each step that ran says how
  often (`×3`), steps that never ran fade, the step where the run diverged gets a red outline (where
  it stopped waiting, a dashed blue one), and the side panel lists every recorded call (port, input
  → output, T-functions marked) with a link to its box; a selected step lists its own calls.
- **Nested flows**: a call that runs another flow has a `+`. It unfolds that flow in place, at any depth;
  `−` folds it back (a double-click or `u` does both). "Unfold calls" opens every call below the shown
  flow, so a whole app reads as one diagram. A folded call says how many T-function calls it hides
  (`3×T`). Which flow a call runs comes from the graph's `wiring` (`docs/graph-json.md`), and the side
  panel gives the file and line that wires it. A flow wired differently in different places (a generic
  `Form`) lists each: inside an unfolded caller there is only that caller's. Where no wiring was read, a
  port with the name of a flow (`signIn` and `SignIn`) is taken to run it, and the panel says it's a guess.
- **In a conversation** (a page up to 900 px wide): the flow runs top to bottom and takes the whole width,
  because left to right it shrinks until nobody can read it. The side panel is behind "Details" (`i`) and
  opens when a box is clicked. Where the host offers it (`availableDisplayModes`), "Full screen" asks for
  the whole window (`ui/request-display-mode`). A direction the user picked is kept at any width.
- **A whole app**: more than eight definitions become one list (flows, unreadable ones, leaves) instead
  of a row of tabs, and the viewer opens on a flow that runs others and that none runs. The ports panel
  links to the flow each port runs, and a flow lists what runs it.
- Inspector: click a node for its kind, id, slot, its input → output type, attributes and links (parent, what a
  `Ref` reads, who reads a step). With nothing selected: file, signature, drift and parse errors,
  ports, the generated Kotlin (function, assembly, UI state flow), and the classpath's palette.
- Pan (drag, two-finger scroll), zoom (wheel, pinch, `+`/`-`), fit (`f`), fold a box (double-click),
  `t` and `v` toggle the two filters, `d` the direction, `Esc` deselects. Light and dark follow the system.

## What it accepts

The page has an empty `<script type="application/json" id="visual-ide-graph">` slot and four other
ways in; all take the whole graph object (or `{ "graph": … }`, or a single definition):

| Channel | Use |
|---|---|
| Embedded JSON in the slot | A file that opens anywhere: a Claude artifact, an attachment, a static host. `node viewer/embed.mjs graph.json out.html` fills it. |
| MCP Apps (`ui/initialize`, then `ui/notifications/tool-result`) | M4's `show_flow`: the graph is the tool result's `structuredContent` (or JSON text content). The page sends `ui/initialize` when framed, then `ui/notifications/initialized` and `size-changed`. |
| `postMessage({ type: "visual-ide.graph", graph })` | Any embedding page (a docs site, a future VS Code webview). |
| `window.VisualIde.load(graph)` | Scripts on the same page; also `select(id)`, `onSelect(callback)`, `graph`. |
| Drop, **Open…**, or paste | A person with a `.graph.json` from `visual-ide-engine --graph`. |

Loading a new graph for the same definition keeps the selection, folds and unfolded calls (ids are structural), so a
host can push a fresh graph after every edit Claude makes.

Out of the page: `visual-ide.select` (`{ type, definition, node }`) to the parent frame and to
`onSelect` listeners whenever the selection changes. For a step inside an unfolded call, both
name the inner flow and its own node, and `path` is the id on this diagram (`0.2/0.1`: the call's id, a
slash, the id inside). It is the first outgoing message, for "ask
Claude about this node" later; nothing consumes it yet.

## How it gets into Claude

- **As an artifact** (works today, in claude.ai and the apps): `visual-ide-engine --graph <dir>` →
  `node viewer/embed.mjs` → publish the HTML. `viewer/examples/guess-game.html` is GuessGame built
  this way.
- **As an MCP App** (M4, done): the plugin's MCP server serves the page as the `ui://visual-ide/flow`
  resource (`text/html;profile=mcp-app`, the same bytes as `visual-ide-viewer.html`, empty slot) and
  `show_flow` points at it with `_meta.ui.resourceUri`, returning the graph as `structuredContent`.
  Hosts without MCP Apps get the file `show_flow` also writes. Checked against a stub host (the
  page's `ui/initialize` → `initialized` → `tool-result` round trip, drawn with Playwright); not yet
  in a real host.
- **Anywhere else**: it's a static file; open it in a browser.

## Editing: not in v1

v1 is a viewer. The pivot made the code the source of truth and Claude its author, and dropped
canvas editing (plan D16/D11), so the page doesn't change the flow. It's built so editing can be
added without a new model:

- Ids are structural paths, so an edit can name its target (`{ op: "replace", definition, at: "0.0.3", node }`,
  `insertStep`, `removeStep`, `toggleTFunction`).
- Edits would go out like `visual-ide.select` does (postMessage, or the MCP Apps `tools/call` to a
  plugin tool), and the engine would apply them to the code and send back a new graph. The page never
  owns state that the code doesn't.

Decided 2026-12-15 (Vladimir): viewer now, edits later, as change messages back to Claude.

## VR

Nothing in the JSON is 2D: nodes nest, edges are typed, there are no coordinates. A WebXR renderer
reads the same graph and lays it out in 3D (nested boxes become nested volumes, case columns a ring).
The page's layout code is the part that would be swapped, not the model.

## Known limits

- A recorded run is of one flow: inside an unfolded call its steps show no counts.
- Layout is a fixed nested-box layout; very wide `when`s get wide. No minimap yet.
- Only port calls draw their types on the box; every node has them in the inspector. Edges aren't
  labelled with the value that flows along them.
- The generated code shown is what the engine would generate, which is what the file holds when it
  hasn't drifted.
- No automated browser test in CI yet; it was checked with Playwright by hand (rendering, selection,
  folding, dark mode, and the MCP Apps handshake against a stub host).
