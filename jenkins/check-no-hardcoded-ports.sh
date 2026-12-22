#!/usr/bin/env bash
# Fails if an integration test hardcodes the default HTTP/HTTPS ports instead of using the
# per-group ports (see jenkins/PARALLEL_IT_PLAN.md, Phase 1). Allowed forms:
#   <variable name="default.http.port" defaultValue="9080"/>
#   ofNullable(System.getenv("default_http_port")).orElse("9080")   (import static java.util.Optional.ofNullable)
#   ${arquillian.http.port:9080} (arquillian.xml; the failsafe plugin sets the property)
#   <testServerHttpPort>9080</testServerHttpPort> and <liberty.var.default.http.port>9080</...> (overridden by -D)
# ITs listed in jenkins/hardcoded-ports-allowlist.txt are not yet converted and are skipped.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
it_dir="$root/liberty-maven-plugin/src/it"
allowlist="$root/jenkins/hardcoded-ports-allowlist.txt"

hits=$(grep -rIn -E '\b(9080|9443)\b' "$it_dir" --exclude-dir=target \
    | grep -v -E 'defaultValue="(9080|9443)"|(java\.util\.Optional\.)?ofNullable\(System\.getenv\("default_(http|https)_port"\)\)\.orElse\("(9080|9443)"\)|<(testServerHttps?Port|https?\.port|liberty\.(var|defaultVar)\.default\.https?\.port)>(9080|9443)<|arquillian\.http\.port:(9080|9443)\}' || true)

failed=0
while IFS= read -r line; do
    [ -z "$line" ] && continue
    it_name="${line#"$it_dir"/}"
    it_name="${it_name%%/*}"
    if grep -qx "$it_name" <(grep -v '^#' "$allowlist" | sed '/^$/d'); then
        continue
    fi
    echo "Hardcoded port: ${line#"$root"/}"
    failed=1
done <<< "$hits"

if [ "$failed" -ne 0 ]; then
    echo "ERROR: use \${default.http.port} / default_http_port instead of 9080/9443 (see jenkins/PARALLEL_IT_PLAN.md)."
    exit 1
fi
echo "No unexpected hardcoded ports."
