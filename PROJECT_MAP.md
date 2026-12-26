# Карта XLink для следующих сессий

Проверено по рабочим файлам **2026-12-15**. Ветка `hardening/v2.0.5`, базовый коммит `45ac276` (`v2.0.4-beta`). В дереве есть незакоммиченные изменения и новые файлы: карта описывает их тоже, а не только HEAD. Версия исходников — `3.0`, versionCode `3000`; APK и публикация не выполнялись.

## Быстрый старт

1. Убедиться, что текущий каталог — эта рабочая копия: `git rev-parse --show-toplevel` и `git status --short --branch`.
2. Прочитать эту карту, [AGENTS.md](AGENTS.md), [.agents/mandatory-flow.md](.agents/mandatory-flow.md), [.agents/user-facing-rules.md](.agents/user-facing-rules.md) и [.agents/workflow.md](.agents/workflow.md). Для назначенной роли читать только её инструкцию.
3. Найти подсистему в таблице ниже; запросить символы и связи через Graphify; открыть только найденные исходники и тесты.
4. Проверить актуальность графа после изменений. При расхождении исходник — источник истины.

Корень выбранного проекта относительно каталога сессий: `caveman-caveman-c-users-root-codex/work/xlink-v2.0.4-beta/`. Каталоги `outputs/`, соседние сессии и старая копия `C:/Users/root/GitHub/xxxlinxxx` не являются модулями этого проекта.

## Что здесь работает

Android-мессенджер: зашифрованные сообщения через Firestore, голос и передача фото через WebRTC DataChannel, Codec2 через JNI, идентичность из фото и пароля, локальное защищённое хранилище, резервные копии и проверяемые обновления. Один Android-модуль `:app` и отдельный backend `functions/`.

```mermaid
flowchart LR
    Entry[AndroidManifest] --> Main[MainActivity: UI и координация]
    Main --> Identity[Идентичность и жизненный цикл сети]
    Main --> Messages[Обработка сообщений и квитанций]
    Messages --> Cloud[Firestore и Cloud Functions]
    Cloud --> Push[FCM service]
    Main --> P2P[WebRTC: голос и фото]
    P2P --> Audio[Codec2Bridge → JNI → Codec2]
    Main --> Local[SecurePrefs и BackupRepository]
    Main --> Updates[Подписанный манифест и проверка APK]
```

## Где искать изменения

Основной Kotlin-каталог **K**: [app/src/main/java/com/example/xxxlinkxxxclaude/](app/src/main/java/com/example/xxxlinkxxxclaude/).
Сервисы и платформенные адаптеры **P**: [app/src/main/java/com/example/p2pcodec2/](app/src/main/java/com/example/p2pcodec2/).
Имена файлов без полного пути в таблице относятся к указанному K или P.

