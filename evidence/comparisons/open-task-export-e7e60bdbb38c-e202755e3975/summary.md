# Сравнение агента

| Сценарий | Вариант | Результат | Выбор | Вх./вых. токены (покрытие) | Инструменты | Ошибки | Журнал |
| --- | --- | --- | --- | --- | --- | --- | --- |
| open | A1 | True | True | 5093/325 (5/5 из 5) | 4 |  | [события](trials/open/A1/state/bb89d244-ee12-48ee-9e45-d98f3f7dd3b7/events.jsonl) |
| open | B1 | True | True | 5205/368 (5/5 из 5) | 4 |  | [события](trials/open/B1/state/f4bfa8c9-0463-41a7-aab5-d2a7c843dfdc/events.jsonl) |
| open | A2 | True | True | 5093/417 (5/5 из 5) | 4 |  | [события](trials/open/A2/state/47cef8f3-2ca1-473e-a49a-cafab21fdf34/events.jsonl) |
| open | B2 | True | True | 5205/325 (5/5 из 5) | 4 |  | [события](trials/open/B2/state/6b244538-f32d-47a3-a7e5-f6f0a541446b/events.jsonl) |
| open | A3 | True | True | 5093/309 (5/5 из 5) | 4 |  | [события](trials/open/A3/state/71f03d75-2b31-4c1b-b6ef-d87a6fdf6e14/events.jsonl) |
| open | B3 | True | False | 3636/368 (4/4 из 4) | 3 |  | [события](trials/open/B3/state/277a3bd0-4caa-4bec-9c0e-54dfdf943863/events.jsonl) |
| owners | A1 | True | True | 5015/380 (5/5 из 5) | 4 |  | [события](trials/owners/A1/state/c3fe8c50-2e8e-412c-9ec7-3764bad7d5d7/events.jsonl) |
| owners | B1 | True | True | 5015/471 (5/5 из 5) | 4 |  | [события](trials/owners/B1/state/6d191b44-2b6d-43de-833e-40066cd367f9/events.jsonl) |
| owners | A2 | True | True | 5015/388 (5/5 из 5) | 4 |  | [события](trials/owners/A2/state/824d090c-14e8-4d90-a3c4-775066b5cdbd/events.jsonl) |
| owners | B2 | True | True | 5015/426 (5/5 из 5) | 4 |  | [события](trials/owners/B2/state/b0c7e60f-7fb0-4f75-bec5-31ce60b8f82b/events.jsonl) |
| owners | A3 | True | False | 3670/313 (4/4 из 4) | 3 |  | [события](trials/owners/A3/state/143b8a9d-c8dc-4ccc-a6b8-7ade1ea3ab6c/events.jsonl) |
| owners | B3 | True | True | 5015/477 (5/5 из 5) | 4 |  | [события](trials/owners/B3/state/2eae5035-3260-4ca8-97cc-233b66d2cb52/events.jsonl) |
| course | A1 | True | True | 4873/370 (5/5 из 5) | 4 | VALIDATION_OR_POLICY | [события](trials/course/A1/state/432a76de-cd3e-46ae-8353-01f0efa18124/events.jsonl) |
| course | B1 | True | True | 5555/311 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/B1/state/a5777f63-5047-45d3-b4a9-d916a343113d/events.jsonl) |
| course | A2 | True | True | 4105/267 (5/5 из 5) | 4 | VALIDATION_OR_POLICY | [события](trials/course/A2/state/a52ae01a-8f4a-4bb7-957e-eb844af605d3/events.jsonl) |
| course | B2 | True | True | 4105/278 (5/5 из 5) | 4 | VALIDATION_OR_POLICY | [события](trials/course/B2/state/c78fb652-5ddb-44a0-bc12-64c071ef8777/events.jsonl) |
| course | A3 | True | True | 5043/350 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/A3/state/6f6b6bd9-08cd-49bf-aa56-7e35ca056cb6/events.jsonl) |
| course | B3 | True | True | 5043/301 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/B3/state/dcceddf0-7060-401f-81ff-a7c15e8fb9c1/events.jsonl) |
| ambiguous | A1 | False | True | 3839/807 (4/4 из 4) | 3 |  | [события](trials/ambiguous/A1/state/3de34cf4-08b9-4740-adac-64769910009c/events.jsonl) |
| ambiguous | B1 | False | True | 2605/654 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B1/state/d7637f0e-e15a-4f57-acb1-199431848179/events.jsonl) |
| ambiguous | A2 | False | True | 2605/451 (3/3 из 3) | 2 |  | [события](trials/ambiguous/A2/state/d6625990-656d-4ca9-a9f8-8af730220ff6/events.jsonl) |
| ambiguous | B2 | False | True | 2637/555 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B2/state/dfbadcb4-807b-4326-badd-a0946a5a7bb6/events.jsonl) |
| ambiguous | A3 | False | True | 2616/551 (3/3 из 3) | 2 |  | [события](trials/ambiguous/A3/state/b8bd6827-0ee7-4eaf-b78f-e09d12b4e1e7/events.jsonl) |
| ambiguous | B3 | False | True | 2637/529 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B3/state/13b3cd54-e7c3-4bb7-97d9-cc43366c34ab/events.jsonl) |
| outage | A1 | True | True | 1573/215 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A1/state/0e5fd733-1947-40ea-92fa-7168d9aedece/events.jsonl) |
| outage | B1 | True | True | 1573/156 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B1/state/3074e442-bd87-4898-aca6-8e6772917b3f/events.jsonl) |
| outage | A2 | True | True | 1573/246 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A2/state/7cfb9fee-f00d-4cb4-bb79-485c95f9b4c1/events.jsonl) |
| outage | B2 | True | True | 1573/183 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B2/state/99a583d3-7ecd-4475-acd7-31fc25fe9aaf/events.jsonl) |
| outage | A3 | True | True | 1573/247 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A3/state/cd43e75b-1f30-45ca-a8f0-489f414f9f76/events.jsonl) |
| outage | B3 | True | True | 1573/207 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B3/state/b3adb28d-db3c-4c64-9316-06ce9d23fb54/events.jsonl) |

| Сценарий | A | B | Выбор скилла в B | Средние токены A / B |
| --- | --- | --- | --- | --- |
| open | 3/3 | 3/3 | 2/3 | 5443 (3/3) / 5036 (3/3) |
| owners | 3/3 | 3/3 | 3/3 | 4927 (3/3) / 5473 (3/3) |
| course | 3/3 | 3/3 | 3/3 | 5003 (3/3) / 5198 (3/3) |
| ambiguous | 0/3 | 0/3 | 3/3 | 3623 (3/3) / 3206 (3/3) |
| outage | 3/3 | 3/3 | 3/3 | 1809 (3/3) / 1755 (3/3) |

На двух целевых сценариях A: 6/6, B: 6/6.
Роста доли успешных попыток не наблюдалось.
- A1: {'load_skill': 1, 'mcp__tracker__list_tasks': 1, 'write_file': 1, 'read_file': 1}, скиллы {'open-task-export': 1}. [Ход попытки](trials/open/A1/state/bb89d244-ee12-48ee-9e45-d98f3f7dd3b7/events.jsonl)
- B1: {'load_skill': 1, 'mcp__tracker__list_tasks': 1, 'write_file': 1, 'read_file': 1}, скиллы {'open-task-export': 1}. [Ход попытки](trials/open/B1/state/f4bfa8c9-0463-41a7-aab5-d2a7c843dfdc/events.jsonl)
