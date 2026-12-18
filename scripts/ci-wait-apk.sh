#!/usr/bin/env bash
# CI only: the emulator jobs start alongside the APK build (so the emulator
# boots while the app compiles). This waits for the build job's APKs from the
# same workflow run and downloads them. Needs GH_TOKEN with actions: read.
set -euo pipefail
API="repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID"
have() { gh api "$API/artifacts?per_page=100" -q '.artifacts[].name' 2>/dev/null | grep -qx "$1"; }
for _ in $(seq 1 270); do   # up to 45 min
  have orbit-test-apk && have orbit-next-apk && break
  state=$(gh api "$API/jobs?per_page=100" -q '.jobs[] | select(.name == "build") | "\(.status) \(.conclusion)"' 2>/dev/null || true)
  case "$state" in
    "completed success" | "") ;;
    completed*) echo "The build job ended without APKs: $state"; exit 1 ;;
  esac
  sleep 10
done
gh run download "$GITHUB_RUN_ID" -n orbit-test-apk -D .
gh run download "$GITHUB_RUN_ID" -n orbit-next-apk -D .
ls -l orbit-test.apk orbit-next.apk version.json
