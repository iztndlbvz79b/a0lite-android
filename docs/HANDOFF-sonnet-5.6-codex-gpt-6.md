# A0 Lite handoff for Claude Sonnet 5.6 and Codex GPT-6 (updated December 26, 2026)

Read this first. Older background on the browser: docs/HANDOFF-browser-controls.md,
docs/PLAN-browser-controls.md, docs/notes/. Where they disagree with this file, this file is newer.

## Latest checkpoint: all eleven features built (December 26, 17:35 Manila, Claude Sonnet 5.6)

See **Eleven features** at the end. Current APK hash is in Build, install, test.

## State
- Repo: /data/workspace/a0lite-android-sonnet-5.6-codex-gpt-6, branch terminal-spike, HEAD e215370.
- Version 0.20.31-codex (versionCode 79), package ai.agentzero.a0lite.
- Everything since e215370 is UNCOMMITTED. No commit, push, tag or release without user approval
  (AGENTS.md says every update ships a release APK: ask the user first).
- /data/home/official-apk holds older copies. Its a0lite-official (feat/browser-control,
  versionCode 78) has a DIFFERENT six-tool browser. Do not mix the two.

## December 26 update by Codex GPT-6

The user usually runs the app in landscape. Test both orientations when changing layouts.
Use Instabox MCP with the project directory above. The previous folder ended in sonnet-5.6.
The previous handoff was docs/HANDOFF-claude.md. Neither path is current.

- v0.20.29 added the pixel cat setup screen, enabled tool and token summary, status cards,
  library search and categories, and authentication fields that follow the selected method.
  Both library back actions return to Connectors. Installed-state preview data was removed.
- v0.20.30-codex adds offline logos for all 26 built-in endpoints. ConnectorIcons.java
  matches the catalog URL, ignoring a final slash. Other URLs use an initial. Sources are in
  docs/connector-icons.md. Run python tools/test_connector_icons.py when changing the catalog.
- ConnectorArt.java animates four marks outward once. Library transitions respect Motion.
  MainActivity.java handles selected details, documentation links and row pairing.
- WideLayout.java updates existing views on orientation and screen size changes. The manifest
  lets MainActivity handle these changes. Landscape with at least 520dp width and font scale
  up to 1.4 uses compact chat controls, two drawer panes, side-by-side setup and server form,
  header search and a two-column library. Other sizes retain the stacked layout.
- Emulator-5554 in dark mode checked chat, drawer, connector setup frames, library, expanded
  GitHub and DeepWiki details, documentation link visibility, and rotating an open form.
  Rotation settings restored. Screenshots are under /data/home/official-apk/shots/wide-*.png.
- Both Gradle variants compiled. The debug APK below was installed over the emulator build.
  The release output is unsigned and unpublished. No commit, tag or push. Host tests, emoji
  lint and diff checks passed. The only Python suite failures were the known checks below.
- Still check a physical phone, keyboard resizing, accessibility text sizes, light theme,
  reduced motion, live server sign-in, tool switches and rotating during an active agent run.
- Backup before this pass is /data/workspace/backup-pre-connector-motion-628880.

## Earlier context from Claude Sonnet 5.6 (December 25)

### What the user wants
- A natural, Codex-like cursor, a reliable in-app browser for their agent (arras.io, YouTube),
  and a full app redesign. Latest requests: better animations and a grey pixel cat mark
  (not Mistral-like).
- Offered, not yet approved: new home screen layout (simpler top bar, cleaner message box,
  suggested prompts).

## Where things stand
- The user runs a debug build on their own phone, with an NVIDIA nemotron model. They have not
  yet reported on the pixel cat build.
- Folder was renamed from a0lite-android to a0lite-android-sonnet-5.6-codex-gpt-6. Older notes may use the
  old path. It is NOT /data/home/official-apk/a0lite-android.

## Open: YouTube "double click"
- User: asking the model to click a video clicks twice, so it does not play. Their chat
  appeared to show two approval cards with element refs (two tool calls, not confirmed).
- One browser_tap_xy opened a Short once on the emulator; the video area stayed black (cause
  unknown). browser_click was not reproduced.
