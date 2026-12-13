---
id: maplib-20261213-sync01-sqlite
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T00:58:00+04:00'
title: Состояние снимка слоя проверяется и сохраняется вместе с данными
why: Прежнее сравнение могло пережить частичную запись или не заметить временное изменение при загрузке.
covers:
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/map/Sync01Shadow.java
  - src/main/java/com/nextgis/maplib/map/Sync01Store.java
  - src/main/java/com/nextgis/maplib/util/NGWUtil.java
  - src/main/java/com/nextgis/maplib/util/NetworkUtil.java
  - src/main/java/com/nextgis/maplib/datasource/ngw/CollectorProjectCompositionSync.java
  - src/test/java/com/nextgis/maplib/map/Sync01ShadowTest.java
---

Для двух проверочных проекций Android сверяет состав, поля и исходную геометрию в SQLite с загруженными данными. Подтверждение зависит от проекта, района, источника и серверной отметки. При конкурирующих правках приложение сохраняет очередь. Диагностика учитывает запросы и время проверки. Полное чтение остаётся обязательным.
