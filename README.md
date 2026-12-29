# ChatGame Solver (Fabric 1.21.11)

Ultra-fast client-side Minecraft **1.21.11** Fabric mod that detects and answers common chat games with **sub-0.20 ms (200 µs)** local compute latency.

> **Reality check on 0.20 ms:**  
> This mod eliminates *client-side* delay (parsing, solving, and packet dispatch typically finish in a few microseconds after JIT warmup). End-to-end delivery to a multiplayer server still depends on your network ping (RTT, typically 10–150 ms) and the server's 50 ms tick loop — no client mod can bypass network latency.  
> Also check your server's rules before using automated chat responses; many servers forbid bots/macros.

## Supported Game Types

- **Reaction / Type** — `First to type 'FastKey_99' wins!`, `Type "abc123"`, etc.
- **Unscramble** — `Unscramble 'onmadid'` (O(1) sorted-letter anagram lookup)
- **Reverse** — `Reverse 'ekac'`, `Type drowssap backwards`
- **Math** — `Solve: (12 + 8) * 3 - 5`, `1,250 + 750`, `+ - * × / ÷ % ^ ( )` (hand-written recursive-descent parser)
- **Fill-in / Missing letters** — `Fill in the blank: d_a_o_d` (length-bucketed flat array matcher)
- **Trivia** — O(1) normalized Q&A lookup (`config/chatgamesolver/trivia.json`)
- **Hover-hidden words** — falls back to reading `HoverEvent.ShowText` tooltips if a plugin hides the prompt word on hover
- **Custom regex rules** — add any server-specific prompt format in `config/chatgamesolver/config.json`

## In-Game Commands

All commands are client-side only:

| Command | Description |
| --- | --- |
| `/cgs` or `/cgs status` | Show current status, delays, dictionary & rule counts |
| `/cgs toggle` | Enable or disable the solver |
| `/cgs autosend` | Toggle between auto-sending answers and previewing them locally |
| `/cgs timing` | Toggle local microsecond/millisecond timing readout in chat |
| `/cgs reload` | Reload `config.json`, `words.txt`, and `trivia.json` live |
| `/cgs test <message>` | Test a sample chat message and see its match & solve time |

## Configuration Files

Created on first launch under `.minecraft/config/chatgamesolver/`:

- **`config.json`** — `enabled`, `autoSend`, `listenChatMessages`, `debugTiming`, `cooldownMs`, `extraDelayMs`, `customRules`
- **`words.txt`** — optional extra words (one per line) added on top of the bundled Minecraft dictionary
- **`trivia.json`** — optional JSON object of `"question": "answer"` pairs added on top of the bundled trivia list

Example `customRules` entry in `config.json`:

```json
{
  "name": "MyServerType",
  "type": "REACTION",
  "pattern": "\\[GAME\\]\\s*copy\\s*>>\\s*(\\S+)"
}
```

Supported `type` values: `REACTION`, `UNSCRAMBLE`, `REVERSE`, `MATH`, `MISSING_LETTERS`, `TRIVIA`, `CUSTOM`. Capture group `1` is passed to that solver.

## Building

Requires Java 21:

```bash
./gradlew build
```

Output JAR: `build/libs/chatgamesolver-1.0.0.jar` (drop into `.minecraft/mods/` alongside Fabric API for 1.21.11).
