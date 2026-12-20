---
id: maplib-20261220-attempt
area: Синхронизация
kind: user
at: '2026-12-20T10:03:00+04:00'
title: Учёт объёма попытки синхронизации
why: После перезапуска текущая очередь уже не показывает исходный объём отправки.
covers:
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/util/ProjectSyncState.java
  - src/main/java/com/nextgis/maplib/util/SyncWorkspaceSession.java
  - src/test/java/com/nextgis/maplib/util/ProjectSyncStatePublicationTest.java
  - src/main/java/com/nextgis/maplib/util/UploadOperationJournal.java
---

Для каждого слоя отдельно подсчитываются разные объекты и новые файлы в доступной к отправке очереди. Повторный вызов в рамках попытки не добавляет объём второй раз. Переходы в журнале связаны идентификатором операции. Данные формы, координаты и ответы сервера в новые строки не попадают.
