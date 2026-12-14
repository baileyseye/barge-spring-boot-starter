<p align="center">
  <img src="docs/barge-logo.png" alt="Barge" width="200">
</p>

<h1 align="center">Barge Spring Boot Starter</h1>

[English](README.md) · **[Русский](README.ru.md)**

<p align="left">
  <a href="https://github.com/baileyseye/barge-spring-boot-starter/actions/workflows/ci.yml"><img src="https://github.com/baileyseye/barge-spring-boot-starter/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/github/v/release/baileyseye/barge-spring-boot-starter?display_name=tag" alt="Release">
  <a href="https://central.sonatype.com/artifact/io.github.baileyseye/barge-spring-boot-starter"><img src="https://img.shields.io/maven-central/v/io.github.baileyseye/barge-spring-boot-starter.svg?label=Maven%20Central" alt="Maven Central"></a>
  <img src="https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk&logoColor=white" alt="Java 17+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="License: Apache 2.0"></a>
</p>

<p align="center">Односторонняя миграция данных Oracle → PostgreSQL для Spring Boot.</p>

Требуются Java 17+ и Spring Boot 4.2.x.

> Английская версия [`README.md`](README.md) обновлена для 0.5.0; русский перевод может отставать.
> Список изменений релиза лежит в [`CHANGELOG.md`](CHANGELOG.md).

Это одноджарный Spring Boot starter, который переносит данные из Oracle в PostgreSQL почти без
кода в приложении:

```yaml
barge:
  migration:
    source:
      url: jdbc:oracle:thin:@//oracle-host:1521/FREEPDB1
      username: app
      password: secret
```

Это вся обязательная конфигурация. Starter обнаруживает таблицы Oracle, сопоставляет их с таблицами
PostgreSQL по имени, читает строки порциями, записывает их через `COPY`, проверяет агрегированную
статистику и регистрирует каждую задачу в таблице аудита `migration_job`.

```
io.github.baileyseye:barge-spring-boot-starter:0.5.0
```

> 0.5.0 подготовлена в репозитории, но ещё не опубликована в Maven Central. До публикации
> используйте 0.4.0 из Central.

## Возможности

- Обнаружение метаданных Oracle (таблицы, столбцы, первичные ключи).
- Сопоставление типов Oracle → PostgreSQL для `NUMBER`, `FLOAT`, `BINARY_FLOAT`/`BINARY_DOUBLE`,
  `VARCHAR2`/`NVARCHAR2`, `CHAR`/`NCHAR`, `CLOB`/`NCLOB`, `BLOB`/`RAW`, `DATE`, `TIMESTAMP`,
  `TIMESTAMP WITH TIME ZONE`, `INTERVAL` и `ROWID`.
- Порционное чтение из Oracle с keyset-пагинацией (курсор только вперёд).
- Быстрая запись в PostgreSQL через `COPY`; автоматический откат к JDBC-батчам, если драйвер
  PostgreSQL отсутствует.
- Значения CLOB/BLOB передаются потоком в `COPY` в однопоточном режиме; параллельный диапазонный
  режим материализует по одной странице за раз, чтобы LOB-локаторы оставались действительными после
  освобождения соединения с источником.
- Только начальная загрузка: строки вставляются через `COPY`, и количество скопированных строк
  проверяется.
- Порядок таблиц определяется по внешним ключам PostgreSQL; циклы между таблицами допускаются, если
  pre-load SQL-скрипт удаляет ограничения. Самоссылающийся внешний ключ игнорируется при сортировке
  и логируется предупреждением.
- Возобновление прерванной начальной загрузки с `MAX(primary key)`.
- Необязательная параллельная загрузка по диапазонам ключей с возобновлением для каждого диапазона.
- Необязательное сопоставление таблиц и столбцов источника и цели.
- Необязательные pre-load и post-load SQL-скрипты, выполняемые на целевой базе.
- Необязательный `VACUUM (ANALYZE)` после фазы проверки.
- Агрегированная проверка после загрузки: количество строк, не-NULL и различных значений, числовые
  суммы, MIN/MAX, длина текстовых/бинарных значений и количество true для булевых.
- Сравнение мультимножественных контрольных сумм SHA-256 по всей таблице между источником и целью.
- Проверка позиции identity/sequence относительно `MAX(column)`.
- Проверка простоя источника Oracle и снятие SCN вокруг загрузки с мягким откатом по SCN.
- Надёжный аудит задач, прогресс и отмена.
- Нет встроенного REST-слоя; публичный API управления: `MigrationRunner`.
- Любой внутренний бин можно заменить пользовательским `@Bean`.

## Поддержка типов

Встроенный ридер поддерживает перечисленные выше типы Oracle. Значения сравниваются так:

- Завершающие пробелы `CHAR`/`NCHAR` нормализуются только когда целевой столбец тоже `char`/`nchar`.
  При загрузке Oracle `CHAR` в `text`/`varchar` дополненное значение сохраняется и сравнивается
  строго, чтобы различия в завершающих пробелах не скрывались.
- `RAW` и `BLOB` сравниваются как байты; `CLOB` сравнивается как текст UTF-8.
- `TIMESTAMP WITH TIME ZONE` сравнивается как момент времени, независимо от часового пояса
  JDBC-сессии.
- `TIMESTAMP` сравнивается с точностью PostgreSQL. Oracle `TIMESTAMP` с дробной точностью выше 6
  (например `TIMESTAMP(9)`) по умолчанию отклоняется на планировании, потому что PostgreSQL округляет
  до микросекунд; задайте `allow-timestamp-precision-loss=true`, чтобы явно разрешить округление.
- `INTERVAL DAY TO SECOND` и `INTERVAL YEAR TO MONTH` сравниваются по нормализованной
  длительности/периоду.
- Oracle `DATE`, отображённый в PostgreSQL `date`, загружается и сравнивается с точностью до даты.
  Oracle `DATE` также несёт компонент времени, поэтому отображайте его в `timestamp` (например,
  определением столбца), если время нужно сохранить; тогда контрольная сумма сравнивает полный
  timestamp.
- Неограниченный Oracle `NUMBER` в роли первичного ключа принимается для keyset/range/resume, если
  его фактические `MIN`/`MAX` целочисленные и влезают в 64 бита. Объявленный дробный ключ
  переключается на однопоточную загрузку с предупреждением; значения за пределами `Long` падают на
  планировании с понятным сообщением.

Следующие типы Oracle отклоняются ещё на этапе планирования, а не посреди загрузки:

- `XMLTYPE`: драйверу Oracle JDBC нужен Oracle XDB (`oracle.xdb.XMLType`), который этот starter не
  поставляет. Исключите столбец или предоставьте собственный `TablePlanner`/`RowReader`; добавления
  одного XDB для встроенного планировщика недостаточно.
- `TIMESTAMP WITH LOCAL TIME ZONE`: встроенное сопоставление не может сохранить одновременно
  локальное для сессии значение и стабильный момент времени. Используйте
  `TIMESTAMP WITH TIME ZONE` или собственный ридер.
