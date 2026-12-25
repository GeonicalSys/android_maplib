---
id: maplib-20261213-basemap-io
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:48+04:00'
title: Мелкие части тайла записываются в пределах общего буфера
why: Длинная серия коротких записей задерживала холодную подготовку базовой карты.
covers:
- src/main/java/com/nextgis/maplib/map/TMSLayer.java
- src/main/java/com/nextgis/maplib/util/FileUtil.java
- src/test/java/com/nextgis/maplib/util/FileUtilUnzipEntryTest.java
---

Части одной записи ZIP объединяются в пределах существующего буфера. Проверены пустая и короткая запись, граница полного блока и неизменность байтов. Защита путей, проверка архива и штатные тайм-ауты сохранены.
