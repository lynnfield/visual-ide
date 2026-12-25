# The talk's demo

A guess-the-number game to show Visual IDE on, live or recorded. The talk's arc: Claude writes a
feature, the hook keeps it readable as a flow, a harmless-looking commit turns out to drop a call to
the outside world, and a recorded run proves the fix.

```bash
demo/talk/prepare                 # writes ~/guess-game-talk: live/, cleanup/, hint/
```

The copies live outside this repo on purpose: a Claude session started inside it would read
`CLAUDE.md`, which is about building Visual IDE, not about using it.

| Copy | Branch | What it is |
|---|---|---|
| `live/` | `main` | The game as it starts. Claude adds the hint feature here. |
| `cleanup/` | `cleanup` | One commit that adds docs and removes two "unused variables". Those lines were the calls to `showResult`, so a wrong guess gets no answer. It compiles, its test passes and the hook has nothing to say: only `flow_diff` against `main` and the recording in `journals/` show it. |
| `hint/` | `hint` | The hint feature, finished, in case the live run goes wrong. |

Each copy plays in a terminal, with 42 as the secret: `build/install/guess-game/bin/guess-game`.

## Where to run it

In the Claude desktop app, Code tab, as local sessions: one in `live/`, one in `cleanup/`, with
**Worktree** off (each copy already is one) and **Accept edits** on. The flow, the change and the run are
drawn in the conversation. Each copy's `.claude/settings.json` allows the plugin's tools, Gradle and the
read-only git commands, so no permission prompt interrupts the recording.

If the picture doesn't show up in the conversation, ask Claude for a link to the HTML file: it opens in
the app's Browser pane.

## What to ask

In `live/`:

1. `Show me the flow of GuessGame.`
2. `Give the player a hint after three wrong guesses. Wire it into Main and add a test.`
3. `What did that change in the flow?`
4. `Drop the compare port and compare the numbers with an if inside GuessGame.` The hook sends it back.

In `cleanup/`:

1. `Review the last commit as a flow, against main.`
2. `Trace journals/win.journal.json on the flow.`
3. `Turn that recording into a regression test, then fix the bug.`

After the third question in `live/`, click the `+` on `afterMiss`: the call unfolds and shows the new
T-function, the hint, inside it.

Each view is also an HTML file under `build/visual-ide/`: `flow.html` (the flow), `diff.html` (the
changes marked) and `run.html` (the recorded run). In a terminal, open that in a browser.

## The README's GIF

`make-gif` cuts clips out of the screen recording and speeds up the waiting:

```bash
demo/talk/make-gif talk.mov docs/images/claude-and-flow.gif 1:10-1:14 1:14-2:30x16 2:31-2:37
```

## Keeping it working

`stage/` is the starting project, `bug/` and `hint/` the files that differ. CI runs `prepare` and
checks all three copies. The `*Assembly.kt`, `*UiStateFlow.kt`, `RunJournal.kt` and `*Recording.kt`
files are the engine's output: after changing a class's ports, write them again with the `generate`
and `record` tools.