- Столбцы Oracle `ARRAY`, объектные (`STRUCT`) и `REF`: при необходимости отобразите их в
  скалярные типы PostgreSQL с помощью собственного ридера/писателя.
- `BFILE`: внешний LOB, который встроенный ридер не может материализовать. Исключите столбец или
  предоставьте собственный `RowReader`.
- `LONG` и `LONG RAW`: legacy-типы Oracle, которые нельзя использовать в агрегатных выражениях,
  поэтому встроенная статистическая проверка их не осилит. Откройте их как `CLOB`/`BLOB` через
  представление или используйте собственные ридер и валидатор.
- Неизвестные типы Oracle (например `ANYDATA`, `URITYPE`, `UROWID` или пользовательские типы)
  отклоняются строгим белым списком исходных типов, а не превращаются молча в строку.

Планирование также отклоняет рискованные преобразования типов, если явно не задано
`allow-lossy-type-mapping=true`: сужение точности/масштаба `NUMBER`, дробные числа в целочисленные
столбцы, сужение длины `VARCHAR2`/`CHAR`, `BINARY_DOUBLE`/Oracle `FLOAT` в `real` и преобразования
`timestamp` ↔ `timestamptz` с потерей часового пояса. Oracle `DATE`/`TIMESTAMP` в PostgreSQL `date`
допускается с предупреждением, потому что время суток усекается.

Заметки о целевой схеме PostgreSQL:

- Секционированные таблицы обнаруживаются через родителя. Дочерние партиции не считаются
  самостоятельными целями миграции; сопоставляйте исходную таблицу с родительской секционированной
  таблицей, а маршрутизацию строк по партициям выполнит PostgreSQL.
- Целевые столбцы `bit`/`varbit` отклоняются на этапе планирования. PostgreSQL JDBC сообщает и
  `boolean`, и `bit` как `Types.BIT`, а встроенная проверка не может различить их без имени типа.
  Отобразите такие столбцы в `boolean`, `text` или числовой тип либо предоставьте собственные
  планировщик и валидаторы.
- Сгенерированные целевые столбцы PostgreSQL (`GENERATED ALWAYS AS ... STORED`) никогда не пишутся
  через `COPY`. Одноимённый исходный столбец остаётся в плане как validation-only и сравнивается
  после загрузки; расхождение валит проверку. Сгенерированный столбец без исходного аналога
  логируется предупреждением: PostgreSQL вычисляет его сам, сравнивать не с чем.
- Целевой столбец `json`/`jsonb` сравнивается контрольной суммой канонически: пробелы, порядок
  ключей и форматирование чисел нормализуются перед хешированием, поэтому канонизация `jsonb` больше
  не даёт ложных расхождений. Агрегированная проверка для JSON проверяет строки и количество не-NULL
  значений.
- Целевые столбцы без исходного столбца допускаются только nullable, со значением по умолчанию или
  identity. Они логируются предупреждением, потому что заполнятся NULL/default/identity; задайте
  `fail-on-unmapped-target-column=true`, чтобы такие столбцы стали ошибкой планирования.

## Быстрый старт

### 1. Зависимость

Gradle:

```kotlin
implementation("io.github.baileyseye:barge-spring-boot-starter:0.5.0")
```

Maven:

```xml
<dependency>
  <groupId>io.github.baileyseye</groupId>
  <artifactId>barge-spring-boot-starter</artifactId>
  <version>0.5.0</version>
</dependency>
```

### 2. Драйверы

Драйвер Oracle распространяется по ограничительной лицензии, поэтому он **необязательный** и
никогда не подтягивается транзитивно. Добавьте его самостоятельно вместе с драйвером PostgreSQL:

```kotlin
runtimeOnly("com.oracle.database.jdbc:ojdbc11")
runtimeOnly("org.postgresql:postgresql")
```

```xml
<dependency>
  <groupId>com.oracle.database.jdbc</groupId>
  <artifactId>ojdbc11</artifactId>
  <scope>runtime</scope>
</dependency>
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <scope>runtime</scope>
</dependency>
```

### 3. Минимальная конфигурация

```yaml
spring:
  datasource:                       # the starter reuses this DataSource for PostgreSQL
    url: jdbc:postgresql://localhost:5432/app
    username: postgres
    password: postgres

barge:
  migration:
    source:
      url: jdbc:oracle:thin:@//localhost:1521/FREEPDB1
      username: app
      password: secret
```

### 4. Запуск

```yaml
barge:
  migration:
    run-on-startup:
      enabled: true
```

или внедрите runner:

```java
@Service
public class MigrationLauncher {

  private final MigrationRunner runner;

  public MigrationLauncher(MigrationRunner runner) {
    this.runner = runner;
  }

  public void migrateEverything() {
    MigrationReport report = runner.runAll();
  }

  public String migrateOneTableInBackground() {
    return runner.runAsync("APP_USERS");
  }
}
```

## Демо

[`samples/demo-app`](samples/demo-app) содержит запускаемое сквозное демо: Docker поднимает Oracle Database
Free 23 с 100 пользователями и 1000 заказами плюс PostgreSQL с целевой схемой, после чего приложение
выполняет одноразовую миграцию без собственного кода миграции. Смотрите
[README демо](samples/demo-app/README.md): там две команды Docker, ожидаемый вывод и проверочные
запросы.

## Три способа запустить миграцию

### 1. Программно

| Метод | Результат |
|---|---|
| `runner.runAll()` | Синхронная миграция всех подходящих таблиц |
| `runner.run("APP_USERS")` | Синхронная миграция одной таблицы |
| `runner.runAsync()` | Идентификатор задачи; миграция продолжается в пуле задач |
| `runner.runAsync("APP_USERS")` | Идентификатор задачи для одной таблицы |
| `runner.getJob(jobId)` | Текущий прогресс/статус |
| `runner.getStatus(jobId)` | `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED` |
| `runner.cancel(jobId)` | Запрос отмены между порциями |
| `runner.listJobs(20)` | История аудита |

### 2. При старте приложения

```yaml
barge:
  migration:
    run-on-startup:
      enabled: true
      # table: APP_USERS   # optional; empty means all tables
```

Миграция выполняется асинхронно после `ApplicationReadyEvent`, поэтому старт приложения не
блокируется. Advisory-блокировка уровня сессии PostgreSQL гарантирует, что одновременно мигрирует
только один экземпляр. Блокировка удерживается на выделенном соединении; между порциями starter
проверяет, что соединение ещё живо, и при потере блокировки переподключается и заново захватывает
тот же ключ. Если за это время блокировку захватил другой экземпляр, задача завершается с ошибкой,
вместо того чтобы продолжать без межэкземплярной защиты.

Блокировка уровня сессии несовместима с transaction pooling в pgbouncer (и аналогичными пулерами
уровня транзакций): backend-сессия может смениться между транзакциями, и блокировка может исчезнуть,
пока миграция продолжается. Для pgbouncer используйте session pooling или прямое соединение с целью
для миграции либо отключите `lock.enabled` и обеспечьте одноэкземплярное выполнение извне. Это важно
для развёртываний в Kubernetes, где перезапуск пода считается обычным способом восстановления после сбоя.

