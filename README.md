# Nooti ✨

Notas adhesivas para Android que podés fijar como widget en la pantalla de inicio.

## Funciones

- Crear, editar y borrar notas con 5 colores.
- Tareas con casilla (botón ✓): se tildan desde el editor, la tarjeta o el widget, y las hechas quedan tachadas.
- Recordatorios por tarea (botón 🔔) con fecha, hora y repetición diaria, semanal o mensual.
  La notificación trae «✓ Hecho» y «Posponer 10 min».
- Listas compartidas («📤 Compartir» → «Compartir lista»): se mandan por link y todos ven los cambios al instante
  (Firebase). Las fotos compartidas viajan achicadas a 320 px.
  Con la app cerrada, cada 15 minutos se revisan las listas y llega una notificación si alguien las cambió
  («✓ fideos», «+ arroz»).
- Adorno por nota (botón 📌 del editor): chinche o cinta en 5 colores, en el widget y en las tarjetas.
- «Ver notas»: todas las notas en mosaico de dos columnas.
- Agregar fotos dentro de la nota, de la galería o la cámara, justo donde está el cursor.
- Compartir una nota como imagen JPG («📤 Compartir»), tal como se ve en la app.
- Fijar cualquier nota como widget desde la app («📌 Fijar»).
- Widgets redimensionables desde 1x1 que muestran texto y fotos; se deslizan si la nota es larga.
- Tocar un widget abre su nota para editarla, con la opción «Cambiar nota».
- Banner de publicidad (AdMob) en la pantalla principal y compra única «Quitar publicidad» con Google Play.
- En inglés o en español según el idioma del celular (textos en `res/values` y `res/values-es`).

## Requisitos

- Android 8.0 (API 26) o superior.
- Para compilar: JDK 17 y el Android SDK (API 35).

## Compilar

```bash
./gradlew :app:assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

## Descargar el APK

La última versión está siempre en
https://github.com/gmatiascr62/Memio/releases/latest/download/Nooti.apk (sin cuenta de GitHub).

Cada push a `main` compila la app con GitHub Actions. El APK se descarga desde la
pestaña **Actions** → última ejecución de «Compilar APK Nooti» → artefacto **Nooti-APK**.

## Estructura

| Archivo | Qué hace |
| --- | --- |
| `SplashActivity.kt` | Pantalla de bienvenida. |
| `MainActivity.kt` | Lista de notas, editor y selección de nota para un widget. |
| `NoteStore.kt` | Lectura y guardado de notas e imágenes. |
| `MemoWidget.kt` | Proveedor del widget: dibuja la nota vinculada. |
| `NoteWidgetService.kt` | Filas deslizables del widget (texto, tareas e imágenes). |
| `WidgetActionActivity.kt` | Recibe los toques del widget: tildar una tarea o abrir la nota. |
| `Reminders.kt` | Alarmas y notificaciones de los recordatorios. |
| `Cloud.kt` | Listas compartidas en Firestore (compartir, sumarse, sincronizar). |
| `ListWatcher.kt` | Revisión de las listas compartidas cada 15 minutos (WorkManager) y notificación de cambios. |
| `firestore.rules` | Reglas de seguridad de Firestore (se pegan en la consola de Firebase). |
| `Ads.kt` | Publicidad de AdMob y consentimiento (Europa). Los códigos de AdMob están en `app/build.gradle.kts`. |
| `Purchases.kt` | Compra «Quitar publicidad» (producto `remove_ads` en Play Console). |
| `docs/privacidad.html` | Política de privacidad (https://memio-25c7d.web.app/privacidad). |
| `docs/unirse/` | Página del link de invitación, publicada en Firebase Hosting (https://memio-25c7d.web.app/unirse/) por `.github/workflows/hosting.yml`. |
| `PinWidgetReceiver.kt` | Vincula la nota con el widget recién fijado. |

Las notas se guardan como JSON en `SharedPreferences` (`notes` → `all_notes`). Cada nota
tiene `blocks`: texto e imágenes en orden. Las imágenes se copian achicadas a
`files/images/` y se borran cuando ninguna nota las usa. Cada widget guarda la nota que
muestra en `linked_<widgetId>`.