| Задача | Начать здесь | Связанные владельцы и проверки |
|---|---|---|
| Запуск, экраны, контакты, чат | [K/MainActivity.kt](app/src/main/java/com/example/xxxlinkxxxclaude/MainActivity.kt): `onCreate`, `bindUI`, `openChat` | [activity_main.xml](app/src/main/res/layout/activity_main.xml), [strings.xml](app/src/main/res/values/strings.xml), [AndroidManifest.xml](app/src/main/AndroidManifest.xml) |
| Текст и гарантия сохранения до ACK | K: `IncomingTextMessageProcessor.kt`, `IncomingMessagePersistence.kt`, `MessagePacketCodec.kt` | MainActivity: `sendMessage`, `sendMessagePacket`, `handleMessagePacket`; одноимённые JVM-тесты |
| Доставка через облако и повтор квитанций | K: `CloudMessageDeliveryPolicy.kt`, `CloudDeliveryReceiptOutbox.kt`, `ChatLogCodec.kt` | MainActivity: облачные слушатели и запись квитанций; `firestore.rules`, `functions/index.js` |
| Фото по P2P | MainActivity: `sendPhotoOverChannel`, `handlePhotoPacket` | K: `PhotoPacketCodec.kt`, `IncomingPhotoCompletionProcessor.kt`, `IncomingPhotoFileStore.kt`; `transfers` используется для сигнализации |
| Голос, ICE и сигнализация | MainActivity: `initPeerConnection`, `startAudio`, `resetPeerConnection` | K: `PeerIceRenewal.kt`, `TurnCredentialProvider.kt`, `Codec2AudioSession.kt`, `CallAudioResources.kt`, `VoiceSession.kt`, `SignalingDocuments.kt`; P: `CallForegroundService.kt`, `Codec2Bridge.kt`; backend: `turn-credentials.js` |
| Идентичность и её миграция | K: `IdentityKeyDeriver.kt`, `PortableIdentityKeyDeriver.kt`, `ControlledIdentityMigration.kt` | `IdentityMigrationDesign.kt`, `IdentityMigrationRuntime.kt`, `SecureIdentityMigrationStore.kt`; backend `bindLocalId` |
| Выход и устаревшие сетевые callbacks | K: `IdentityNetworkLifecycle.kt` | MainActivity: `activateIdentityNetwork`, `deactivateIdentityNetwork`, `captureIdentityLease`, `ownerIsValid` |
| PIN, защищённые настройки, push | P: `SecurePrefs.kt`, `XxxFirebaseMessagingService.kt` | MainActivity: `openSecurePrefsAndInitialize`; `SecurePrefsCoordinatorTest.kt`; manifest и каналы уведомлений |
| Резервные копии | K: `BackupRepository.kt`, `BackupSnapshotCodec.kt`, `BackupEnvelopeCodec.kt`, `BackupSecretSelector.kt` | P: `BackupWorker.kt`; MainActivity: импорт/экспорт; тесты `Backup*Test.kt` |
| Автообновление | K: `UpdateManifest.kt`, `UpdateDownloader.kt`, `UpdateApkVerifier.kt`, `UpdatePolicy.kt`, `UpdateJobGate.kt` | MainActivity: диалоги и установка; [UPDATE_SIGNING.md](UPDATE_SIGNING.md); `Update*Test.kt` |
| Backend, доступ, группы, push, очистка | [functions/index.js](functions/index.js) | `binding-policy.js`, `group-policy.js`, `notification-tokens.js`, `retention-cleanup.js`, `turn-credentials.js`; [firestore.rules](firestore.rules), [firestore.indexes.json](firestore.indexes.json) |
| Нативный звук | [Codec2Bridge.kt](app/src/main/java/com/example/p2pcodec2/Codec2Bridge.kt) → [codec2_bridge.cpp](app/src/main/cpp/codec2_bridge.cpp) | [CMakeLists.txt](app/src/main/cpp/CMakeLists.txt) задаёт нужные исходники и генерацию codebook; внутренности `cpp/codec2/` читать только для задач кодека |

MainActivity содержит около 7 709 строк. Не читать его целиком при старте: сначала найти метод. В исходниках Android 39 Kotlin-файлов; самостоятельные политики/кодеки удобнее изучать вместе с их небольшими тестами.

## Контракты между подсистемами

- Реальный launcher-класс — `com.example.p2pcodec2.MainActivity`, хотя файл расположен в `com/example/xxxlinkxxxclaude/`. `namespace` и `applicationId` — `com.example.xxxlinkxxx`. Не выводить пакет из имени каталога.
- Текст: обработка → надёжное локальное сохранение → фиксация дубликата/ACK. Облачная квитанция имеет отдельную очередь повторов; не считать получение push подтверждением сохранения сообщения.
- Фото: байты идут по DataChannel и сохраняются локально; Firestore хранит сигнализацию. Файла `DirectPhotoTransfer.kt` в этой копии нет: старые инструкции с таким путём вести к MainActivity и обработчикам фото.
- `IdentityNetworkLifecycle` и владельцы операций защищают callbacks после смены идентичности/выхода; изменения асинхронного кода проверять через эти границы.
- Backend-изменения сверять с клиентом, `firestore.rules`, индексами и тестами. Коллекции: `bindings`, `bindingPublicKeys`, `users`, `notificationTokens`, `photoAccounts`, `messages`, `calls`, `receipts`, `transfers`, `groups`.
- Для правил нет разрешённого автоматического production-развёртывания. В README отдельно описаны незавершённые предпосылки регистрации новых идентичностей, миграции существующих данных и ограничения TURN.

