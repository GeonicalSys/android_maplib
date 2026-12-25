---
id: maplib-20261225-sync-recovery
area: Синхронизация
kind: user
at: '2026-12-25T02:36:00+04:00'
title: Восстановление отправки и защита полевой версии
why: При потере ответа устройства могли повторять отправку, пропускать полученные изменения или затереть поля, изменённые в офисе.
covers:
  - src/main/java/com/nextgis/maplib/map/FieldUploadRecovery.java
  - src/main/java/com/nextgis/maplib/map/LegacyUploadRecovery.java
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/map/RecoverySelection.java
  - src/main/java/com/nextgis/maplib/util/LisaHistoryFields.java
  - src/main/java/com/nextgis/maplib/util/NgwFeatureTransaction.java
  - src/main/java/com/nextgis/maplib/util/ProjectSyncState.java
  - src/main/java/com/nextgis/maplib/util/SyncWorkspaceSession.java
  - src/main/java/com/nextgis/maplib/util/UploadAttachmentRemap.java
  - src/main/java/com/nextgis/maplib/util/UploadOperationJournal.java
  - src/main/java/com/nextgis/maplib/util/UploadRecoveryJournal.java
  - src/main/java/com/nextgis/maplib/util/UploadTransactionJournal.java
  - src/test/java/com/nextgis/maplib/map/AutomaticRecoveryTest.java
  - src/test/java/com/nextgis/maplib/map/FieldUploadRecoveryTest.java
  - src/test/java/com/nextgis/maplib/map/LegacyUploadRecoveryTest.java
  - src/test/java/com/nextgis/maplib/map/NGWAttachmentUploadAckTest.java
  - src/test/java/com/nextgis/maplib/map/NGWVectorLayerFullSnapshotHttpStatusTest.java
  - src/test/java/com/nextgis/maplib/map/NGWVectorLayerHistoryFieldsTest.java
  - src/test/java/com/nextgis/maplib/map/NGWVectorLayerUploadAckTest.java
  - src/test/java/com/nextgis/maplib/map/Sync04RecoveryTest.java
  - src/test/java/com/nextgis/maplib/util/NgwFeatureTransactionTest.java
  - src/test/java/com/nextgis/maplib/util/ProjectSyncStateTest.java
---

Свежая правка отправляется сразу. Для слоя с историей учитывается эпоха. При восстановлении приложение проверяет прежнюю операцию, координаты, значения и фото. Если при восстановлении есть риск перезаписи, оно сохраняет отдельный полевой вариант и учитывает его при следующей попытке. Незавершённое чтение не сдвигает границу полного обмена.