### 3. Собственный REST в хостовом приложении

Starter намеренно не поставляет web-слой. Если приложению нужно управление по HTTP, оно может
построить тонкий контроллер поверх `MigrationRunner` и защитить его собственной конфигурацией
безопасности:

```java
@RestController
@RequestMapping("/admin/migration")
class MigrationAdminController {

  private final MigrationRunner runner;

  MigrationAdminController(MigrationRunner runner) {
    this.runner = runner;
  }

  @PostMapping("/run")
  JobSnapshot run(@RequestParam(required = false) String table) {
    String jobId = table == null ? runner.runAsync() : runner.runAsync(table);
    return runner.getJob(jobId);
  }

  @GetMapping("/status/{jobId}")
  JobSnapshot status(@PathVariable String jobId) {
    return runner.getJob(jobId);
  }
}
```

Аутентификация, авторизация, ограничение частоты запросов и сетевая экспозиция полностью лежат на
хостовом приложении.

## Справочник по конфигурации

Все свойства находятся под `barge.migration`.

| Свойство | По умолчанию | Описание |
|---|---|---|
| `enabled` | `true` | Главный переключатель всего starter |
| `chunk-size` | `5000` | Строк на порцию чтения/записи |
| `max-lob-page-bytes` | `67108864` | Приблизительный лимит памяти на одну материализованную страницу параллельного диапазона; `0` отключает ограничение |
| `parallelism` | `1` | Рабочих потоков для асинхронных задач |
| `table-parallelism` | `1` | Независимые таблицы одного уровня по внешним ключам, загружаемые параллельно |
| `shutdown-timeout-seconds` | `30` | Сколько ждать завершения при остановке и очистки range-воркеров после сбоя |
| `range-load-timeout-seconds` | `0` | Максимальное ожидание всех диапазонов одной таблицы; `0` значит «без ограничения» |
| `fetch-size` | `1000` | Размер выборки Oracle JDBC |
| `include-tables` | пусто | Белый список таблиц источника; пусто значит «все» |
| `exclude-tables` | пусто | Пропускаемые таблицы; поддерживается завершающий шаблон-префикс `*` |
| `table-mapping.<SOURCE>` | нет | Загрузить таблицу источника в таблицу цели с другим именем |
| `column-mapping.<SOURCE>.<SOURCE_COL>` | нет | Сопоставить столбец источника столбцу цели |
| `pre-load-sql` | нет | SQL-скрипт цели, выполняемый перед загрузкой |
| `post-load-sql` | нет | SQL-скрипт цели, выполняемый после загрузки и проверки источника |
| `failure-sql` | нет | Скрипт компенсации по мере возможности, когда задача падает после pre-load SQL |
| `truncate-before-load` | `false` | Очищать целевые таблицы перед начальной загрузкой |
| `resume-enabled` | `false` | Продолжать с `MAX(primary key)` |
| `reload-non-resumable-tables` | `false` | При resume очищать и перезагружать непустые таблицы без одного числового первичного ключа |
| `range-parallelism` | `1` | Параллельных диапазонов ключей на таблицу; `1` значит один поток |
| `validate-after-load` | `true` | Сравнивать агрегаты источника и цели |
| `validate-checksums` | `true` | Сравнивать мультимножественные контрольные суммы SHA-256 по всей таблице (полное сканирование обеих сторон) |
| `validate-distinct-counts` | `true` | Включать `COUNT(DISTINCT column)` в агрегированную проверку |
| `validate-sequences` | `true` | Проверять `last_value >= MAX(column)` для identity/sequence |
| `fail-on-validation-mismatch` | `true` | Завершать задачу с ошибкой при расхождении проверки |
| `fail-on-missing-target-table` | `true` | Падать на планировании, если у допустимой таблицы источника нет целевой |
| `fail-on-missing-target-column` | `true` | Падать на планировании, если у столбца источника нет целевого столбца |
| `fail-on-unmapped-target-column` | `false` | Падать, если целевой столбец без источника заполнится NULL/default/identity |
| `fail-on-empty-plan` | `true` | Падать, если план не выбрал ни одной таблицы |
| `allow-timestamp-precision-loss` | `false` | Разрешить округление Oracle `TIMESTAMP(>6)` до микросекунд PostgreSQL |
| `allow-lossy-type-mapping` | `false` | Разрешить сужающие/рискованные преобразования типов, найденные планированием |
| `analyze-after-load` | `true` | Выполнять `ANALYZE` для каждой загруженной таблицы |
| `vacuum-after-load` | `false` | Выполнять `VACUUM (ANALYZE)` после фазы проверки |
| `source.url` | нет | **Обязательно.** JDBC URL Oracle |
| `source.username` | нет | **Обязательно.** Пользователь Oracle |
| `source.password` | нет | **Обязательно.** Пароль Oracle |
| `source.driver-class-name` | авто | Класс драйвера Oracle |
| `source.schema` | username | Схема Oracle |
| `source.max-pool-size` | `5` | Размер пула источника (Hikari, если доступен) |
| `source.min-idle` | `1` | Минимальное число idle-соединений пула источника |
| `source.connection-timeout` | `30000` | Таймаут пула источника, мс |
| `source-guard.enabled` | `true` | Проверять источник Oracle вокруг загрузки |
| `source-guard.require-idle` | `true` | Завершать с ошибкой, если в схеме источника есть активные пользовательские сессии |
| `source-guard.capture-scn` | `true` | Снимать и логировать SCN Oracle |
| `source-guard.require-scn` | `false` | Завершать с ошибкой, если SCN не читается; `false` значит «логировать предупреждение и продолжать» |
| `source-guard.fail-on-scn-change` | `true` | Завершать с ошибкой, если SCN изменился во время загрузки или проверки |
| `target.datasource-bean-name` | нет | Переиспользовать конкретный бин `DataSource` |
| `target.url` | нет | Создать выделенный DataSource цели |
| `target.username` / `password` | нет | Используются вместе с `target.url` |
| `target.driver-class-name` | авто | Класс драйвера PostgreSQL |
| `target.schema` | текущая схема | Схема PostgreSQL |
| `target.max-pool-size` | `5` | Размер пула цели |
| `target.min-idle` | `1` | Минимальное число idle-соединений пула цели |
| `target.connection-timeout` | `30000` | Таймаут пула цели, мс |
| `retry.max-attempts` | `3` | Попыток на порцию; keyset-порции сверяются по количеству ключей в цели, таблицы без числового PK используют одну попытку |
| `retry.initial-backoff` | `500ms` | Начальная пауза перед повтором |
| `retry.max-backoff` | `5s` | Максимальная пауза перед повтором |
| `run-on-startup.enabled` | `false` | Запустить задачу на `ApplicationReadyEvent` |
| `run-on-startup.table` | нет | Ограничить задачу при старте одной таблицей |
| `run-on-startup.exit-after-completion` | `false` | Выполнять синхронно, закрыть контекст и вызвать `System.exit(0/1)` |
| `bootstrap.enabled` | `true` | Создавать таблицу аудита при старте |
| `audit.table-name` | `migration_job` | Имя таблицы аудита в схеме цели; таблица версий называется `<name>_schema` |
| `audit.recover-stale-jobs` | `true` | Помечать заброшенные `RUNNING`-записи аудита как `FAILED` при старте |
| `audit.stale-after` | `24h` | Возраст, после которого `RUNNING`-запись считается заброшенной |
| `lock.enabled` | `true` | Advisory-блокировка миграции уровня сессии PostgreSQL (требует session pooling или прямого соединения) |
| `lock.key` | `7346287123456789` | Ключ advisory-блокировки, одинаковый на всех экземплярах |

