#!/usr/bin/env bash
# Return the hook decision on stdout. All diagnostics go to the workflow log.
set -euo pipefail
if [[ $# == 1 && $1 == --post ]]; then
    [[ $HOOK == https://api.cloudflare.com/client/v4/workers/builds/deploy_hooks/* ]]
    status=$(curl -q -sS --proto '=https' --connect-timeout 5 --max-time 20 -X POST -o "$RUNNER_TEMP/hook.json" -w '%{http_code}' "$HOOK" 2>/dev/null) || { echo 'Deploy Hook request failed' >&2; exit 1; }
    [[ $status == 2?? ]]
    jq -e '.success == true' "$RUNNER_TEMP/hook.json" >/dev/null 2>&1
    exit 0
fi
[[ $# == 0 ]] || exit 2
url=https://www.daniel.losak.cz/cartkit/latest.json
status=$(curl -q -sS --proto '=https' --connect-timeout 5 --max-time 15 -o /dev/null -w '%{http_code}' "$url")
case $status in
    200) echo true ;;
    404) echo 'Web returns 404 (first release, disabled page or rollback): skipping Deploy Hook.' >&2; echo false ;;
    *) echo "Unexpected web status: $status" >&2; exit 1 ;;
esac
