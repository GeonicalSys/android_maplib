---
id: maplib-20261212-sync01-district
area: ЛИСА Mobile
kind: user
at: '2026-12-12T23:38:00+04:00'
title: Смена района Collector применяется перед загрузкой объектов
why: После смены района приложение могло читать прежнюю выборку. Похожее название района могло привести к загрузке лишних объектов.
covers:
  - src/main/java/com/nextgis/maplib/map/LayerGroup.java
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/map/Sync01Shadow.java
  - src/main/java/com/nextgis/maplib/map/CollectorProjectMetadata.java
  - src/main/java/com/nextgis/maplib/datasource/ngw/CollectorProjectCompositionSync.java
  - src/main/java/com/nextgis/maplib/datasource/ngw/SyncAdapter.java
  - src/main/java/com/nextgis/maplib/util/DistrictFilterUtil.java
  - src/test/java/com/nextgis/maplib/map/Sync01ShadowTest.java
  - src/test/java/com/nextgis/maplib/util/DistrictFilterUtilTest.java
  - src/test/java/com/nextgis/maplib/datasource/ngw/CollectorProjectCompositionSyncTest.java
  - src/main/java/com/nextgis/maplib/datasource/ngw/CollectorResource.java
---

Приложение сверяет район проекта и проверяет полные названия в списке районов объекта. При снятии фильтра следующий полный обмен получает весь доступный слой. Диагностическая проверка сверяет общую отметку с полной загрузкой и составом ID районной выборки. Загрузка выполняется и при совпадении.