Если `source.url` пуст, приложение падает с понятной ошибкой конфигурации, а не молча ничего не
делает.

### Source guard (контроль источника)

Режим по умолчанию `initial-load` предполагает, что источник остановлен. Перед загрузкой starter
считает активные пользовательские сессии в схеме источника Oracle и падает, если они есть. После
загрузки он проверяет снова и снимает SCN источника. Для этого нужны права:

```sql
GRANT SELECT ON SYS.V_$SESSION TO <oracle_user>;
GRANT SELECT ON SYS.V_$DATABASE TO <oracle_user>;
-- or, where available:
GRANT SELECT_CATALOG_ROLE TO <oracle_user>;
```

Изменения SCN по умолчанию валят задачу (`source-guard.fail-on-scn-change=true`). SCN проверяется
после загрузки и ещё раз после проверки, а снятое значение сохраняется в таблице аудита
(`migration_job.source_scn`). Отключайте guard через `source-guard.enabled=false` только при чтении
неизменяемого снэпшота, когда выдать нужные гранты невозможно.

Проверка простоя ограничена настроенной схемой источника. Сессия, подключённая к другой схеме, всё
равно может писать в те же таблицы; проверка SCN даёт глобальный сигнал и фатальна по умолчанию.
Убедитесь, что в схему источника пишет только один процесс, или мигрируйте с замороженного
снэпшота.

Guard это проверка безопасности, а не замена реальному окну простоя. Он запрашивает `V$SESSION`
текущего экземпляра, поэтому `INACTIVE`-сессия с открытой транзакцией и сессии на других
экземплярах RAC не обнаруживаются. SCN снимается только для сравнения; ридер не выполняет
flashback/`AS OF SCN` согласованное чтение. Остановите всех писателей источника перед миграцией.
Для контракта с простоем снимайте один согласованный снэпшот всей БД/PDB, а не отдельные выгрузки
таблиц.

При снятии SCN guard сначала вызывает `DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER`, затем откатывается к
`SELECT CURRENT_SCN FROM V$DATABASE`. Если оба способа не сработали и
`source-guard.require-scn=false` (по умолчанию), он логирует предупреждение и продолжает без SCN;
`require-scn=true` сохраняет строгое поведение и прерывает задачу. Проверка активных сессий этим
откатом никогда не ослабляется.

## SQL до и после загрузки

При миграции с простоем целевой схеме часто нужна подготовка перед загрузкой и восстановление после
неё. Настройте один или оба скрипта:

```yaml
barge:
  migration:
    pre-load-sql: classpath:sql/drop-constraints.sql
    post-load-sql: file:/opt/migration/recreate-indexes.sql
```

Поддерживаются ресурсы `classpath:` и `file:`. Каждый скрипт читается как UTF-8, ведущий BOM
удаляется, а весь скрипт выполняется в одной транзакции цели. Используйте pre-load SQL для удаления
индексов и внешних ключей, а post-load SQL для их пересоздания. Поскольку скрипт транзакционный,
не помещайте в него `CREATE INDEX CONCURRENTLY` или `VACUUM`; для загрузки с простоем используйте
обычный `CREATE INDEX`, а для очистки используйте `vacuum-after-load`.

Post-load скрипт выполняется только после загрузки таблиц и успешной проверки источника. Неудачная
или отменённая загрузка никогда не запускает его автоматически.

Поскольку pre-load SQL коммитится до первого COPY, последующий сбой может оставить цель без
удалённых ограничений или индексов. Настройте `failure-sql` для компенсации по мере возможности:

```yaml
barge:
  migration:
    pre-load-sql: classpath:sql/drop-constraints.sql
    post-load-sql: classpath:sql/recreate-indexes.sql
    failure-sql: classpath:sql/recreate-indexes.sql
```

`failure-sql` выполняется только когда pre-load SQL успешно применился, post-load SQL не завершился,
а задача затем упала. Делайте его идемпотентным (`DROP INDEX IF EXISTS`, `CREATE INDEX IF NOT EXISTS`);
сбой компенсации логируется и прикрепляется как suppressed-исключение к исходной ошибке миграции,
которая всё равно пробрасывается. Это по-прежнему компенсация по мере возможности: падение процесса
между pre-load SQL и компенсацией требует runbook оператора.

Состояние цели проверяется до запуска pre-load скрипта. Если таблица не пуста и не включены ни
truncate, ни resume, задача падает до удаления каких-либо ограничений. Truncate, когда включён,
выполняется после pre-load скрипта.

Порядок фаз: advisory-блокировка, снятие состояния источника, планирование, проверка состояния цели,
pre-load SQL, truncate цели (только если включён), загрузка, проверка источника, post-load SQL,
проверка, vacuum.

`VACUUM` должен выполняться вне транзакции. Движок вызывает его именно так; если хостовое приложение
вызывает `MigrationRunner` внутри собственной границы `@Transactional`, писатель PostgreSQL падает с
понятной ошибкой конфигурации вместо запутанного серверного сообщения
`VACUUM cannot run inside a transaction`.

## Сопоставление таблиц и столбцов

Имена источника и цели часто различаются. Оба сопоставления нечувствительны к регистру:

```yaml
barge:
  migration:
    table-mapping:
      LEGACY_USERS: app_users
    column-mapping:
      LEGACY_USERS:
        USER_ID: id
        FULL_NAME: name
```

- Таблицы, отсутствующие в `table-mapping`, загружаются в таблицу цели с тем же именем в нижнем
  регистре.
- `include-tables` и `exclude-tables` всегда сопоставляются по имени **источника**.
- Столбец цели, отсутствующий в источнике, допускается только если он nullable, имеет значение по
  умолчанию или является identity-столбцом. Каждый такой столбец логируется предупреждением;
  задайте `fail-on-unmapped-target-column=true`, чтобы это была ошибка.
- Столбец источника, отсутствующий в цели, по умолчанию валит планирование
  (`fail-on-missing-target-column=true`), чтобы данные не терялись молча. Включайте `false` только
  когда пропуск столбцов осознанный; тогда каждый пропущенный столбец логируется предупреждением.
  Целочисленный первичный ключ источника всё равно падает с отдельным сообщением, чтобы
  keyset-пагинация и ссылки в цели не ломались молча.
