---
id: maplib-20261207-sync-attempt-observations
area: Мобильное приложение
kind: internal
at: '2026-12-07T13:55:00+04:00'
title: Этапы обмена слоем для диагностики синхронизации
why: Android должен связать HTTP-ошибку и подтверждённые отправки с тем слоем и проектом, которые их выполняли.
covers:
- src/main/java/com/nextgis/maplib/datasource/ngw/SyncAdapter.java
- src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
- src/main/java/com/nextgis/maplib/util/SyncWorkspaceSession.java
---

Владелец SyncWorkspaceSession может получить этап, ID слоя, наблюдаемый статус
HTTP, идентификатор запроса при наличии, номер повтора и тип исключения.
Отдельные отметки фиксируют подтверждённую обработку отправок объектов
и вложений. Темп приложения при загрузке большого снимка измеряется также
по порциям прочитанных или применённых данных. Ошибки получателя наблюдений
остаются в журнале и не меняют работу синхронизации.