## Как пользоваться графом

- [GRAPH_REPORT.md](graphify-out/GRAPH_REPORT.md) — сообщества, центральные узлы и найденные связи.
- [graph.html](graphify-out/graph.html) — интерактивная карта; библиотека визуализации загружается с unpkg CDN, поэтому для отображения нужен интернет. JSON и Markdown читаются локально.
- [graph.json](graphify-out/graph.json) — машинные данные; **не загружать весь файл в контекст**.
- [SNAPSHOT.json](graphify-out/SNAPSHOT.json) — база снимка, хеши входных файлов, ограничения и результаты проверки.
- [diagnostics.json](graphify-out/diagnostics.json) — численные ограничения структурного извлечения.

Команды выполняются из корня этого проекта:

```powershell
graphify def IncomingTextMessageProcessor
graphify tests IncomingTextMessageProcessor
graphify outline app/src/main/java/com/example/xxxlinkxxxclaude/IncomingPhotoCompletionProcessor.kt
graphify callers sendPhotoOverChannel
graphify query "CloudDeliveryReceiptOutbox" --depth 1 --budget 800
```

Использовать `def` / `callers` / `tests` для точного поиска, `query` для связей между файлами, `rg` для строк, конфигурации и форматов данных. Полезные имена запросов совпадают с символами таблицы; произвольный русский пересказ может не совпасть со словарём графа. `callers` сверять с `rg`: структурный извлекатель может пропускать вызовы внутри callback. Номера строк после изменений меняются. Отсутствие связи или теста в графе не доказывает их отсутствия в коде.

`--budget` — приблизительный лимит: Graphify 0.9.130 может вывести все рёбра сверх него. Для короткого контекста начинать с точных команд и глубины `--depth 1`.

После изменений кода: `graphify update .`. Для изменений документов запустить skill `/graphify . --update` с доступным агентом семантического разбора; для полной перестройки — `/graphify .` без `--update`. `--force` применять только после проверки ожидаемого удаления узлов. Обновить эту карту при переносе владельцев функций, смене команд или рабочих копий.

`SNAPSHOT.json` и `diagnostics.json` относятся к дате этой карты: обычная команда `graphify update .` их не обновляет. После обновления графа заново сохранить хеши, метаданные и диагностику, если новый граф публикуется как проверенный снимок; до этого старые sidecar-файлы не подтверждают его актуальность.

При переносе репозитория локальные `.graphify_root` и `.graphify_python` могут отсутствовать: заново разрешить корень и установленный интерпретатор по инструкции skill. Глобальная установка/доступность Graphify не является частью приложения. Не добавлять его в зависимости Android/backend.

## Что пропускать при обычном старте

Фильтр индекса — [.graphifyignore](.graphifyignore). Он исключает сборки, `.gradle/`, `.cxx/`, зависимости `node_modules/`, локальную конфигурацию, ключи, двоичные ресурсы, историю версий и стороннюю библиотеку `app/src/main/cpp/codec2/`. Краткая карта также не индексируется сама в себя. Ничего из этих каталогов не удалено.

Это фильтр поиска, а не запрет чтения: ресурсы нужны для UI, история — для релиза, Codec2 — для нативных задач. Секреты и ключи не переносить в карту или граф. Не читать весь `.agents/` и соседние каталоги сессий для каждой задачи.