- Допустимая таблица источника без целевой таблицы по умолчанию валит планирование
  (`fail-on-missing-target-table=true`); для осознанно исключаемых таблиц используйте
  `exclude-tables`. Неизвестные имена в `include-tables` тоже валят планирование.
- Задача также падает, если сопоставление указывает на несуществующую таблицу или столбец цели,
  если сопоставление столбцов ссылается на несуществующий столбец источника, если два столбца
  источника сопоставлены одному столбцу цели или если две таблицы источника сопоставлены одной
  таблице цели.
- Ключ `table-mapping` или `column-mapping` для несуществующей таблицы источника даёт
  предупреждение в логе; ключи для исключённых таблиц не применяются.
- Имена таблиц и столбцов цели должны соответствовать шаблону неквотированного SQL-идентификатора
  `[A-Za-z_][A-Za-z0-9_$]*`. Квотированные идентификаторы с не-ASCII символами, ведущей цифрой или
  пробелами внутри отклоняются намеренно: каждый идентификатор подставляется в генерируемый SQL, и
  белый список сохраняет этот путь безопасным от инъекций. Сопоставьте такие объекты допустимому
  неквотированному имени.

## Параллельная загрузка

Независимые таблицы одного уровня по внешним ключам можно загружать параллельно через
`table-parallelism` (по умолчанию `1`, последовательно). Таблицы, связанные внешними ключами,
всё равно грузятся по уровням, родители раньше детей:

```yaml
barge:
  migration:
    table-parallelism: 4
```

`table-parallelism * range-parallelism` должно укладываться в `source.max-pool-size`, а
`table-parallelism * range-parallelism + 1` — в `target.max-pool-size` при выделенном `target.url`
(`+1` — соединение advisory-блокировки).

`range-parallelism` разбивает пространство числового первичного ключа одной таблицы на независимые
диапазоны и загружает их параллельно:

```yaml
barge:
  migration:
    range-parallelism: 4
    chunk-size: 5000
```

Каждый диапазон возобновляется со своего `MAX(key)` в цели при `resume-enabled=true`, поэтому
неудачную параллельную загрузку можно просто перезапустить. Таблицы без одного числового первичного
ключа всегда загружаются одним потоком. Функция требует ридера, реализующего `RangeRowReader`, и
писателя, поддерживающего возобновление диапазонов; встроенные ридер Oracle и писатель PostgreSQL
это поддерживают. Пользовательские бины без такой поддержки обнаруживаются и загружаются одним
потоком с предупреждением.

Диапазоны разбиваются по промежутку ключей. Загрузчик не выполняет предварительный `COUNT(*)` только
для оценки числа воркеров: пустые диапазоны стоят одного индексного запроса, а COUNT это лишний проход
по большой таблице. Сильно скошенное распределение ключей всё равно может сделать параллелизм
неравномерным; для таких таблиц используйте собственный ридер или `range-parallelism: 1`.

При выделенном `target.url` значение `table-parallelism * range-parallelism` должно укладываться в
`source.max-pool-size`, а `table-parallelism * range-parallelism + 1` — в `target.max-pool-size`
(дополнительное соединение удерживает advisory-блокировка); иначе проверка конфигурации падает.
Когда DataSource цели общий, эти проверки пулов пропускаются; starter логирует предупреждение, что
advisory-блокировка держит одно соединение и общий пул должен предоставлять достаточно соединений
для всех воркеров плюс запас для аудита и валидации. Обновления прогресса и аудита ограничиваются
примерно одной записью в секунду, поэтому сообщаемые прогресс и ETA приблизительны.

Параллельные диапазоны материализуют каждую страницу в памяти до освобождения соединения источника.
Большие LOB могут поэтому умножать память на `range-parallelism` и `chunk-size`.
`max-lob-page-bytes` (по умолчанию 64 MB) резервируется до материализации LOB, поэтому слишком
большой LOB завершает страницу с действенной ошибкой вместо риска `OutOfMemoryError`; уменьшите
`chunk-size`/`range-parallelism` или загружайте таблицы с LOB одним потоком
(`range-parallelism: 1`).

Повторы порций сверяются для таблиц с числовым ключом: перед повторной записью писатель считает
строки в `(after, lastKey]` в цели. Если предыдущая попытка закоммитилась, но клиент потерял ответ,
повтор пропускает дублирующую запись. Таблицы без одного числового первичного ключа и
пользовательские писатели без `TargetWriter.countKeysBetween` используют одну попытку, потому что
слепой повтор не идемпотентен.

Обычная загрузка диапазонов **не** ограничена `shutdown-timeout-seconds`: медленной, но
прогрессирующей таблице разрешено завершиться. Установите `range-load-timeout-seconds` в
положительное значение, если нужен жёсткий верхний предел для всех диапазонов одной таблицы;
значение по умолчанию `0` означает отсутствие ограничения. `shutdown-timeout-seconds` ограничивает
только ожидание очистки после сбоя или отмены.

При сбое или отмене загрузчик прерывает range-воркеры и ждёт их остановки до
`shutdown-timeout-seconds`. Если воркер всё ещё не завершился, задача падает с явной ошибкой,
пропускает компенсацию `failure-sql` и намеренно удерживает advisory-блокировку PostgreSQL до выхода
JVM, чтобы вторая миграция не могла начаться, пока старый воркер, возможно, ещё пишет. После такой
ошибки перезапустите процесс.

## Проверка sequence

После загрузки starter проверяет, что каждый identity/sequence столбец, о котором сообщает писатель
цели, находится на уровне `MAX(column)` или выше. Таблица пропускается, если у неё нет столбцов на
основе sequence или если настроенный писатель не предоставляет значения sequence. Установите
`validate-sequences=false`, чтобы отключить проверку; проверка контрольных сумм независима и может
оставаться включённой.

Перезапуск sequence только двигает её вперёд. Она никогда не откатывается назад, если уже ушла
вперёд, а пустая таблица оставляет sequence без изменений. Отрицательные ключи безопасны при
стандартном старте sequence: она может продолжать с `1`, потому что это уже выше загруженного
максимума. `MAX(column) = Long.MAX_VALUE` (или значение выше максимума sequence) завершает задачу
действенной ошибкой вместо переполнения; в этом случае задайте sequence вручную.

## Поведение миграции

- Целевые таблицы должны быть пустыми, если не задан `truncate-before-load` или `resume-enabled`.
- Строки вставляются; `COPY` используется, когда присутствует PostgreSQL JDBC, и количество
  скопированных строк сравнивается с размером порции. Без драйвера PostgreSQL писатель откатывается
  к JDBC-батчам и проверяет реальные счётчики обновлений, возвращённые драйвером.
