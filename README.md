# wallet-service

[![CI](https://github.com/IvanBely/wallet-service/actions/workflows/ci.yml/badge.svg)](https://github.com/IvanBely/wallet-service/actions/workflows/ci.yml)

Сервис кошельков: пополнение, списание, переводы, двухфазные платежи (холды) и история операций. Главная задача — корректные балансы, когда в один кошелёк одновременно летят сотни запросов, а клиент повторяет запросы после таймаутов.

**Стек:** Java 21 · Spring Boot 4.2 · PostgreSQL 17 · JdbcClient · Liquibase · Testcontainers · Micrometer/Prometheus · Docker · GitHub Actions

```mermaid
flowchart LR
    client([Клиент]) -->|Idempotency-Key| api[REST API<br/>ProblemDetail, Bean Validation]
    api --> ws[WalletService]
    api --> ts[TransferService]
    ws -->|"UPDATE ... WHERE balance >= :amount RETURNING"| db[(PostgreSQL)]
    ts -->|"SELECT ... ORDER BY id FOR UPDATE"| db
    api --> hs[HoldService]
    hs -->|"UPDATE holds ... WHERE status = 'ACTIVE'"| db
    job[[HoldExpiryJob]] -->|"FOR UPDATE SKIP LOCKED"| db
    api -.->|/actuator/prometheus| prom[Prometheus]
```

## Запуск

```bash
docker compose up -d --build
./scripts/smoke.sh                 # сквозная проверка работающего сервиса
```

Без Docker Compose, с одноразовым PostgreSQL в Testcontainers:

```bash
./mvnw spring-boot:test-run
```

Тесты (нужен Docker): `./mvnw verify`

Swagger UI: http://localhost:8080/swagger-ui.html · метрики: http://localhost:8080/actuator/prometheus

## API

| Метод | Путь | Что делает |
|---|---|---|
| `POST` | `/api/v1/wallets` | Создать кошелёк → `201` + `Location` |
| `GET` | `/api/v1/wallets/{id}` | Баланс |
| `POST` | `/api/v1/wallets/{id}/operations` | `DEPOSIT` или `WITHDRAW`, заголовок `Idempotency-Key` обязателен |
| `GET` | `/api/v1/wallets/{id}/operations?limit=20&cursor=…` | История, новые сверху, keyset-пагинация |
| `POST` | `/api/v1/transfers` | Перевод между кошельками, `Idempotency-Key` обязателен |
| `POST` | `/api/v1/wallets/{id}/holds` | Зарезервировать сумму (`amount`, необязательный `ttlSeconds`), `Idempotency-Key` обязателен |
| `GET` | `/api/v1/holds/{id}` | Состояние холда |
| `POST` | `/api/v1/holds/{id}/capture` | Списать зарезервированное, целиком или часть (`amount`) |
| `POST` | `/api/v1/holds/{id}/void` | Отменить резерв |

Баланс кошелька показывает `balance`, `held` (зарезервировано активными холдами) и `available = balance − held`. Списания, переводы и новые холды проверяют именно `available`.

```bash
curl -X POST localhost:8080/api/v1/wallets/$ID/operations \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"type": "WITHDRAW", "amount": 150.00}'
```

Ошибки — RFC 9457 problem details со стабильным полем `code`:

| HTTP | `code` | Когда |
|---|---|---|
| 400 | `validation-failed`, `invalid-cursor` | Неверные поля, сумма ≤ 0 или больше двух знаков после запятой |
| 404 | `wallet-not-found`, `hold-not-found` | Кошелька или холда нет |
| 409 | `insufficient-funds` | Недостаточно доступных средств |
| 409 | `hold-not-active` | Холд уже списан, отменён или истёк |
| 422 | `capture-exceeds-hold` | Списать больше, чем зарезервировано |
| 422 | `idempotency-key-reused` | Ключ уже использован для другого запроса |
| 422 | `same-wallet-transfer` | Перевод самому себе |

## Решения и компромиссы

**Списание — один условный `UPDATE`.**
`UPDATE wallets SET balance = balance - :amount WHERE id = :id AND balance >= :amount RETURNING balance`.
Проверка и запись происходят в одном операторе, поэтому параллельные запросы не могут прочитать один и тот же старый баланс. Блокировка строки держится до конца короткой транзакции.

| Вариант | Почему не выбран |
|---|---|
| Прочитать, проверить в Java, записать | Lost update: два запроса читают 100, оба списывают по 100. Тест `parallelWithdrawalsNeverOverdraw` падает на такой реализации |
| `SELECT ... FOR UPDATE` (`PESSIMISTIC_WRITE`) | Корректно — так было в первой версии проекта. Но это лишний round-trip к базе под удерживаемой блокировкой |
| Оптимистичная блокировка `@Version` | На «горячем» кошельке почти каждый запрос конфликтует и уходит в повтор: под нагрузкой хуже всего |

`CHECK (balance >= 0)` в схеме — страховка на случай ошибки в коде: база не даст уйти в минус.

**Переводы блокируют оба кошелька в порядке id.** Встречные переводы A→B и B→A, которые блокируют «сначала свой», ждут друг друга бесконечно — PostgreSQL обнаруживает deadlock и откатывает одну транзакцию. Единый порядок блокировки (`ORDER BY id FOR UPDATE`) исключает цикл ожидания. Это проверяет `oppositeTransfersDoNotDeadlock`.

**Идемпотентность через уникальный ключ в той же транзакции.** Изменение баланса и запись операции с `Idempotency-Key` идут одной транзакцией; запись делается через `INSERT ... ON CONFLICT DO NOTHING`. Если ключ уже занят, транзакция откатывается — баланс не меняется — и клиент получает сохранённый результат (`200` и заголовок `Idempotent-Replayed: true`). Тот же ключ с другим телом — `422`. Одновременные повторы с одним ключом сериализуются на блокировке строки кошелька; это проверяет `concurrentRetriesWithOneKeyApplyOnce`.
Сохраняются только успешные операции: повтор после `409 insufficient-funds` выполнится заново.

**Холды — двухфазный платёж, как авторизация по карте.** `authorize` увеличивает `held` условным `UPDATE ... WHERE balance - held >= :amount` — та же техника, что у списания. `capture` и `void` — переход из `ACTIVE` в конечное состояние одним `UPDATE holds ... WHERE id = :id AND status = 'ACTIVE'`: из двух одновременных `capture` и `void` строку меняет ровно один, второй получает `409` (тест `captureAndVoidRaceHasOneWinnerPerHold`). Повторный `capture` или `void` того же холда возвращает его снова — идемпотентность по состоянию, без отдельного ключа. Частичный `capture` списывает часть и освобождает остаток. Инварианты в схеме: `0 <= held <= balance`, `captured_amount` задан только у `CAPTURED`.

**Истечение холдов — `FOR UPDATE SKIP LOCKED`.** `HoldExpiryJob` раз в 5 секунд забирает пачку просроченных холдов `SELECT ... FOR UPDATE SKIP LOCKED`. Задачу можно запускать на всех инстансах сразу: каждый берёт строки, которые никто не заблокировал, вместо того чтобы ждать; холд, который прямо сейчас списывается, просто пропускается. Без блокировки два обработчика освобождают один резерв дважды — это ловит `CHECK (held <= balance)` и тест `parallelExpiryWorkersExpireEachHoldOnceWhileTransfersRun`.
Пачка освобождает деньги на нескольких кошельках, и блокирует их тем же `ORDER BY id`, что и переводы. Сортировать в Java нельзя: `UUID.compareTo` сравнивает знаковые `long` и для части id не совпадает с порядком uuid в PostgreSQL — получили бы обратно deadlock с переводами. Порядок блокировок во всём сервисе: строка холда → строки кошельков по id.

**Повтор успешного запроса получает сохранённый ответ, даже если сейчас был бы отклонён.** Списали 60 из 100, клиент не дождался ответа и повторил — денег уже 40, но ответ должен быть прежним, а не `409`. Поэтому ключ проверяется до изменения баланса и ещё раз при отказе (тесты `retryOfSucceededWithdrawalIsReplayedEvenWhenFundsAreGone` и `concurrentRetriesOfAWithdrawalThatDrainsTheWalletAllGetItsResult`).

**`TransactionTemplate` вместо `@Transactional` в сервисах команд.** После отката по дублю нужно прочитать сохранённый результат вне откатившейся транзакции и в том же бине. Вызов `@Transactional`-метода изнутри бина идёт мимо прокси, поэтому транзакцию открываю явно.

**`JdbcClient`, а не JPA.** Весь смысл сервиса — в нескольких точных SQL-операторах (`RETURNING`, `ON CONFLICT`, `FOR UPDATE` с порядком). ORM здесь их только прячет.

**История — keyset-пагинация** по `(created_at, id)` с индексом `(wallet_id, created_at DESC, id DESC)`. В отличие от `OFFSET`, сотая страница стоит столько же, сколько первая, и вставки не сдвигают страницы. Курсор непрозрачный (base64), клиент не зависит от формата.

**Деньги — `NUMERIC(19,2)` и `BigDecimal`.** `double` не представляет 0.1 точно, ошибки накапливаются.

## Цифры

Нагрузочный тест [`load/wallet-load.js`](load/wallet-load.js): постоянный поток запросов, половина пополнений, половина списаний по 0.01, у каждого запроса свой `Idempotency-Key`. Прогон 30 секунд после прогрева; сервис, PostgreSQL и k6 в Docker на одном ноутбуке (Apple M5, 10 ядер, Docker Desktop с 8 ГБ).

| Кошельков | Целевой RPS | Фактический RPS | p50 | p95 | p99 | Ошибки |
|---|---|---|---|---|---|---|
| 1 | 500 | 500 | 1.1 мс | 2.7 мс | 14 мс | 0 |
| 1 | 1000 | 999 | 0.9 мс | 19 мс | 79 мс | 0 |
| 1 | 2000 | **1432** (потолок) | 618 мс | 1.09 с | 1.31 с | 0 |
| 100 | 1000 | 996 | 0.8 мс | 3.8 мс | 37 мс | 0 |
| 100 | 2000 | 1979 | 0.9 мс | 9.7 мс | 88 мс | 0 |

Что видно:

- **Один «горячий» кошелёк упирается в ~1400 RPS.** Запросы к одной строке выполняются строго по очереди: следующий UPDATE ждёт коммита предыдущего. Дальше растёт только очередь и задержка, ошибок нет.
- **Разные кошельки не мешают друг другу:** при 100 кошельках 2000 RPS идут с p95 ≈ 10 мс. Потолок — это конкуренция за строку, а не сервис.
- **Холодный старт заметен:** первый прогон сразу после запуска (1 кошелёк, 1000 RPS) дал ~700 RPS и p95 3.3 с — JIT и пул соединений ещё не прогреты. В продакшене это решают прогревом перед включением в балансировку.

```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e WALLETS=1 -e RATE=1000 \
  grafana/k6 run - < load/wallet-load.js
```

## Что сделал бы в продакшене

- Валюта кошелька и запрет операций в чужой валюте; суммы в минимальных единицах.
- Срок жизни ключей идемпотентности и очистка старых записей; хранение ответов для неуспешных запросов.
- Аутентификация (JWT от auth-service) и проверка владельца кошелька.
- Для по-настоящему «горячих» кошельков — шардирование баланса на несколько строк или пакетная обработка через очередь.
- Outbox-событие `BalanceChanged` для уведомлений и аналитики.
