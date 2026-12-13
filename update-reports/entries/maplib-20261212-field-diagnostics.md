---
id: maplib-20261212-field-diagnostics
area: Данные и карта Android
kind: internal
at: '2026-12-12T12:04:00+04:00'
title: Диагностические события карты, сети и хранилища
why: Нужно сопоставить действия пользователя с результатами запросов и транзакций
covers:
  - src/main/java/com/nextgis/maplib/location/GpsEventSource.java
  - src/main/java/com/nextgis/maplib/map/Layer.java
  - src/main/java/com/nextgis/maplib/map/MapDrawable.java
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/map/TrackLayer.java
  - src/main/java/com/nextgis/maplib/map/VectorLayer.java
  - src/main/java/com/nextgis/maplib/util/CoordinatePointLayerImporter.java
  - src/main/java/com/nextgis/maplib/util/FieldTrace.java
  - src/main/java/com/nextgis/maplib/util/LayerDatabaseTransaction.java
  - src/main/java/com/nextgis/maplib/util/MapRuntimeDiagnostics.java
  - src/main/java/com/nextgis/maplib/util/NetworkUtil.java
  - src/main/java/com/nextgis/maplib/util/ProjectSyncState.java
---

FieldTrace передаёт приложению этапы работы с картой, слоями, сетью, позиционированием и БД только при подключённом приёмнике. Библиотека не сохраняет и не отправляет отчёты.