- Каждая порция коммитится в собственной транзакции цели; это граница возобновления и ограничение
  пиковой скорости записи. Проверка выполняется после всех порций, поэтому задача, упавшая на
  проверке или отменённая после загрузки, оставляет уже закоммиченные строки в цели; используйте
  `truncate-before-load`/`resume-enabled` и чистую цель для повтора.
- Без пула соединений в classpath starter логирует предупреждение и откатывается к
  `DriverManagerDataSource`; тогда каждая порция открывает новое физическое соединение. В продакшене
  добавьте `spring-boot-starter-jdbc` или другой пуловой `DataSource`.
- Проверка контрольных сумм читает полностью таблицы источника и цели. При `validate-checksums=true`
  (по умолчанию) закладывайте примерно двойной объём read I/O относительно загрузки; отключите её,
  когда достаточно агрегированной проверки. Аддитивный мультимножественный хеш обнаруживает случайные
  повреждения, а не злонамеренного писателя.
- Агрегированная проверка по умолчанию включает `COUNT(DISTINCT column)`. На широких таблицах
  установите `validate-distinct-counts=false`; остальные проверки row/non-null/sum/min/max останутся.
- Сканирования источника и цели выполняются последовательно, сначала источник. Starter не
  распараллеливает их, чтобы не удваивать нагрузку на обе базы.
- Значения `json`/`jsonb` сравниваются контрольной суммой канонически (пробелы, порядок ключей и
  форматирование чисел нормализуются); агрегированная проверка проверяет строки и non-null count.
- Read-only сгенерированные целевые столбцы с одноимённым исходным столбцом проверяются после
  загрузки; расхождение вычисленного значения валит проверку.
- `runner.plan()` / `runner.plan(table)` строит тот же план без чтения строк и записи в цель.
  Запускайте до окна простоя, чтобы заранее увидеть ошибки покрытия и типов.
- Задача без выбранных таблиц по умолчанию падает (`fail-on-empty-plan=true`); прежнее поведение с
  предупреждением доступно через `fail-on-empty-plan=false`.
- `runAsync` отправляет задачу в ограниченную очередь (100 задач). Когда она полна, вызов падает с
  `MigrationConflictException`, а отклонённая попытка записывается в таблицу аудита.
- Значения identity/sequence сдвигаются за `MAX(id)` после загрузки и по умолчанию проверяются.
- `resume-enabled=true` продолжает с `MAX(primary key)`; таблицы без одного числового первичного
  ключа должны быть пустыми, либо включите `reload-non-resumable-tables=true`, чтобы при повторе
  очистить и перезагрузить только такие таблицы. Resume предполагает, что в цели уже лежит
  непрерывный префикс диапазона ключей: пропуск ниже `MAX(primary key)` не обнаруживается, если
  выключена проверка контрольных сумм.
- Keyset-пагинации нужен числовой первичный ключ, укладывающийся в 64 бита. Для ключей `NUMBER` с
  точностью выше 18 планировщик проверяет фактические `MIN`/`MAX`; таблица принимается, если каждое
  значение укладывается в `Long`, иначе планирование падает с действенной ошибкой. Пользовательские
  реализации `MetadataProvider`, не предоставляющие диапазон, сохраняют консервативное отклонение по
  объявленной точности.
- `post-load-sql` не выполняется, когда загрузка падает. `vacuum-after-load` выполняется после фазы
  проверки и также выполняется при `validate-after-load=false`; расхождение проверки, настроенное как
  фатальное, останавливает задачу до vacuum.
- One-shot режим выходит с `0` только когда статус `SUCCEEDED` и проверка прошла
  (`report.validated() == true`). Non-fatal mismatch (`fail-on-validation-mismatch=false`) или
  отключённая проверка выходят с `1`; в таблице аудита сохраняются `validated` и `source_scn` для
  приёмки.
- Встроенная проверка сравнивает значения источника и цели; финансовых бизнес-инвариантов она не
  знает. Добавьте бин `MigrationValidator` (и соберите его с встроенными через
  `CompositeMigrationValidator`), если нужны проверки дебет=кредит, восстановление баланса,
  сиротские строки или сверка по счетам.

## Рецепты развёртывания

### Одноразовый Kubernetes Job / Jenkins

Приложение-runner включает оба флага:

```yaml
spring:
  main:
    web-application-type: none

barge:
  migration:
    source:
      url: ${SOURCE_URL}
      username: ${SOURCE_USER}
      password: ${SOURCE_PASSWORD}
      schema: ${SOURCE_SCHEMA}
    include-tables:
      - APP_USERS
      - APP_ORDERS
    resume-enabled: true          # or truncate-before-load: true; not both
    validate-after-load: true
    fail-on-validation-mismatch: true
    source-guard:
      enabled: true
      require-idle: true
      fail-on-scn-change: true
    run-on-startup:
      enabled: true
      exit-after-completion: true
```

Приложение-runner это обычное приложение Spring Boot; [`samples/demo-app`](samples/demo-app)
даёт рабочий пример. Starter это библиотека, он не поставляет main-класс или драйверы баз данных.

Kubernetes Job:

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: barge-migration
spec:
  parallelism: 1
  completions: 1
  backoffLimit: 0
  template:
    spec:
      restartPolicy: Never
      terminationGracePeriodSeconds: 300
      containers:
        - name: barge
          image: registry.example.com/barge-runner:0.5.0
          envFrom:
            - secretRef:
                name: barge-secrets      # SOURCE_URL, SOURCE_USER, SOURCE_PASSWORD
            - configMapRef:
                name: barge-config       # SOURCE_SCHEMA
```

- Оставляйте `parallelism: 1` и `completions: 1`; advisory-блокировка допускает одну миграцию за
  раз.
- `terminationGracePeriodSeconds` должен превышать самую долгую порцию плюс
  `shutdown-timeout-seconds`. По SIGTERM starter отменяет работу между порциями и освобождает
  блокировку до выхода JVM.
- Повторный запуск требует `resume-enabled=true` (продолжить с `MAX(key)`) или
  `truncate-before-load=true` (чистая перезагрузка). Без обоих непустая цель быстро падает с понятной
  ошибкой.
- `backoffLimit: 0` часто правильный первый выбор: изучите упавший Job, устраните причину и
  перезапустите явно вместо слепых повторов.

Jenkins:

```groovy
withEnv(['SOURCE_URL=...', 'SOURCE_SCHEMA=APP']) {
  withCredentials([usernamePassword(credentialsId: 'barge-db',
                                    usernameVariable: 'SOURCE_USER',
                                    passwordVariable: 'SOURCE_PASSWORD')]) {
    sh './gradlew clean bootJar'
    sh 'java -jar build/libs/barge-runner.jar'
  }
}
```

JVM завершается с `0` только когда статус миграции `SUCCEEDED` и проверка прошла; фатальное
расхождение, нефатальное расхождение (`fail-on-validation-mismatch=false`), отключённая проверка,
конфликт блокировки или неудачный SQL-скрипт дают `1`. Результат проверки остаётся в
`report.validated` и колонке `validated` таблицы аудита.

### HTTP-эндпоинт (один экземпляр)

Starter намеренно не поставляет web-слой. В одноэкземплярном приложении добавьте тонкий контроллер:

```java
@RestController
@RequestMapping("/admin/migrations")
class MigrationController {

