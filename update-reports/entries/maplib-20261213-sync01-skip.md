---
id: maplib-20261213-sync01-skip
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T07:40:00+04:00'
title: Проверочная сборка пропускает повторную загрузку подтверждённых слоёв
why: На тестовом проекте повторный обмен тратит время на уже полученные объекты.
covers:
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/map/Sync01Store.java
  - src/main/java/com/nextgis/maplib/datasource/ngw/CollectorProjectCompositionSync.java
  - src/test/java/com/nextgis/maplib/map/Sync01ShadowTest.java
---

Только для двух слоёв без редактирования и фильтров проверяется свежий состав проекта, общая отметка, локальные строки и очередь под блокировкой SQLite. При любом сомнении сохраняется обычная обработка. Переключатель действует один проход.
