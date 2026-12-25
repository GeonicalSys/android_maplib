---
id: maplib-20261213-upload-links
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:25+04:00'
title: Подтверждённый номер может использовать отдельную локальную связь
why: Повторное создание после подтверждения недопустимо, а замена чужой строки повредила бы собранные данные.
covers:
- src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
- src/main/java/com/nextgis/maplib/util/LegacyUploadLinks.java
- src/main/java/com/nextgis/maplib/util/LegacyUploadStore.java
- src/main/java/com/nextgis/maplib/util/UploadIdRemap.java
- src/test/java/com/nextgis/maplib/util/LegacyUploadLinksTest.java
---

Связь резервируется для конкретной операции и становится видимой после подтверждения в SQLite. Загрузка и отправка переводят идентификатор в нужную сторону. Вложения сохраняют привязку к родителю.