  private final MigrationRunner runner;

  MigrationController(MigrationRunner runner) {
    this.runner = runner;
  }

  @PostMapping
  ResponseEntity<JobSnapshot> start() {
    String jobId = runner.runAsync();
    return ResponseEntity.accepted().body(runner.getJob(jobId));
  }

  @GetMapping("/{jobId}")
  JobSnapshot status(@PathVariable String jobId) {
    return runner.getJob(jobId);
  }

  @DeleteMapping("/{jobId}")
  JobSnapshot cancel(@PathVariable String jobId) {
    return runner.cancel(jobId);
  }
}
```

- Оставляйте `parallelism: 1`: starter рассчитан на одну активную миграцию и глобальную
  advisory-блокировку.
- `runAsync` возвращается сразу; никогда не вызывайте `runAll()` из потока HTTP-запроса.
- `getJob` после перезапуска откатывается к таблице аудита. `cancel` работает на экземпляре,
  владеющем задачей; этот рецепт предполагает одну реплику.
- Защитите эндпоинт через Spring Security. У starter нет аутентификации, и он никогда не
  проксирует учётные данные источника.
- Отображайте `MigrationConflictException` в `409`, `MigrationJobNotFoundException` в `404`,
  `MigrationConfigurationException` в `400`, а `MigrationValidationException` в `422`.
- Полная асинхронная очередь также возвращает `MigrationConflictException`; отклонённая попытка
  записывается в таблицу аудита.

### Диагностика

| Симптом | Что проверить |
|---|---|
| `Another migration is already running (PostgreSQL advisory lock is held)` | другой runner держит `lock.key`; дождитесь его или остановите, не запускайте параллельный Job |
| `Target table ... is not empty` | выберите `truncate-before-load` или `resume-enabled`; они взаимоисключающие |
| `Unable to check active Oracle sessions` | выдайте `SELECT ON V_$SESSION` / `V_$DATABASE` или отключите `source-guard.require-idle` |
| `Primary key ... exceeds the 64-bit range` | фактические MIN/MAX не укладываются в `Long`; используйте более узкий ключ или собственный ридер |
| Job выходит с `1` после проверки | `fail-on-validation-mismatch=true` сделал расхождение фатальным; смотрите `report`/аудит `error_message` |
| SIGTERM убивает долгую миграцию | увеличьте `terminationGracePeriodSeconds`; используйте `resume-enabled`, чтобы перезапуск продолжил работу |
| Таблица аудита не создаётся | у пользователя цели нет прав DDL; создайте таблицу заранее и задайте `bootstrap.enabled=false` |

## Метрики и health

Обе интеграции необязательны и активируются только при наличии соответствующих классов и бинов:

- Micrometer: укажите приложению бин `MeterRegistry`; starter публикует
  `barge.migration.jobs{status=...}`, `barge.migration.rows.loaded` и `barge.migration.duration`.
- Actuator: при наличии `spring-boot-health` в classpath (приходит со starter Actuator)
  `bargeMigrationHealthIndicator` проверяет Oracle и PostgreSQL запросом `SELECT 1`.

Starter не подтягивает ни одну из этих зависимостей транзитивно.

## Переопределение бинов

Каждый внутренний компонент создаётся с `@ConditionalOnMissingBean`. Определите бин того же типа,
чтобы заменить его:

```java
@Configuration
class MigrationOverrides {

