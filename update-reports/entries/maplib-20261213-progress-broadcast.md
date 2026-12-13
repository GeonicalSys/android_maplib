---
id: maplib-20261213-progress-broadcast
area: ЛИСА Mobile
kind: internal
at: '2026-12-13T19:39:45+04:00'
title: Уточнена граница отказа отправки прогресса Android
why: После исчезновения системного процесса сигнал отрисовки прогресса мог прервать работу.
covers:
- src/main/java/com/nextgis/maplib/util/NgwSyncProgress.java
- src/test/java/com/nextgis/maplib/util/NgwSyncProgressTest.java
---

Снимок прогресса сохраняется до отправки. Обработано только исчезновение системного процесса. При ошибках прав и других исключениях сохраняется прежний путь.