## Проверки и источники конфигурации

| Область | Источник / команда |
|---|---|
| Kotlin: 34 JVM test-файла (включая `MessagingPolicyTest.kt`) | `app/src/test/java/com/example/xxxlinkxxxclaude/`; `.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin :app:lintDebug` |
| Backend: три unit-suite | `npm --prefix functions test` |
| Firestore: основной набор + ICE и security-target | `npm --prefix functions run test:rules`; `npm --prefix functions run test:rules:security-target` |
| Сквозные callable-тесты | `npm --prefix functions run test:callables` — Auth + Functions + Firestore, только demo-проект и доверенные тестовые reservations |
| Полный сценарий текущей копии | [scripts/verify.ps1](scripts/verify.ps1); устанавливает test-зависимости через `npm ci`; используется [.github/workflows/verify.yml](.github/workflows/verify.yml) |
| Backend scripts / Node | [functions/package.json](functions/package.json): Node 22; `npm --prefix functions run lint` проверяет синтаксис всех собственных `.js`, не выполняя их |
| Android plugins и версия приложения | [build.gradle.kts](build.gradle.kts), [app/build.gradle.kts](app/build.gradle.kts), [settings.gradle.kts](settings.gradle.kts) |
| Wrapper / зависимости | [gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties), [app/build.gradle.kts](app/build.gradle.kts) |

Корневой buildscript задаёт AGP `8.3.2`, Kotlin `1.9.23`; wrapper — Gradle `8.7`. Неиспользуемый шаблонный каталог версий удалён; единственная используемая запись Bouncy Castle перенесена в `app/build.gradle.kts` с прежними координатами и версией `1.84`, по принятому стилю остальных зависимостей. Версия AGP задаётся в корневом buildscript. CI задаёт Java 21; Android compile/target SDK 34 и min SDK 23 читать из модуля.

APK не создавать без прямого запроса пользователя. Для запрошенного релиза сначала обновлять оба файла истории: [en_Version.txt](en_Version.txt), [rus_Version.txt](rus_Version.txt).

## Границы достоверности

- Граф построен Graphify `0.9.130` по 119 входным файлам: 100 структурных и 19 документов. Три изменённых документа полностью обработаны через OmniRoute, 16 неизменённых семантических извлечений сохранены. OmniRoute сообщил 10 267 суммарных токенов; разбивка input/output недоступна.
- 40 увиденных файлов не поддержан сканером (включая XML, `firestore.rules`, properties); часть Gradle DSL не имеет полного структурного разбора. `.agents/registry.json`, `firebase.json`, `firestore.indexes.json` входят в снимок входов, но не имеют собственных узлов с source path. Поэтому manifest, layout, rules, конфигурацию и buildscript проверять отдельно.
- Статические связи помогают найти владельца, но не доказывают runtime-порядок или безопасность. Есть неразрешённые ссылки, петли и объединяемые связи между одинаковыми парами узлов; точные числа — в diagnostics. Диагностика итогового графа после слияния не измеряет ранее схлопнутые рёбра; отдельно сохранена `changed_raw_extraction` для изменённых входов. Важный маршрут подтверждать исходником и тестом.
- Отсутствующие `memory/`, `memory/security_findings.md` и `DirectPhotoTransfer.kt` удалены из активных маршрутов документации. Это не подтверждает отсутствие проблем безопасности: полного аудита в этой задаче нет.
- Итоговые результаты проверок чистки перечислены ниже. Проверка на физических устройствах, production-сервисы и выпуск APK в неё не входят.

## Изменения 3.0 и оставшиеся задачи

