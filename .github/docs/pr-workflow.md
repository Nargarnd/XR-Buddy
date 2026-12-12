# PR Workflow

Branch, commit and PR conventions for XR Buddy (`Nargarnd/XR-Buddy` on GitHub).

## ID

- Each task is identified by the number of its GitHub issue.
- A task with no issue uses the id `000`. Small changes only (a typo, a doc fix); anything users hit or
  that needs tracking gets an issue first (the `create-gh-issue` prompt).

## Branches

- One branch per task, from `main`. Never commit to `main`.
- Name: `<issue number>/<area>-<topic>`, without `#` (e.g. `45/sbs-recent-videos`, `000/docs-typo`).
  A `#` starts a comment in bash.
- One working directory per agent (own clone or `git worktree`).
- Stage only your own files: `git add <paths>`, never `git add -A`.

## Commits

- `Area: what changed` (e.g. `SBS screen: compact player`), one line, a body for the why.
- No issue number in commit messages: only in the PR title.
- Mark AI help with a `Co-Authored-By:` trailer.

## Pull Requests

- Open and update them with the `create-pr` skill. Open a draft early; mark it ready when the build
  and unit tests pass.
- **Title**: `[#<issue number>] Area: what changed` (e.g. `[#45] SBS: open recent videos`); for `000`,
  only `Area: what changed`. Merges are squash only, so the title becomes the commit title on `main`.
- **Description**: proportional to the change. Small fix = short description. Large refactor = longer
  explanation. It always says:
  - what changed and why;
  - **what was tested on which hardware** (phone, glasses), and what was not tested;
  - ms before and after when a performance-sensitive path changed;
  - `Fixes #<n>`, so the merge closes the issue.
- Update any doc whose content changed. Work found along the way that is out of scope becomes a new
  issue, not a TODO in the code.
- CI runs "Build and unit tests"; a PR can't merge until it passes on a branch up to date with `main`.
- Recommended: review the diff with a fresh-context agent (the `code-review` skill) before asking for
  review.
- The maintainer reviews and merges. Never push to `main`, never force-push shared branches. The rules
  and why: [docs/REPOSITORY-SETTINGS.md](../../docs/REPOSITORY-SETTINGS.md).

## Large features

A feature too large for one PR has an **epic issue** that lists one **phase issue** for each part,
all in one milestone. Each phase issue holds the full description of its phase. Everything above
applies to each phase; what differs:

- **Phases that users can't reach yet** (a new API, a library, shell calls, diag checks) go to `main`
  by the usual workflow, one PR each, with `Fixes #<phase>` and `Part of #<epic>`.
- **Phases that change what users see** are built on a **feature branch** named after the feature
  (`xr-space`). The maintainer creates it from `main`. It is never rebased or force-pushed.
  - A phase branch starts from the feature branch, up to date, and is named as usual
    (`<phase issue>/<area>-<topic>`). A phase that needs another phase's code waits until that
    phase has merged: no branch is built on an unmerged one.
  - A phase PR has the feature branch as its base and is squash-merged. It says `Part of #<epic>`
    and `Closes #<phase>`. GitHub closes issues only on merges into `main`, so the maintainer
    closes the phase issue by hand when its PR merges.
  - Hardware checks and the smoke test are done for each phase, as for any PR.
- **Sync PR**: `main` is merged into the feature branch after each release, after a change on
  `main` to the session, display, glasses or shell layers, and before the final test. Branch
  `<epic>/<area>-sync-<date>` from the feature branch, with `main` merged in and the conflicts
  resolved; title `[#<epic>] <Feature>: sync with main`. It is merged with a **merge commit, never a
  squash**: a squash loses git's record that `main`'s commits are in, and every later sync would
  conflict on the same lines again.
- **Final PR** (feature branch to `main`): only when every phase issue is closed and a person has
  tested the whole feature on the reference hardware, with a debug build made locally from the
  feature branch **without VITURE's SDK files** (as a release is built), and has posted the result on
  the last phase's issue. Title `[#<epic>] <Feature>`, with `Fixes #<epic>`, the phases, the test
  report and the performance figures. It is squash-merged, and the feature branch is deleted.
