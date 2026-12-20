---
id: maplib-20261220-server-pass
area: Синхронизация ВебГИС
kind: user
at: '2026-12-20T12:54:00+04:00'
title: Ограничены повторные подключения к недоступной ВебГИС
why: При недоступности одной ВебГИС приложение долго повторяло запросы для каждого слоя, задерживая остальные проекты.
covers:
  - agent-system/knowledge/maplib-module-manifest/manifest-key-components-ngwsyncio-3329ebfbdc.json
  - agent-system/knowledge/maplib-module-manifest/manifest-key-components-syncadapter-c362e19f10.json
  - agent-system/provenance/structured-views.json
  - docs/manifest.yaml
  - src/main/java/com/nextgis/maplib/datasource/ngw/SyncAdapter.java
  - src/main/java/com/nextgis/maplib/map/NGWVectorLayer.java
  - src/main/java/com/nextgis/maplib/util/NetworkUtil.java
  - src/main/java/com/nextgis/maplib/util/NgwServerPass.java
  - src/main/java/com/nextgis/maplib/util/NgwSyncIo.java
  - src/main/java/com/nextgis/maplib/util/NgwSyncProgress.java
  - src/test/java/com/nextgis/maplib/datasource/ngw/SyncAdapterServerTest.java
  - src/test/java/com/nextgis/maplib/util/NgwServerPassTest.java
---

После двух последовательных отказов подключения приложение откладывает оставшиеся слои этого сервера до следующего обмена. На каждое подключение по-прежнему отводится 45 секунд. Пользователь может прервать ожидание. Начатая отправка правок завершается по прежним правилам.
