# Step 4: browser controls on emulator-5554

Recovered from the saved `phase*_results.json`, `stop_results.json`, `rotation_results.json`, and `pixelcopy_repro.json` in `/tmp/canvas_evidence/`. All observations below concern the **old ring cursor** and the step-4 debug APK. Those temporary files are not required to read this report.

| Run | Raw pass / total | What the result establishes |
|---|---:|---|
| Phase 1: input | 22/26 | Taps mapped correctly at center and edges; hover produced mousemove and mouse pointermove without mousedown. Drag delivered start, six monotonic touch moves, and end over 402 ms. Four key assertions failed because the expected physical key codes were absent. |
| Phase 1b: key follow-up | 12/12 | `a`, `Enter`, `ArrowLeft`, and shifted `A` produced the expected key identities. Measured holds: 300, 70, 65, and 63 ms respectively. All four `KeyboardEvent.code` strings were empty. Focused-field input worked without returning its value. |
| Phase 2a: overlay | 13/14 | The hierarchy included `agent_cursor`, contrary to the test's absence assertion. It was marked non-clickable; presence in the dump does not establish that it consumed touches. |
| Phase 2b: lifecycle | 5/8 | First Stop run completed the drag rather than interrupting it. A separately timed retry recorded cancellation, `pointercancel` and `touchcancel`, no `touchend`, and no ring after Stop. |
| Phase 2c: capture and reduced motion | 4/5 | The old ring was visible at the same location before and after the blank-page capture. The PNG was not uniform and contained 692 accent pixels; three follow-up captures repeated that count. This is a screenshot-exclusion failure against the test expectation, not proof of which frame was copied. Reduced-motion drag tracking still reached the endpoint. |
| Phase 3: navigation | 11/12 | Aspect drift after keyboard resize was rejected and a fresh screenshot worked after dismissal. Back returned `about:blank` instead of the expected example.com in this sequence. |
| Phase 4: approvals | 4/9 | Password-page actions asked twice with only Allow once / Deny. The initial screenshot returned no result and the first two approved actions failed for lack of screenshot. The first card also offered Allow for chat. This run does **not** verify first-action or chat-grant behavior on a fresh page. |

**Rotation:** the ring disappeared after rotation, but the post-rotation screenshot had no successful result or generation. A later tap reported success. Do not count this as verification that the bridge rejected stale coordinates.

**Review priorities:** compare captured pixels with and without the overlay on a known blank page and confirm the fallback actually ran. Retest ordinary approval and password escalation separately, recording generation, URL, screenshot success, and grant state. Recheck Back against a known history and rotation against a known stale screenshot. For the arrow change, inspect its **tip**, not the old ring centroid, against the target.

**Host evidence:** the step-4 log records agent-browser 102/102, controls 96/96, cursor 85/85, coordinate helpers 40/40, URL helpers 126/126, plus passing host, sound, chat UI, Android surfaces, emoji lint, and diff checks. These are historical results, not a test of the replacement artwork.
