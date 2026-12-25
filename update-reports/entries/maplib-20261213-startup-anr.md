---
id: maplib-20261213-startup-anr
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:27+04:00'
title: Диагностика запуска различает длинный шаг и серию повторных чтений
why: Один стек зависания не показывает, сколько раз выполнялась операция.
covers:
- src/main/java/com/nextgis/maplib/map/TrackLayer.java
- src/main/java/com/nextgis/maplib/map/VectorLayer.java
- src/main/java/com/nextgis/maplib/util/MapRuntimeDiagnostics.java
- src/test/java/com/nextgis/maplib/util/MapRuntimeDiagnosticsTest.java
---

Для пространственного индекса, треков и SQLite видны число входов, длительность текущего участка и максимальное время завершённого шага. Наблюдение не читает данные объектов.
