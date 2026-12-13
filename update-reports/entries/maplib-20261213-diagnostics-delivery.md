---
id: maplib-20261213-diagnostics-delivery
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:20+04:00'
title: В журнале операции сопоставляются маркер, запись базы и повтор отправки
why: Для поиска первого смещения точки требуется связать несколько асинхронных этапов.
covers:
- src/main/java/com/nextgis/maplib/map/MapDrawable.java
- src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
- src/main/java/com/nextgis/maplib/map/VectorLayer.java
- src/main/java/com/nextgis/maplib/util/FieldTrace.java
- src/main/java/com/nextgis/maplib/util/NetworkUtil.java
---

При включённой записи структурированные события связаны идентификатором операции. Фиксируются этап работы с картой, применение данных, граница транзакции и результат запроса без тела и параметров авторизации.
