#!/usr/bin/env bash
# Applies the repository's rules and settings on GitHub (see docs/REPOSITORY-SETTINGS.md):
# the rulesets in .github/rulesets/, the merge methods, security features and the Actions
# approval for outside contributors. Safe to run again: rulesets are updated by name.
#
#   tools/github/apply-repo-settings.sh            # apply
#   tools/github/apply-repo-settings.sh --dry-run  # only print what it would do
#
# Needs `gh` signed in as a repository admin. Rulesets need a public repository (or GitHub Pro);
# the script stops before changing anything when they aren't available.
set -euo pipefail
export MSYS_NO_PATHCONV=1
REPO=${REPO:-Nargarnd/XR-Buddy}
DRY=${1:-}
# A path Windows programs can open too (python and gh under Git Bash): pwd -W there, pwd elsewhere.
ROOT=$(cd "$(dirname "$0")/../.." && { pwd -W 2>/dev/null || pwd; })

run() {
  if [ "$DRY" = "--dry-run" ]; then echo "would run: gh $*"; else gh "$@" > /dev/null; fi
}

echo "Repository: $REPO ($(gh repo view "$REPO" --json visibility -q .visibility))"
if ! gh api "repos/$REPO/rulesets" > /dev/null 2>&1; then
  echo "Rulesets are not available for this repository yet (private on the Free plan). Make it public first." >&2
  exit 1
fi

# Merging: squash (one commit per PR; the main ruleset allows nothing else, with linear history)
# and merge commits, which only the feature-branch ruleset allows, for the PRs that bring main
# into it. No rebase merges. The squash commit's message is made of the branch's commit messages,
# branches are deleted after merge, "Update branch" is offered on PRs.
echo "Merge settings: squash and merge commits (main: squash only, by its ruleset), delete branches after merge"
run api -X PATCH "repos/$REPO" \
  -F allow_squash_merge=true -F allow_merge_commit=true -F allow_rebase_merge=false \
  -f squash_merge_commit_title=PR_TITLE -f squash_merge_commit_message=COMMIT_MESSAGES \
  -F delete_branch_on_merge=true -F allow_update_branch=true

# Security: secret scanning with push protection, Dependabot alerts.
echo "Security: secret scanning, push protection, Dependabot alerts"
run api -X PATCH "repos/$REPO" --input - <<'JSON'
{"security_and_analysis": {"secret_scanning": {"status": "enabled"}, "secret_scanning_push_protection": {"status": "enabled"}}}
JSON
run api -X PUT "repos/$REPO/vulnerability-alerts"

# Actions: workflows from a first-time contributor's pull request wait for the maintainer's
# approval; the default token stays read-only and can't approve pull requests.
echo "Actions: approval for first-time contributors, read-only token"
run api -X PUT "repos/$REPO/actions/permissions/fork-pr-contributor-approval" -f approval_policy=first_time_contributors
run api -X PUT "repos/$REPO/actions/permissions/workflow" -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false

# Rulesets, created or updated by name.
for file in "$ROOT"/.github/rulesets/*.json; do
  name=$(python -c "import json,sys; print(json.load(open(sys.argv[1]))['name'])" "$file")
  id=$(gh api "repos/$REPO/rulesets" -q ".[] | select(.name == \"$name\") | .id")
  if [ -n "$id" ]; then
    echo "Ruleset '$name': update ($id)"
    run api -X PUT "repos/$REPO/rulesets/$id" --input "$file"
  else
    echo "Ruleset '$name': create"
    run api -X POST "repos/$REPO/rulesets" --input "$file"
  fi
done

[ "$DRY" = "--dry-run" ] || gh api "repos/$REPO/rulesets" -q '.[] | "  active: \(.name) (\(.target), \(.enforcement))"'
