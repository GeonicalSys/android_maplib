---
id: maplib-20261225-local-archive-owner
area: Синхронизация
kind: user
at: '2026-12-25T04:44:00+04:00'
title: Сохранение полевой версии и проверка результата при восстановлении
why: При потере ответа сервера повтор мог создать вторую запись или затереть правку из офиса.
covers:
  - src/main/java/com/nextgis/maplib/map/LegacyUploadRecovery.java
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/util/LegacyUploadStore.java
  - src/test/java/com/nextgis/maplib/map/LegacyUploadRecoveryTest.java
  - src/test/java/com/nextgis/maplib/map/Sync04RecoveryTest.java
---

Для восстановленного проекта очередь привязывается к прежнему серверу. Приложение проверяет геометрию и значения, сохраняет обе версии при расхождении и автоматически получает результат начатой транзакции. Неполная выборка не даёт права на повтор.