- Changed: setMediaPlaybackRequiresUserGesture(false) on the in-app browser (also affects the
  user's own browsing), and click/tap results say not to repeat. NOT verified with a model.

## Open: lag
- User reported lag with the 3D morphing logo. It was replaced by the pixel cat, which redraws
  far less. Not measured with the cat or confirmed on the phone. Settings > Motion = Reduced
  freezes it.

## Key files (Java is under app/src/main/java/ai/agentzero/a0lite/)
- MainActivity.java: all screens, browser page, showPage(), returnToBrowser, PermissionCard,
  debug tool dispatch, thinkingIcon(), paintHomeLogo().
- PixelCat.java (new): home logo, and the mark beside "Thinking" when Settings >
  Thinking animation = Pixel (default Classic).
- Motion.java (durations, easing, reduced-motion gate).
- Theme.java (colors, radii, type), Glass.java (surface drawables).
- BrowserBridge.java (WebView actions, screenshots), AgentCursorView.java, BrowserCoords.java.
- app/src/main/python/a0lite/extensions/: browser_tools.py (browser_* tools and approvals),
  android_tools.py (permissions), android.py (model_accepts_images()).
- app/src/main/assets/canvas_test.html: canvas page that logs input events.

## Done on 2026-12-25
Browser
- Screenshots use PixelCopy when the browser is on screen (view.draw can omit canvas), and fall
  back to the view.draw frame if PixelCopy fails and that frame is not blank.
- Screenshots attach unless model_accepts_images() is exactly "no".
- An approval card raised over the browser switches to chat, then reopens the browser once no
  card is waiting.
- Cards read "Browser: drag" etc.; sensitive grant keys are browser_action_<name>_<ns>.
- about:blank shows the address-bar hint. Edge-to-edge bar. Sensitive cards ignore "allow"
  (ask_once always_ask). Key events carry scan codes. 100 ms settle before PixelCopy.
Cursor
- New shape. Tip turns to the direction of travel, then returns to up-left. Glide 420 ms.
- A hide mid-glide snaps to the target; no fade-in after a screenshot.
Restyle
- Flat neutral palette (dark BG 141414, no purple, no glass highlights), card radius 14, well 10.
  Theme pins updated in tools/test_github_ui.py and test_library_ui.py. docs/ui-style.md still
  describes the old purple design.
Motion (Sonnet)
- Page slide-in, drawer easing and row stagger, deeper press with springier release, send/stop
  change, home logo spring and float. Fold timing unchanged (tests require it).
- Fixed a bug this introduced: the browser page stayed shifted right after an approval. Never
  animate the browser or terminal page.

## December 25 verification
- At that point, all tools/test_*.py pass except the two old failures below; host_tests, emoji
  lint and git diff --check pass; assembleDebug succeeded.
- emulator-5554: pixel cat on the home screen; browser full width after approving browser_open;
  earlier in the day, approval card, drag on the canvas test page, and cursor checks.

## Not verified
- A real model on the emulator (none configured), arras.io, the latest build on the phone.
- How the motion, cat tail/blink and Pixel thinking cat look while moving.
- Light theme, dialogs, sheets and other screens after the restyle.
- Cursor turning in other directions, on click/hover glides, or near screen edges.
- Two cards pending at once. Approval timeout over the browser (it does not reopen on that path).
- The user's earlier report of light browser controls on white: cause unknown.

## Known issues
- A text-only model with no capability metadata may get an image and reject the request.
- Old failures, leave them: test_android_tools check 16, test_plan_allowlist 33 and 34.

## Build, install, test (current)

    cd /data/workspace/a0lite-android-sonnet-5.6-codex-gpt-6
    export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
    bash ./gradlew :app:assembleDebug --console=plain
    ADB="/opt/android-sdk/platform-tools/adb -s emulator-5554"
    $ADB install -r app/build/outputs/apk/debug/app-debug.apk
APK: /data/workspace/a0lite-android-sonnet-5.6-codex-gpt-6/app/build/outputs/apk/debug/app-debug.apk
SHA-256 c4e19c477a74e427a148c657202ba1dc182cbc43d5a92516552fee9ba84fa928
It may not install over a release build (different signer). Never uninstall
ai.agentzero.a0lite.spike or wipe app data (chats would be lost).
User copies it to their computer (machine name as they gave it, not checked):
    npx instabox@latest cp mellow-fox-6878:/data/workspace/a0lite-android-sonnet-5.6-codex-gpt-6/app/build/outputs/apk/debug/app-debug.apk ./app-debug.apk

Run a tool without a model (debug builds only; approvals still apply):
    $ADB shell "am start -n ai.agentzero.a0lite/.MainActivity --activity-single-top --es a0lite_tool '{\"tool\":\"__canvas_test_page\"}'"
    $ADB logcat -d -s a0lite-tooltest
Also: __canvas_dump, __canvas_reset, browser_screenshot, then browser_drag with args
{"x1":100,"y1":400,"x2":600,"y2":700,"duration_ms":800}. Coordinate tools need a screenshot first.

## Safety copies and artifacts
- /data/workspace/a0lite-backup-{pixel,motion,click,slide,logo,shape,lag,cat}-*: sources from
  just before each Sonnet change.
- The emulator has Thinking animation = Pixel. During testing it briefly ran the official
  v0.20.32-pre1 release; the debug build was restored.
- /data/workspace/a0lite-backup-20261225-092852: earlier versions of browser and cursor sources.
- /data/workspace/a0lite-backup-theme-095417: res/, Theme.java, Glass.java and two tests from
  before the restyle (restore these to get the purple theme back).
- Emulator screenshots: /data/home/official-apk/shots
- Do not commit hosttest/out/*.class.

## Cat pet (2026-12-25, later; newer than the sections above)
- New CatPet.java: roams the bottom of a non-empty chat (faster while turnBusy), tap = hop and
  hearts, hold = purr, drag and drop. Tapping the home cat pets it. Still when motion is Reduced
  (tap, hold, drag still respond). chat_list bottom padding is now 48dp.
- Emulator: walking, hold hearts and drag checked. Not checked: a real streaming reply, tap hearts
  in a screenshot, reduced motion, light theme, the phone.
- Uncommitted. Previous sources: /data/workspace/a0lite-backup-pet-105458.

## Thinking display (2026-12-25)
- User asked for it to look like the Claude app (screenshot from their phone). The boxed
  Activity group is now one borderless line: "Thought for Ns" opens a "Thought process" bottom
  sheet; runs with tools show "Used N tools" and fold open in place (inner tool cards unchanged).
- Emulator: line and sheet checked with a temporary demo block (removed). Not checked with a real
  model, with tool runs, light theme, or on the phone.
- Uncommitted. Previous MainActivity: /data/workspace/a0lite-backup-thought-110322.

## Reply footer (2026-12-25)
- Per the user's screenshot: the "Done ..." status line is hidden (menu > Reply details shows it;
  Failed/Stopped lines still show). Copy/regenerate/more glyphs are 18dp in 40dp targets.
- Emulator checked with a temporary demo block (removed). Not checked on the phone.
- Uncommitted. Previous MainActivity: /data/workspace/a0lite-backup-footer-111219.

## More animation (2026-12-25)
- Cat: naps with z's after 25s quiet, sometimes pounces off, hops while a reply runs, squashes on
  landing. Chat: sent bubble pops in, reply icons pop in one by one, thought sheet slides up.
  All gated on Motion.
- Emulator: only the nap checked visually. Others need to be seen moving (phone).
- Uncommitted. Previous sources: /data/workspace/a0lite-backup-anim-115414.

## Smooth agent scroll (2026-12-25)
- BrowserBridge: browser_scroll eases the page (450-1100ms) while the cursor swipes with a
  "Scrolling" label; click/type scroll off-screen elements into view smoothly. Instant when the
  browser is hidden or Motion is Reduced. Scroll by element ref still jumps.
- Emulator (debug dispatch, Wikipedia): scroll 900 then 1200 landed at y=900 and y=2100, mid-scroll
  screenshot taken. Smooth click/type reveal not exercised. Not checked with a model or phone.
- Uncommitted. Previous BrowserBridge: /data/workspace/a0lite-backup-scroll-120304.

## DuckDuckGo home (2026-12-25)
- User: their model keeps getting stuck on Wikipedia. Added a magnifier button in the browser bar
  (loads duckduckgo.com) and Settings > Agent > "Start on DuckDuckGo" (default off; each new turn
  leaves the last site).
- Emulator: button checked. The setting is built but NOT exercised. Not checked on the phone.
- Does not stop a loop within one turn; blocking Wikipedia was not asked for or added.
- Uncommitted. Previous sources: /data/workspace/a0lite-backup-home-123205.
## Eleven features (latest, uncommitted). Backup /data/workspace/pre-eleven-0IMN

- 1 android.py: repeat guard (3 identical results or short cycles); isolated changing results, scroll, cycle, reset and 102 browser checks passed. Live model untested. (debug build passed).

- 2 Settings compact paired cards and stale async render guard. Emulator view hierarchy rotated landscape to portrait: 544x112 vs 656x144 px. (debug build passed).

- 3 Three Settings icons: aapt2 verified distinct packaged resources. Appearance not visually verified. (debug build passed).

- 4 Existing first message title now strips greetings, uses first sentence up to seven words/40 chars. History suite and title samples passed. (debug build passed).

- 5 Home suggestion chips append drafts. All three controls measured in landscape, tapped first and rotated; text not verified. (debug build passed).

- 6 Speech picker beside Send. Emulator measured button, tapped; no speech handler installed. Test actual recognition on phone. (debug build passed).

- 7 SEND filters, composer text and image path. Emulator received URL in focused draft (19 characters), image intent resolved. Test real image grants on phone. (debug build passed).

- 8 Settings > Agent > Task notifications opt-in, background only, approvals and 30s finishes. Manifest permission verified denied initially. Delivery untested. (debug build passed).

- 9 Existing pinned chats: retain pin in search results. Drawer Saved prompts saves current draft, insert/delete. Button measured, history suite and six ID tests passed. CRUD not yet checked. (debug build passed).

- 10 MainActivity.java and CatPet.java: keyboard while thinking, tears on live error, hearts on successful completion. Debug build installed and launched on emulator-5554. Pet hidden on empty chat; moods NOT exercised. Verify with a real turn, errors, stop and Reduced Motion.
- 11 DONE (code by the previous session, verified by Claude Sonnet 5.6): Settings > Thinking
  animation offers Classic, grey, ginger, black and white cat, and dog (PixelCat.LOOKS). Fixed:
  the choice now repaints the home and chat pets at once. Emulator, landscape: list shown, dog
  seen on home and chat. Ginger, black, white and the mark beside Thinking not seen.

Full Python suite run after feature 11: only test_android_tools check 16 and test_plan_allowlist
33/34 fail. host_tests, emoji lint and diff check pass. test_library_ui's row-height pin was
updated for the compact 56dp rows from feature 2. No commit, push or release.

Remaining checks: repeat guard with a real model and pagination (compares tool args/results, not
page state; screenshot, key, drag and scroll clear history); chips, voice, image sharing,
notifications, pin and saved prompts, moods and Reduced Motion on the phone.
Backup before the feature 11 fix: /data/workspace/a0lite-backup-feature11-092955.

## Four extra features (December 26, 18:00 Manila, Claude Sonnet 5.6, uncommitted)
- Reply menu > Read aloud / Stop reading (ReadAloud.java; TTS_SERVICE query in the manifest).
- Screen stays on while a turn runs (setTurnBusy).
- App icon long-press shortcuts: New chat, Browser (publishShortcuts, runShortcut).
- Home greeting by time of day (greeting()).
- Checked on emulator: greeting, both shortcuts published, Browser action opens the browser, no
  crash. NOT checked: Read aloud (no voice engine found), screen staying on, New chat shortcut.
- Build, host tests, emoji lint and Python suites pass except plan_allowlist 33/34;
  test_android_tools was not rerun after this change.
- Backup: /data/workspace/a0lite-backup-surprise-094410.