- Аудиоресурсы вынесены в `Codec2AudioSession` и `CallAudioResources`. Отказ разрешения, неинициализированное устройство и частичное создание ресурсов завершаются с очисткой; запись и воспроизведение освобождают свои Codec2-объекты после выхода из JNI.
- `VoiceSession` хранит кадры, номера и счётчики одного звонка. Закрытие атомарно запрещает дальнейшую отправку; старый поток захватывает свой DataChannel и не использует транспорт следующего звонка.
- Foreground-сервис запускается один раз для владельца звонка. Отказ системы передаётся только текущей сессии через неэкспортированный receiver; idle-peer не запрашивает микрофон. WebRTC source/track и частично созданные каналы освобождаются на всех путях завершения.
- `PeerIceRenewal` обновляет TURN и согласует restart только после объявления поддержки обеими сторонами. Ответчик ожидает инициативу offerer, чтобы не задевать обработчики старых фото-клиентов. Начальные offer/answer не перезаписываются; правила проверяют роли, состояние и поколение restart.
- Backend использует исправленные версии Admin/Functions. Добавлены реальные callable-тесты привязки зарезервированной идентичности, claim/device eviction и ролей группы; они включены в verify/CI.
- Сохраняются applicationId, форматы сохранённых данных, криптографические ключи/миграции, P2P-медиа и калибровка звука. Истории версий дополнены синхронными главами v3.0.

| Приоритет | Оставшаяся задача и источник |
|---|---|
| P0, до production | Доверенная регистрация новых идентичностей, миграция reservations и внешние ключи подписи: [README](README.md#production-rollout), [UPDATE_SIGNING.md](UPDATE_SIGNING.md). Тесты специально создают доверенные reservations в эмуляторе и не заменяют provisioning. |
| P1 | Проверить аудио, отказ foreground-сервиса, разрешения и закрытие Activity на физических устройствах Android 6/10/14+. Локальные JVM-тесты не исполняют HAL и ограничения OEM. |
| P1 | Два клиента с coturn на ограничивающем NAT: звонок и длинная фото-передача за пределами TTL, восстановление после сбоя, смешанные версии. Restart передаёт снимок SDP после тихого интервала; более поздние кандидаты в этот обмен не входят. |
| P1 | В production dependency tree audit показал 0; в инструментах разработки остаётся 21 advisory (6 high, 15 moderate). Для исправления нужен согласованный переход тестового Node/SDK/CLI; принудительные несовместимые overrides не применялись. [Backend checks](functions/test/README.md). |
| P2 | Исторические Android-замечания остаются в [lint baseline](app/lint-baseline.xml). Удаляются только доказанно устаревшие записи; зелёный lint не означает устранение всех старых замечаний. |
| P2 | MainActivity всё ещё крупный. Дальнейшие извлечения UI и сигнализации требуют отдельных поведенческих тестов. |

Полный `scripts/verify.ps1` завершился с кодом 0 под Node 22.24.0 и Java 21.0.10: 212 JVM-тестов в 34 suite, Kotlin compile, Android lint, 39 backend unit-тестов, 13 правил Firestore (включая restart), 20 security-target и 3 сквозных callable-теста, синтаксис 16 JavaScript-файлов и `git diff --check`. Из baseline удалены 46 записей: осталось 202, каждая сопоставлена с полной диагностикой по ID, сообщению, пути и исходной строке. Новые подавления не добавлены.

Индекс: 119 входных файлов (100 структурных + 19 документов), 1 995 узлов, 4 959 рёбер, 94 сообщества; хеши входов актуальны. HTML экспортирован, заново в браузере не открывался. Graphify остаётся средством навигации с известными пропусками callbacks, не доказательством безопасности или runtime-порядка.

Независимая проверка: нативный Overseer принял backend и TURN; замечания по аудио устранены, окончательный статический просмотр аудио через OmniRoute вернул PASS. Нативный финальный проход ограничен квотой сервиса. OmniRoute также использован для семантического обновления трёх документов. Физические устройства, реальный FCM, restrictive NAT/coturn и production не проверялись; APK, commit и push не выполнялись.