  /** Custom source metadata (for example, a restricted catalog view). */
  @Bean
  MetadataProvider metadataProvider(DataSource oracleSourceDataSource,
                                    JdbcTemplate oracleSourceJdbcTemplate,
                                    BargeMigrationProperties properties) {
    return new MyCatalogMetadataProvider(oracleSourceDataSource, oracleSourceJdbcTemplate, properties);
  }
}
```

Заменяемые типы: `MetadataProvider`, `RowReader`, `TargetWriter`, `TablePlanner`,
`MigrationValidator`, `OracleSourceGuard`, `ChunkRetryExecutor`, `MigrationAuditRepository`,
`MigrationEngine`, `MigrationRunner` и `TaskExecutor` с именем `migrationJobExecutor`.

`OracleToPostgresTypeMapper` это отдельный helper для генерации DDL по метаданным Oracle. Конвейер
данных его не вызывает, потому что целевые таблицы должны существовать заранее; переопределение
этого бина не меняет миграцию. Неограниченный Oracle `NUMBER` (unknown scale `-127`) отображается в
неограниченный `numeric`, Oracle `FLOAT`/`REAL`/`DOUBLE PRECISION` — в `numeric` без потери точности,
`BINARY_FLOAT`/`BINARY_DOUBLE` — в `real`/`double precision`, а Oracle `DATE` — в `timestamp`, чтобы
сохранить компонент времени.

## Таблица аудита

Создаётся идемпотентно в схеме цели:

```sql
CREATE TABLE IF NOT EXISTS migration_job (
  job_id VARCHAR(64) PRIMARY KEY,
  mode VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  requested_table VARCHAR(255),
  current_table VARCHAR(255),
  tables_total INTEGER,
  tables_completed INTEGER NOT NULL DEFAULT 0,
  rows_loaded BIGINT NOT NULL DEFAULT 0,
  error_message TEXT,
  validated BOOLEAN,
  source_scn BIGINT,
  started_at TIMESTAMP WITH TIME ZONE NOT NULL,
  finished_at TIMESTAMP WITH TIME ZONE,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
```

Имя таблицы настраивается через `barge.migration.audit.table-name` (по умолчанию `migration_job`);
таблица версии схемы называется `<table-name>_schema` (текущая версия схемы 2). При старте
применяются идемпотентные обновления `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`, поэтому таблица
аудита, созданная более старой версией, остаётся рабочей. `validated` хранит результат проверки
после загрузки, `source_scn` — снятый SCN Oracle на старте задачи. В `error_message` аудита значения
PostgreSQL COPY редактируются, а длина ограничена 4000 символами. При
`audit.recover-stale-jobs=true` (по умолчанию) старт помечает `RUNNING`-строки
с `updated_at` старше `audit.stale-after` (по умолчанию 24 часа) как `FAILED`, чтобы упавший процесс
не оставлял вечно активную задачу. Версия новее, чем поддерживает starter, даёт понятную ошибку
вместо записи в неизвестную схему. При `bootstrap.enabled=false` создайте обе таблицы (по DDL выше с
настроенным именем) до первого запуска.

## Ожидания к схеме

Starter мигрирует **данные**. Целевые таблицы должны уже существовать (например, созданные Flyway
или Liquibase). Для таблицы источника `APP_USERS` ожидается целевая таблица `app_users`; имена
столбцов сопоставляются без учёта регистра.

## Лицензирование драйвера Oracle

Драйверы Oracle JDBC распространяются по Oracle Free Use Terms and Conditions / лицензии OTN. Этот
проект не поставляет драйвер Oracle и не зависит от него транзитивно. Зависимость объявлена как
`<optional>true</optional>` в опубликованном POM; каждый потребитель должен сам получить и добавить
`ojdbc11` (или совместимый драйвер) и соблюсти условия Oracle.

Драйвер PostgreSQL необязателен по той же причине «принеси свой драйвер», хотя его лицензия
разрешительная.

## Тестирование

Набор тестов на Testcontainers входит в репозиторий starter и выполняется в CI мейнтейнера. Он **не**
публикуется внутри jar starter, поэтому приложения, добавляющие зависимость, не скачивают и не
запускают эти тесты. Потребители проверяют свою схему и данные своими тестами или одноразовым Job.

Из этого репозитория (требуется Docker):

```bash
./gradlew test             # unit and auto-configuration tests
./gradlew integrationTest  # Oracle Database Free + PostgreSQL Testcontainers
```

Интеграционный набор проверяет реальное поведение Oracle/PostgreSQL: матрицу типов, включая `CHAR`,
`RAW`, `CLOB`/`BLOB`, `TIMESTAMP WITH TIME ZONE` и интервалы, параллельную загрузку диапазонов с LOB,
порционирование, COPY, агрегированную проверку, полные контрольные суммы, канонизацию JSON, проверку
сгенерированных столбцов, возобновление, перезапуск identity, параллельную загрузку таблиц и
обновления схемы аудита. Образы CI — Oracle Database Free 23 и PostgreSQL 17; перед окном миграции
проверьте выбранный драйвер ojdbc на своей версии Oracle 11g/12c/19c.

## Версионирование и совместимость

Проект следует Semantic Versioning. Изменения публичного API документируются в
[CHANGELOG.md](CHANGELOG.md); релизы до 1.0 всё ещё могут содержать ломающие изменения, но каждое
указано явно. Jar объявляет `Automatic-Module-Name: io.github.baileyseye.migration`.

### Совместимость со Spring Boot

| Spring Boot | Starter | Статус |
|---|---|---|
| 4.2.x | 0.3.x | Поддерживается. Собирается и тестируется с 4.2.0 / Spring Framework 7.1.0. |
| 4.2.x | 0.2.x | Предыдущий релиз. Та же база Boot 4.2; обновитесь до 0.3.x ради исправлений по надёжности. |
| 3.5.x и раньше | 0.1.x | Legacy-линия. Публичные OSS-исправления безопасности для Spring 6.2/Boot 3.5 прекращены, поэтому 0.1.x сохраняет известные CVE Spring и Actuator. |

Boot 4.0/4.1 не покрыты CI. Опубликованный POM объявляет 4.2.0, поэтому используйте линию 4.2.x.

0.2.0 вносит ломающее изменение: Boot 4 перенёс `DataSourceAutoConfiguration`/`DataSourceBuilder` в
`spring-boot-jdbc`, а API health Actuator в `spring-boot-health`. Starter следует новым пакетам;
приложения на Boot 3.5 должны оставаться на 0.1.x и планировать обновление.

0.3.0 меняет поиск ключей в SPI `TargetWriter` и `RangeRowReader` с сентинела `Long.MIN_VALUE` на
`OptionalLong` и добавляет метод по умолчанию `AdvisoryLock.verify()`. Пользовательским реализациям
нужно возвращать `OptionalLong.empty()` для пустой таблицы или диапазона; метод по умолчанию
`verify()` сохраняет совместимость существующих реализаций блокировки на уровне исходного кода.

0.3.1 это патч-релиз для пути переподключения advisory-блокировки: очистка null-safe, когда
блокировку не удаётся захватить заново, кэш разрешённых таблиц обновляется при каждом планировании, а
полная асинхронная очередь сообщает один и тот же понятный конфликт вызывающему коду, таблице аудита и
состоянию задачи в памяти.

Опубликованный POM объявляет явные версии для четырёх API-зависимостей (Spring Boot autoconfigure
4.2.0, Spring Boot JDBC 4.2.0, Spring JDBC 7.1.0, SLF4J 2.0.20) и для необязательных интеграций
(ojdbc11 23.26.4.0.0, PostgreSQL 42.7.15, Spring Boot Health 4.2.0, Micrometer 1.18.0). Он **не**
импортирует `spring-boot-dependencies`. Starter не должен ограничивать весь граф зависимостей Boot
потребителя; используйте собственный BOM Spring Boot приложения и позвольте обычному разрешению
зависимостей выбрать старшую версию. Необязательные интеграции остаются `provided`/`optional` в POM и
никогда не подтягиваются транзитивно.

## Сборка и публикация

```bash
./gradlew build                  # unit tests, jar, sources jar and javadoc jar
./gradlew integrationTest        # Testcontainers: Oracle Database Free -> PostgreSQL (Docker required)
./gradlew publishToMavenLocal    # install the current snapshot locally
./gradlew publish                # publish a Maven Central compatible staging repository
./gradlew bundleRelease          # build build/central-bundle/*.zip
```

`./gradlew build` также запускает `integrationTest`; тест Testcontainers автоматически пропускается,
когда Docker недоступен. Checkstyle выполняется в рамках `check`. Версии зависимостей закреплены
`gradle.lockfile`; обновляйте их осознанно через `./gradlew dependencies --write-locks`.

Задача `publish` пишет в `build/staging-repo`. `bundleRelease` упаковывает его в zip для Maven Central
Portal. Настройте подпись GPG через свойства Gradle:

```properties
signingKey=<ascii-armored-key>
signingPassword=<passphrase>
```

Для релиза по тегу workflow GitHub Actions `.github/workflows/release.yml` выполняет подписанную
сборку, загружает бандл как артефакт, отправляет его в Central Portal с
`publishingType=AUTOMATIC`, когда настроен `CENTRAL_TOKEN`, и создаёт GitHub Release из
соответствующего раздела `CHANGELOG.md` (сгенерированные заметки служат запасным вариантом). Ручной запуск
`workflow_dispatch` собирает и загружает бандл, но не создаёт страницу релиза, потому что у него нет
тега. Обязательные секреты репозитория:

- `SIGNING_KEY`: приватный ключ GPG в ASCII-armored формате;
- `SIGNING_PASSWORD`: парольная фраза GPG;
- `CENTRAL_TOKEN`: токен пользователя Central Portal.

POM уже содержит метаданные лицензии, SCM и разработчика. Версия релиза берётся из тега `v*` (или из
входа `version` для ручных запусков) через `-PreleaseVersion`.

## Структура репозитория

```
src/main/java/io/github/baileyseye/migration
├── config/     properties + auto-configuration + startup hooks
├── core/       metadata, type mapping, readers, writers, planner, validation, engine
└── job/        runner, job state, audit repository

src/test/java  unit tests + Testcontainers integration test
samples/       standalone consumer example (not part of the build)
```

## Лицензия

Apache License 2.0. См. [LICENSE](LICENSE).
