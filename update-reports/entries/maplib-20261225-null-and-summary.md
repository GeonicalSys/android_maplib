---
id: maplib-20261225-null-and-summary
area: Синхронизация
kind: user
at: '2026-12-25T14:59:00+04:00'
title: Очистка полей и итог отправки фотографий
why: После очистки на сервере вместо пустого числа мог сохраниться ноль, а вместо пустого текста возвращалось прежнее значение. Фоновая проверка могла обнулить итог отправки.
covers:
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/util/ProjectSyncState.java
  - src/test/java/com/nextgis/maplib/map/NGWVectorLayerHistoryFieldsTest.java
  - src/test/java/com/nextgis/maplib/util/ProjectSyncStateTest.java
  - src/test/java/com/nextgis/maplib/map/Sync04RecoveryTest.java
---

При передаче правок приложение различает очищенное поле, ноль и пустую строку. Для старых отправок оно сверяет подтверждение с исходным запросом. Если все файлы уже переданы, следующая фоновая проверка с пустой очередью сохраняет на экране результат отправки.
