#!/usr/bin/env bash
set -euo pipefail
project_dir="$(cd "$(dirname "$0")/.." && pwd)"
cd "$project_dir"
jar="$project_dir/target/agent-runtime-1.0.0.jar"
if [[ ! -f "$jar" ]]; then
  echo 'Сначала выполните mvn clean verify.' >&2
  exit 1
fi
demo_dir="$(mktemp -d "${TMPDIR:-/tmp}/mas-agent-demo.XXXXXX")"
cp -R workspace "$demo_dir/workspace"
echo "Каталог проекта и состояния: $demo_dir"
java -jar "$jar" start --demo --mode auto \
  --workspace "$demo_dir/workspace" --policy "$project_dir/policy.json" --state-dir "$demo_dir/state" \
  --task 'Исправь расчёт итоговой стоимости заказа. Тесты не меняй. Найди файлы, исправь код и запусти тесты.'
demo_run="$(python3 -c 'import pathlib,sys; print(next(pathlib.Path(sys.argv[1]).glob("*.json")).stem)' "$demo_dir/state")"
java -jar "$jar" status --run "$demo_run" --state-dir "$demo_dir/state" --history
