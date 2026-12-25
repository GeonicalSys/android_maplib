---
id: maplib-20261213-mvt-style
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:47+04:00'
title: Карта допускает ещё не назначенный стиль при добавлении слоя
why: Чтение текстовых свойств до появления стиля вызывало исключение.
covers:
- src/main/java/com/nextgis/maplib/map/MPLFeaturesUtils.java
- src/main/java/com/nextgis/maplib/map/VectorLayer.java
- src/test/java/com/nextgis/maplib/map/MPLFeaturesUtilsTest.java
---

Для слоя без текстового оформления не создаётся вымышленная подпись. После назначения стиля используются его поля и шаблон.
