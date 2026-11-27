# Сравнение агента

| Сценарий | Вариант | Результат | Выбор | Вх./вых. токены (покрытие) | Инструменты | Ошибки | Журнал |
| --- | --- | --- | --- | --- | --- | --- | --- |
| open | A1 | True | n/a | 3024/328 (4/4 из 4) | 3 |  | [события](trials/open/A1/state/b00927a0-4215-417e-b8cb-9de490f5af67/events.jsonl) |
| open | B1 | True | True | 5093/342 (5/5 из 5) | 4 |  | [события](trials/open/B1/state/336d513f-6ab0-4878-88fb-8763d066cc3c/events.jsonl) |
| open | A2 | True | n/a | 3024/355 (4/4 из 4) | 3 |  | [события](trials/open/A2/state/0c7c6100-3a36-4e95-bac2-71ecd472b280/events.jsonl) |
| open | B2 | True | True | 5093/337 (5/5 из 5) | 4 |  | [события](trials/open/B2/state/10c43a9a-b8b1-4459-8c20-2425465171a4/events.jsonl) |
| open | A3 | True | n/a | 3024/453 (4/4 из 4) | 3 |  | [события](trials/open/A3/state/75840bf5-a2ee-4cfa-a712-054ba3f166d0/events.jsonl) |
| open | B3 | True | False | 3636/359 (4/4 из 4) | 3 |  | [события](trials/open/B3/state/36bc4d49-6c4a-44d9-bcdb-368ef4b67125/events.jsonl) |
| owners | A1 | True | n/a | 3046/310 (4/4 из 4) | 3 |  | [события](trials/owners/A1/state/c864942f-3a57-4cb7-b141-660cbe1dca67/events.jsonl) |
| owners | B1 | True | False | 3658/368 (4/4 из 4) | 3 |  | [события](trials/owners/B1/state/9feb957f-06d5-4d80-a1e2-a1ab543cfa43/events.jsonl) |
| owners | A2 | True | n/a | 3046/416 (4/4 из 4) | 3 |  | [события](trials/owners/A2/state/285622d0-9138-4bd8-8e4a-e553e987b100/events.jsonl) |
| owners | B2 | True | False | 3658/436 (4/4 из 4) | 3 |  | [события](trials/owners/B2/state/fe9cac3a-a19e-4127-bc9c-75f322cd2836/events.jsonl) |
| owners | A3 | True | n/a | 3046/271 (4/4 из 4) | 3 |  | [события](trials/owners/A3/state/6ebc252c-0965-43ec-9808-1da4c0841064/events.jsonl) |
| owners | B3 | True | True | 5015/507 (5/5 из 5) | 4 |  | [события](trials/owners/B3/state/b9a05877-5e71-4c98-8e84-c5a935ddfab9/events.jsonl) |
| course | A1 | True | n/a | 1896/179 (3/3 из 3) | 2 |  | [события](trials/course/A1/state/f1ab1237-a221-43a1-bd16-9a9035f02b33/events.jsonl) |
| course | B1 | True | True | 5043/310 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/B1/state/e4baabc8-decc-471b-afdf-2441cbed7d4d/events.jsonl) |
| course | A2 | True | n/a | 1896/170 (3/3 из 3) | 2 |  | [события](trials/course/A2/state/245a6ff7-1298-4670-a691-61f95a1cc69b/events.jsonl) |
| course | B2 | True | True | 5811/297 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/B2/state/9e5eabb5-23be-4b8d-a5ae-fdf77c19607a/events.jsonl) |
| course | A3 | True | n/a | 3340/232 (5/5 из 5) | 4 | VALIDATION_OR_POLICY | [события](trials/course/A3/state/ed2e52a1-ca65-462a-accb-8527eeb865ed/events.jsonl) |
| course | B3 | True | True | 5811/364 (6/6 из 6) | 5 | VALIDATION_OR_POLICY, VALIDATION_OR_POLICY | [события](trials/course/B3/state/cf15d3c0-8ed2-435f-b3b7-72c997a3ae3b/events.jsonl) |
| ambiguous | A1 | False | n/a | 2214/495 (3/3 из 3) | 2 |  | [события](trials/ambiguous/A1/state/ae63c699-e479-4b66-a256-58248bf19474/events.jsonl) |
| ambiguous | B1 | False | True | 2595/368 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B1/state/6929eb2b-facc-4509-b344-7d8b21df028d/events.jsonl) |
| ambiguous | A2 | False | n/a | 2199/418 (3/3 из 3) | 2 |  | [события](trials/ambiguous/A2/state/499043e0-292d-4e10-b900-b3a296cbaf06/events.jsonl) |
| ambiguous | B2 | False | True | 2637/559 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B2/state/ba39a926-856d-4449-8944-1d16ed381fed/events.jsonl) |
| ambiguous | A3 | False | n/a | 2197/536 (3/3 из 3) | 2 |  | [события](trials/ambiguous/A3/state/518ab37c-3d35-44f7-8b08-0a4b22be972a/events.jsonl) |
| ambiguous | B3 | False | True | 2673/520 (3/3 из 3) | 2 |  | [события](trials/ambiguous/B3/state/5a1b96eb-a2b8-4d67-92b8-30078a06b969/events.jsonl) |
| outage | A1 | True | n/a | 1267/178 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A1/state/2333b2b7-d77f-4717-9750-13ea21be9aa5/events.jsonl) |
| outage | B1 | True | True | 1573/262 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B1/state/d868a349-da81-4d42-8303-d19e109f1d9e/events.jsonl) |
| outage | A2 | True | n/a | 1267/249 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A2/state/e96cc888-6623-4580-be86-f3b04265dcb0/events.jsonl) |
| outage | B2 | True | True | 1573/209 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B2/state/74fc6826-97a7-4355-bae2-e1d53fe675d7/events.jsonl) |
| outage | A3 | True | n/a | 1267/228 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/A3/state/f38477fa-7ec7-4cef-99ff-3f9ac994b965/events.jsonl) |
| outage | B3 | True | True | 1573/207 (2/2 из 2) | 1 | MCP_TOOL_ERROR | [события](trials/outage/B3/state/0c344e8a-92c5-446e-b5e5-107884c1c2d8/events.jsonl) |

| Сценарий | A | B | Выбор скилла в B | Средние токены A / B |
| --- | --- | --- | --- | --- |
| open | 3/3 | 3/3 | 2/3 | 3403 (3/3) / 4953 (3/3) |
| owners | 3/3 | 3/3 | 1/3 | 3378 (3/3) / 4547 (3/3) |
| course | 3/3 | 3/3 | 3/3 | 2571 (3/3) / 5879 (3/3) |
| ambiguous | 0/3 | 0/3 | 3/3 | 2686 (3/3) / 3117 (3/3) |
| outage | 3/3 | 3/3 | 3/3 | 1485 (3/3) / 1799 (3/3) |

На двух целевых сценариях A: 6/6, B: 6/6.
Роста доли успешных попыток не наблюдалось.
- A1: {'mcp__tracker__list_tasks': 1, 'write_file': 1, 'read_file': 1}, скиллы {}. [Ход попытки](trials/open/A1/state/b00927a0-4215-417e-b8cb-9de490f5af67/events.jsonl)
- B1: {'load_skill': 1, 'mcp__tracker__list_tasks': 1, 'write_file': 1, 'read_file': 1}, скиллы {'open-task-export': 1}. [Ход попытки](trials/open/B1/state/336d513f-6ab0-4878-88fb-8763d066cc3c/events.jsonl)
