---
id: maplib-20261213-legacy-recovery
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:17+04:00'
title: Снимок очереди сохраняет исходную геометрию и версии файлов
why: Старые операции могли не иметь UUID, подтверждения транзакции или доступной истории.
covers:
- agent-system/knowledge/documentation/after-commit-ready-change-selection-and-full-clock-ownership.json
- agent-system/knowledge/maplib-module-manifest/manifest-key-components-ngwvectorlayer-66f4602770.json
- agent-system/provenance/structured-views.json
- docs/README.md
- docs/manifest.yaml
- src/main/java/com/nextgis/maplib/datasource/DatabaseHelper.java
- src/main/java/com/nextgis/maplib/map/FieldUploadRecovery.java
- src/main/java/com/nextgis/maplib/map/LegacyUploadRecovery.java
- src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
- src/main/java/com/nextgis/maplib/util/FeatureChanges.java
- src/main/java/com/nextgis/maplib/util/LegacyUploadStore.java
- src/main/java/com/nextgis/maplib/util/UploadAttachmentRemap.java
- src/main/java/com/nextgis/maplib/util/UploadOperationJournal.java
- src/test/java/com/nextgis/maplib/map/LegacyUploadRecoveryTest.java
---

Граница восстановления фиксируется в базе каждой карты. Сверка учитывает назначение, атрибуты и полную геометрию. Передача вложений использует подтверждённого родителя и проверенные байты. Новые редакции и отложенные поля получают собственные подтверждения. Недоказанное удаление остаётся отдельным намерением в истории.
