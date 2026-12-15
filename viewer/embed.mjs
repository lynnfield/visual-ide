#!/usr/bin/env node
// node viewer/embed.mjs <graph.json> [out.html]
// Writes the viewer with the graph embedded: one file that opens anywhere, offline (a Claude
// artifact, an email attachment, a static host). Without out.html it prints to stdout.
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [graphPath, outPath] = process.argv.slice(2);
if (!graphPath) { console.error("usage: node embed.mjs <graph.json> [out.html]"); process.exit(2); }

const viewer = readFileSync(join(dirname(fileURLToPath(import.meta.url)), "visual-ide-viewer.html"), "utf8");
const graph = JSON.parse(readFileSync(graphPath, "utf8"));
// Escaping `<` keeps a `</script>` inside the code strings from closing the element early.
const json = JSON.stringify(graph).replace(/</g, "\\u003c");
const slot = '<script type="application/json" id="visual-ide-graph"></script>';
if (!viewer.includes(slot)) { console.error("viewer has no empty graph slot"); process.exit(1); }
const html = viewer.replace(slot, `<script type="application/json" id="visual-ide-graph">${json}</script>`)
  .replace("<title>Visual IDE flow viewer</title>", `<title>${graph.definitions.map((d) => d.name).join(", ")} · Visual IDE</title>`);
if (outPath) writeFileSync(outPath, html); else process.stdout.write(html);
