#!/usr/bin/env bash
set -euo pipefail
project_dir="$(cd "$(dirname "$0")/.." && pwd)"
cd "$project_dir"
jar="$project_dir/target/agent-runtime-1.0.0.jar"
if [[ ! -f "$jar" ]]; then
  echo 'Сначала выполните mvn clean verify.' >&2
  exit 1
fi
demo_dir="$(mktemp -d "${TMPDIR:-/tmp}/mas-agent-recovery.XXXXXX")"
cp -R workspace "$demo_dir/workspace"
echo "Каталог проекта и состояния: $demo_dir"
set +e
AGENT_FAIL_AFTER_TOOL=write_file java -jar "$jar" start --demo --mode auto \
  --workspace "$demo_dir/workspace" --policy "$project_dir/policy.json" --state-dir "$demo_dir/state" \
  --task 'Исправь расчёт заказа. Тесты не меняй.'
crash_code=$?
set -e
if [[ "$crash_code" -ne 86 ]]; then
  echo "Ожидалось аварийное завершение 86, получено $crash_code" >&2
  exit 1
fi
demo_run="$(python3 -c 'import pathlib,sys; print(next(pathlib.Path(sys.argv[1]).glob("*.json")).stem)' "$demo_dir/state")"
java -jar "$jar" resume --run "$demo_run" --state-dir "$demo_dir/state"
echo 'Восстановление: retry для write_file.'
java -jar "$jar" recover --run "$demo_run" --state-dir "$demo_dir/state" --choice retry --changes accept
java -jar "$jar" status --run "$demo_run" --state-dir "$demo_dir/state" --history
