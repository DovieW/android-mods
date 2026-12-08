#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
report=$(realpath -- "${1:-$root/results/latest-local.json}")
export MODS_ACTION_EVAL_REPORT="$report"
config=$(mktemp "${TMPDIR:-/tmp}/instant-actions-promptfoo.XXXXXX.json")
trap 'rm -f -- "$config"' EXIT

node - "$root" > "$config" <<'NODE'
const fs = require('node:fs');
const path = require('node:path');
const root = process.argv[2];
const local = JSON.parse(fs.readFileSync(process.env.MODS_ACTION_EVAL_REPORT, 'utf8'));
process.stdout.write(JSON.stringify({
  description: 'Android Mods Instant Actions local policies and routing contracts',
  prompts: ['{{case_id}}'],
  providers: ['file://' + path.join(root, 'contract-provider.cjs')],
  defaultTest: {
    assert: [{ type: 'javascript', value: 'file://' + path.join(root, 'grade.cjs') + ':grade' }],
  },
  tests: local.checks.map(check => ({ description: check.title, vars: { case_id: check.id } })),
}));
NODE

export PROMPTFOO_DISABLE_TELEMETRY=1
export PROMPTFOO_DISABLE_UPDATE_CHECK=1
if [[ -n ${PROMPTFOO_BIN:-} ]]; then
    runner=("$PROMPTFOO_BIN")
elif command -v promptfoo >/dev/null; then
    runner=(promptfoo)
else
    runner=(npx --yes promptfoo@0.127.0)
fi
"${runner[@]}" eval --safe-mode --no-cache --no-write --config "$config" \
    --output "${report%.json}.promptfoo.json"
