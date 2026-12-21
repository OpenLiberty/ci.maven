#!/usr/bin/env bash
# Fails when jenkins/it-groups.yaml does not cover every integration test exactly once.
# See jenkins/PARALLEL_IT_PLAN.md (Phase 2). Needs python3 with PyYAML.
set -euo pipefail
cd "$(dirname "$0")/.."
exec python3 jenkins/tools/it_groups.py check
