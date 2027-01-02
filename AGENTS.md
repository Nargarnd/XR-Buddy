# XR Buddy - agent instructions

Android app (Kotlin, Jetpack Compose) that turns a phone into a desktop in USB-C display glasses.
Modules: `app` (UI, session, Glasses Home, SBS player, depth models), `shell` (Shizuku service, shell
uid), `glasses-sdk` (VITURE USB protocol, XREAL One protocol, UVC camera, optional SDK bridge), `moonlight` (built from the
`third_party/artemis` submodule). Android 15+, arm64. Licence GPL-3.0.

Reference hardware: VITURE Beast + POCO F8 Ultra (Android 16 and 17, HyperOS). Everything else is
greyed out with a reason, never broken.
Language: English for code, docs, commits, issues and PRs. A text for the user is a string resource,
with English as the base and never a literal in the code: [docs/TRANSLATING.md](docs/TRANSLATING.md).

## Hard rules

- Never commit VITURE's SDK: `libglasses.so`, its headers, `VITURE_XR_Glasses_SDK_for_Android/`.
  A release build refuses to run while the library is present.
- Never commit files of XREAL's SDK. No build checks this.
- Never commit personal data: screenshots or recordings of real screens, app lists, logs with names,
  device identifiers. Use the synthetic test clips and blur or crop the rest.
- Never commit `keystore.properties`, keystores, or depth models other than the two in
  `app/src/main/assets/models/` (Git LFS).
- Never commit or bundle Qualcomm's QNN runtime (`libQnn*.so`, `qnn-runtime-*.aar`): the user
  supplies it in Settings. A build fails if one reaches the APK's native libraries.
- New dependencies must be GPL-3.0 compatible. Moonlight changes go to the Artemis fork
  (`Nargarnd/moonlight-android`, branch `xr-buddy`), then the submodule pointer is bumped here.

## Before starting

1. `git pull --ff-only` on `main`, `git submodule update --init --recursive`.
2. Pick an open issue (the backlog, below) and read the docs the task touches (map below).
3. Read [.github/docs/pr-workflow.md](.github/docs/pr-workflow.md): branch names, commits, PRs.
4. Claim the issue with a comment that names your branch. Open an issue first if none exists (see
   Issues below); only the small changes pr-workflow.md lists go without one, as `000`.

## Where things are

- [GitHub issues](https://github.com/Nargarnd/XR-Buddy/issues) are the only backlog, by priority
  label: `P1` first, then `P2`, `P3`. `gh label list` says what each label means.
- `.github/docs/pr-workflow.md` branch, commit and PR conventions.
- `.github/skills/` agent skills: `create-pr` (open or update a PR), `code-review` (review a diff).
  `.claude/skills` is a symlink to it. On Windows, turn on Developer Mode and
  `git config --global core.symlinks true` before cloning, or the link comes out as a text file.
- `.github/prompts/` prompts: `create-gh-issue` (an issue that fills a template), `review-pr` (review
  a PR and post the findings). VS Code lists them as `/` commands; other agents read and follow them.
- `.github/ISSUE_TEMPLATE/` the issue templates.
- `docs/BUILDING.md` build, modules, how a session works, release builds.
- `docs/SUPPORTED-DEVICES.md` what works on which phone and glasses.
- `docs/TESTING-OTHER-DEVICES.md` how changes for other hardware are checked.
- `docs/VITURE-PROTOCOL.md` the glasses' USB protocol; `docs/XREAL-PROTOCOL.md` the XREAL One series'
  (not verified on real glasses). `docs/SDK-VERIFICATION.md` diag checks.
- `docs/TRANSLATING.md` how to add a text or a language, and what stays in English.
- `docs/DESIGN.md` UI direction; shared controls in `app/src/main/java/dev/nargarnd/xrbuddy/ui/theme/XrTheme.kt`.
- `tools/regression/smoke.sh` regression smoke test on the reference devices; `sbs-cycle.sh`
  opens and closes the SBS player in quick cycles (overlapping canvas switches).
- `tools/hud-sim/` runs the HUD shaders on a PC against synthetic pages, to check a shader change
  before it reaches the glasses.
- `tools/stereo-sim/` runs AI 3D on a PC: the bundled depth model and the stereo shaders on still
  frames, with the left/right offsets measured from the output.
- `tools/space-sim/` runs XR Space's window shader on a PC against a synthetic text page, and
  measures how much text shimmers as the head moves.
- `tools/xreal-sim/` stands in for XREAL One glasses on a PC, for the debug build's diag `xreal:sim`.

## Commands

```powershell
.\gradlew.bat :app:assembleDebug                                   # build
.\gradlew.bat :app:testDebugUnitTest                               # unit tests
.\gradlew.bat :app:testDebugUnitTest --tests "*VitureProtocolTest" # one test class
.\gradlew.bat :app:lintDebug :glasses-sdk:lintDebug :shell:lintDebug # lint, as CI runs it
adb install -r -t app\build\outputs\apk\debug\app-debug.apk
adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check info
adb logcat --pid=$(adb shell pidof dev.nargarnd.xrbuddy.debug) -s XrBuddy   # the debug build's log
gh issue list --label P1                                           # backlog by priority
gh issue view <n> --comments                                       # an issue and who claimed it
gh issue comment <n> --body "Working on this in branch <branch>"   # claim
```

Smoke test (glasses plugged in, Shizuku running, debug build): `ANDROID_SERIAL=<serial> tools/regression/smoke.sh`.
After adding or removing the VITURE SDK files, delete `glasses-sdk/.cxx`.

## Workflow

- Branches, commits and PRs: [.github/docs/pr-workflow.md](.github/docs/pr-workflow.md). Open and
  update PRs with the `create-pr` skill; review with the `code-review` skill.
- An issue claimed with no branch activity for 14 days is free again; ask on the issue first.
- If blocked on something that needs hardware or a decision, stop and ask the human, saying exactly
  what to run or check.

## Issues

Create issues with the `create-gh-issue` prompt: every issue fills one of the templates in
`.github/ISSUE_TEMPLATE/`. `gh issue create` skips the templates' forms, so write the body with the
same `### ` headings (`--body-file`). A check (`.github/workflows/issue-check.yml`) labels an issue
`needs-details` and comments until the required sections are there; when it does, fix the body with
`gh issue edit <n> --body-file <file>`.

## Project rules

- Docs describe the current state; delete outdated content, history lives in git.
- Device-agnostic: a feature the hardware can't do is greyed out with its reason
  (`SessionManager.unavailableReason`), never hidden or crashing. Reference devices must not regress:
  run the smoke test after changes to the glasses, display or session layers, or say it was not run.
- `shell` AIDL changed: bump `ShellClient.SERVICE_VERSION`.
- Log lines matched by `smoke.sh` are part of its contract: change both together.
- New features get a diag check in `DiagReceiver` (`app/src/debug`, debug builds only) so they can be tested over adb.
- UI uses the `XrTheme.kt` components and tokens; no new colours or one-off controls.
- The glasses have OLED panels: a test never leaves a session running on them when it ends, and pauses the
  screen protection only with a limit (diag `oled:pause`). Ask the user to unplug glasses that are not in use.
- Performance-sensitive paths (depth engine, `StereoView`, session start): state ms before and after.
