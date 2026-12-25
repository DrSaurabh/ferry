#!/bin/bash
# Wait for the newest Actions run for HEAD of /home/claude/ferry; print result and failed-job log tail.
cd "${FERRY_REPO:-$(git rev-parse --show-toplevel 2>/dev/null || echo /home/claude/ferry)}"
sha=$(git rev-parse HEAD)
wf=${1:-}
for i in $(seq 1 120); do
  q="repos/DrSaurabh/ferry/actions/runs?head_sha=$sha&per_page=20"
  runs=$(gh api "$q" --jq '.workflow_runs[] | "\(.id) \(.name) \(.status) \(.conclusion)"')
  [ -n "$wf" ] && runs=$(echo "$runs" | grep " $wf ")
  if [ -n "$runs" ] && ! echo "$runs" | grep -qvE " completed "; then break; fi
  sleep 20
done
echo "$runs"
# Failed jobs of every run, also of a green one: emulator-phone36 and emulator-api29 gate nothing, so the run stays green.
echo "$runs" | while read id name st concl; do
  gh api "repos/DrSaurabh/ferry/actions/runs/$id/jobs?per_page=50" --jq '.jobs[] | select(.conclusion!="success" and .conclusion!="skipped") | "\(.id) \(.name)"' | while read jid job; do
    echo "=== failed job $jid $job ($name) ==="
    gh api "repos/DrSaurabh/ferry/actions/jobs/$jid/logs" 2>/dev/null | grep -vE "^\s*$" | grep -iE "error|fail|exception|what went wrong|e: |w: " | head -40
  done
done
