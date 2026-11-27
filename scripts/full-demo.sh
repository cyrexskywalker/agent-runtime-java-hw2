#!/usr/bin/env bash
set -euo pipefail
project_dir="$(cd "$(dirname "$0")/.." && pwd)"
cd "$project_dir"
jar="$project_dir/target/agent-runtime-1.0.0.jar"
if [[ ! -f "$jar" ]]; then
  echo 'Сначала выполните mvn clean verify.' >&2
  exit 1
fi
demo_dir="$(mktemp -d "${TMPDIR:-/tmp}/mas-agent-full.XXXXXX")"
cp -R workspace "$demo_dir/workspace"
echo "Каталог проекта и состояния: $demo_dir"
java -jar "$jar" start --demo --plan --mode auto \
  --workspace "$demo_dir/workspace" --policy "$project_dir/policy.json" \
  --budget "$project_dir/budget.json" --state-dir "$demo_dir/state" \
  --task 'Исправь расчёт заказа. Тесты не меняй.'
demo_run="$(python3 -c 'import pathlib,sys; print(next(pathlib.Path(sys.argv[1]).glob("*.json")).stem)' "$demo_dir/state")"
java -jar "$jar" approve --run "$demo_run" --state-dir "$demo_dir/state"
java -jar "$jar" tasks --run "$demo_run" --state-dir "$demo_dir/state"
java -jar "$jar" diff --run "$demo_run" --state-dir "$demo_dir/state"
python3 - "$demo_dir/state/$demo_run.json" <<'PY'
import json
import sys
with open(sys.argv[1]) as file:
    state = json.load(file)
assert state['status'] == 'COMPLETED', state['status']
assert len(state['tasks']) == 3
assert all(task['status'] == 'COMPLETED' for task in state['tasks'].values())
assert any(action['call']['name'] == 'Bash' and action['result']['exitCode'] == 0
           for action in state['actions'].values())
PY
java -jar "$jar" rollback --run "$demo_run" --state-dir "$demo_dir/state"
cmp workspace/order.py "$demo_dir/workspace/order.py"
cmp workspace/test_order.py "$demo_dir/workspace/test_order.py"
echo 'Исходные файлы восстановлены.'
