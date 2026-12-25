# Visual IDE

**AI writes the functions. Visual IDE shows you what they do, and where they touch the world.**

Visual IDE is a [Claude Code](https://code.claude.com/docs) plugin for Kotlin. Claude writes your
app's logic as small functions that combine into bigger ones, a hook checks every edit, and you
review the result as a flow diagram read from the code itself.

![The flow of a guess-the-number game: ask for a guess, compare it, then show the result and either loop again or exit. Calls to the outside world are orange.](docs/images/guess-game-flow.png)

## Install

In Claude Code:

```
/plugin marketplace add lynnfield/visual-ide
/plugin install visual-ide@visual-ide
```

In the Claude desktop app, start a local session in the Code tab, click **+** next to the prompt box,
open the plugin browser (**Add plugins**, or **Plugins > Browse plugins**), add the marketplace
`lynnfield/visual-ide` and install **visual-ide**.

You need macOS or Linux and Java 21 or newer. The first session downloads the engine that reads your
code (about 85 MB, once). It runs on your machine.

## Try it

The repo has a small game to play with:

```bash
git clone https://github.com/lynnfield/visual-ide.git
cd visual-ide/demo/GuessGameDemo
claude
```

In the desktop app, start a local session in that `GuessGameDemo` folder instead of running `claude`.

1. Ask **"Show me the flow of GuessGame."** Claude draws the diagram above. In the Claude desktop app
   it appears in the conversation; in a terminal you get an HTML file to open in your browser.
2. Ask **"Give the player a hint after three wrong guesses."** The hook checks each edit, and sends
   Claude back to fix whatever it can't read as a flow.
3. Ask **"What did that change in the flow?"** You get the steps and calls that were added, removed or
   changed, instead of a line diff.

## The idea

An AI agent produces code faster than anyone can review it. A diff tells you which lines changed. It
doesn't tell you how the logic flows now, or that the code started calling something new.

Visual IDE relies on a way of writing apps, functions-based development, where the logic is the core
and everything else is built around it. It has two rules.

**1. Every step is a function, and functions combine into bigger functions.** A function is an
`Action<In, Out>`. The functions it uses are its constructor parameters, called ports:

```kotlin
class GuessGame(
    val askGuess: Action<Int, Int>,
    val compare: Action<Pair<Int, Int>, Comparison>,
    val showResult: Action<Comparison, Unit>,
) : Action<Int, Unit>() {
    override suspend operator fun invoke(input: Int): Unit =
        updateLoopUntil(input) { state ->
            val guess = askGuess(state)
            val pair = state.to(guess)
            val comparison = compare(pair)
            when (comparison) {
                is Correct -> {
                    val shown = showResult(comparison)
                    OneOf.Second(shown)      // exit the loop
                }
                is TooLow -> {
                    val shown = showResult(comparison)
                    val secret = state
                    OneOf.First(secret)      // go around again
                }
                is TooHigh -> {
                    val shown = showResult(comparison)
                    val secret = state
                    OneOf.First(secret)
                }
            }
        }
}
```

That is the whole game, and the diagram at the top is this class.

**2. Every interaction with the outside world is a T-function.** `askGuess` doesn't know about
screens. It blocks the flow and hands a package, its input and a callback, to something outside: a
UI, a test, a recording. When the outside calls back, the flow continues with the answer. In the
diagram these are the orange boxes marked **T**.

This gives you:

- **Effects you can see.** You can find every place the logic meets the user by looking for orange.
- **Tests without mocks of a UI.** A test plays the user by answering the T-functions.
- **Runs you can replay.** Record what went in and out of each port, and the same run can be repeated
  exactly.

## Catch a bug with a recorded run

Suppose an edit drops `showResult` when the guess is too high. The code still compiles. Replay a
recorded win against it, and the flow shows where the new code parts ways with the recording: it
asks for the next guess when it should have shown the result.

![The same flow with a recorded run drawn on it. The askGuess box is outlined in red, and the side panel says the flow calls askGuess where the recording has showResult.](docs/images/guess-game-diverged.png)

Ask Claude to **"record a run of GuessGame and turn it into a regression test"** to set this up. See
[record and replay](docs/record-replay.md).

## Use it in your project

Add the [components](https://github.com/lynnfield/components) library, which holds `Action`, the loops
and the T-function binding. It is on Maven Central. A complete `build.gradle.kts` for a Kotlin/JVM
project:

```kotlin
plugins {
    kotlin("jvm") version "2.2.21"
}

repositories {
    mavenCentral()
}

dependencies {
    val components = "0.2.0"
    implementation("com.genovich.components:action:$components")      // Action
    implementation("com.genovich.components:uistate:$components")     // T-functions: Show, UiState
    implementation("com.genovich.components:combine:$components")     // used by the generated UI state
    implementation("com.genovich.components:update-loop:$components") // loops
    implementation("com.genovich.components:one-of:$components")      // loop again or exit
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
```

Then describe a feature and say which parts talk to the outside world:

> Write a guess-the-number game the functions-based way. Asking for a guess and showing the result
> talk to the outside world. Add a test where a scripted player wins.

Claude writes the function and its test, and generates the wiring and the state your UI renders.

To review a branch or a pull request as a flow, run `/visual-ide:review-flow`.

## What works today

- **Kotlin with Gradle**: JVM projects, single-module Android apps, and Kotlin Multiplatform modules
  that have a JVM target. [What isn't read](docs/multiplatform.md#limits).
- **A real app**: [JetNews](https://github.com/lynnfield/compose-samples/tree/functions-based),
  Google's Compose sample, is rebuilt this way, and Claude added a feature to it with the plugin
  installed. [What happened](docs/jetnews.md).
- **Flows have a grammar.** Sequences, loops, branches and races read as diagrams. Conditions and
  calculations go into a function of their own, and the hook says so when they don't.
- **Files that don't use the components library are left alone.**
- **No Windows** outside WSL or Git Bash.

## If something doesn't work

- **The `visual-ide` server fails to connect, or the check can't run.** Usually no Java 21 was found.
  Install one (`brew install openjdk@21`, or any other JDK 21+), or set `VISUAL_IDE_JAVA_HOME` to one
  you have, then restart Claude Code.
- **The first check is slow.** It asks Gradle for your project's classpath. That is cached until a
  build file changes.
- **You want a newer version.** Run `claude plugin update visual-ide@visual-ide` in your shell.

- **You work in a claude.ai project.** It needs a little setup:
  [In a claude.ai project](docs/claude-plugin.md#in-a-claudeai-project).

[Open an issue](https://github.com/lynnfield/visual-ide/issues) for anything else.

## Learn more

- [The plugin](claude-plugin/README.md): every skill, tool and setting, and running it in CI
- [Record and replay](docs/record-replay.md) and [flow diffs](docs/flow-diff.md)
- [JetNews with Claude as author](docs/jetnews.md)
- [Architecture](docs/design.md): the model behind the diagrams
- [Dev log](docs/devlog.md): how the project got here

## Contribute

The plugin is in `claude-plugin/`, the engine in `engine/` and `engine-standalone/`, and the diagram
viewer in `viewer/`. To work on them:

```bash
./gradlew :engine:test                                   # the engine's own tests
(cd engine-standalone && ./gradlew test installDist)     # the headless engine
claude --plugin-dir ./claude-plugin                      # Claude Code with your local build
```

[CLAUDE.md](CLAUDE.md) describes the layout and the conventions. The IntelliJ plugin in `plugin/` came
first; it is frozen and kept for its tests.

## License

[MIT](LICENSE)
