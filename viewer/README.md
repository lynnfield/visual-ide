# Visual IDE flow viewer

`visual-ide-viewer.html` draws a flow from the engine's graph JSON, offline, in one file. See
`docs/viewer.md` (what it shows, how it embeds in Claude) and `docs/graph-json.md` (the format).

```bash
cd engine-standalone && ./gradlew installDist
build/install/visual-ide-engine/bin/visual-ide-engine --graph ../demo/GuessGameDemo > ../viewer/examples/guess-game.graph.json
node ../viewer/embed.mjs ../viewer/examples/guess-game.graph.json ../viewer/examples/guess-game.html
```

`examples/guess-game.html` is the result: open it in a browser.
