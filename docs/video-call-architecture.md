# Архитектура видеосвязи XLink

Этот документ фиксирует безопасный порядок добавления видеосвязи поверх существующего WebRTC-звонка. Видео не должно идти через `DataChannel`: медиа передаётся RTP-треком внутри уже существующего `PeerConnection`, а Firestore используется только для offer/answer и ICE-сигнализации.

## Границы компонентов

`MainActivity` остаётся владельцем пользовательского сценария и текущего `PeerConnection`, но создание и освобождение видео нужно вынести в отдельные компоненты:

- `VideoCallMediaMode` — аудио/видео режим, независимый от `VoiceMode` и Codec2;
- `VideoCaptureSession` — `Camera2Enumerator`, `VideoCapturer`, `SurfaceTextureHelper`, `VideoSource`, `VideoTrack`;
- `VideoRendererController` — EGL-контекст, local preview и remote renderer;
- `VideoCallSessionGuard` — защита callbacks по `callId`, `sessionId`, generation identity и generation `PeerConnection`;
- `SignalingDocuments` — необязательное поле `mediaMode`, старые клиенты трактуют неизвестный режим как audio.

До `createOffer()` / `createAnswer()` локальный video track должен быть добавлен в `PeerConnection`. Для первой версии смена audio-only ↔ video во время установленного звонка запрещается: mute камеры меняет `VideoTrack.setEnabled`, а не SDP.

## Жизненный цикл

1. Создать `VideoCallSessionToken` с новым поколением `PeerConnection` до запроса permission.
2. Сохранить этот token в `VideoCallPermissionRequest` и игнорировать результат, если token уже не текущий.
3. Запросить microphone и, для video, camera.
4. Создать camera capture и renderer на main thread.
5. Добавить audio/video tracks до SDP offer/answer.
6. В `onAddTrack` принять только track текущего token и подключить `VideoTrack` к remote renderer.
7. При завершении, logout, смене identity или замене PeerConnection сначала инвалидировать token, затем остановить capturer и освободить track/source/helper/renderer. Cleanup всегда передаёт конкретный token; безусловная очистка запрещена.

## Сигнализация и правила

Сначала обновляются `firestore.rules` и тесты правил: в существующие allowlist полей добавляются необязательные `mediaMode` и `answerMediaMode`, при этом текущий `mode` остаётся аудиопрофилем (`comfy`, `base`, `Xtream`). Затем клиент начинает писать новые поля. Старый клиент без `mediaMode` означает `audio`; видеорежим считается согласованным только если caller и answerer явно сообщили `video`. До такого согласованного изменения правил клиент не должен отправлять новые поля.

## Тестовые уровни

- JVM: режимы медиа, разрешения, backward compatibility, session ownership, stale callbacks и cleanup policy;
- Android/instrumented: camera permission, EGL/renderer, rotation, background/foreground, front/back camera;
- end-to-end: два устройства, offer/answer, TURN, ICE restart, отказ камеры, смена сети, завершение звонка;
- regression: существующие аудиорежимы, Codec2/DataChannel, фото и identity reactivation.

JVM-тесты не заменяют проверку камеры на устройствах. Для принятия видеосвязи обязательны два физических Android-устройства и сценарий с ограничивающим NAT.

## Критерии готовности MVP

- audio call работает без изменений;
- video SDP появляется только до offer/answer;
- старый callback не меняет новый звонок;
- камера освобождается после каждого пути завершения;
- отказ camera permission не ломает audio call;
- видео не сохраняется и не передаётся через Firebase;
- UI показывает корректное состояние при отсутствии local/remote video;
- ICE restart сохраняет локальный video track и текущий token.
