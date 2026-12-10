---
id: maplib-20261210-hidden-vector-identify
area: Мобильное приложение
kind: internal
at: '2026-12-10T00:23:21+04:00'
title: Идентификация векторных слоёв без фильтра видимости
why: Видимость управляет отрисовкой слоя, а поиск использует локальные данные векторного объекта.
covers:
- "agent-system/knowledge/documentation/direct-sqlite-originals-legacy-metadata-and-visible-only-identify.json"
- "agent-system/knowledge/documentation/visible-only-identify-and-direct-sqlite-diagnostics.json"
- "agent-system/knowledge/maplib-module-manifest/manifest-key-components-layeridentifypolicy-cc391da9df.json"
- "agent-system/knowledge/maplib-module-manifest/manifest-key-components-layeridentifypolicytest-1315540af0.json"
- "agent-system/provenance/structured-views.json"
- "docs/README.md"
- "docs/manifest.yaml"
- "src/main/java/com/nextgis/maplib/map/LayerIdentifyPolicy.java"
- "src/test/java/com/nextgis/maplib/map/LayerIdentifyPolicyTest.java"
---

Идентификация обрабатывает все загруженные векторные слои текущей карты. Поиск сохраняет правила проверки геометрии и права на выбранный объект.
