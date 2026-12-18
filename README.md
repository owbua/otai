# otai

Rezept-App für Android im Stil von Material 3 Expressive: Rezepte sammeln, kochen, Woche planen, einkaufen.
Ohne Google Play Services, ohne Tracking, ohne Konto – alle Daten bleiben auf dem Gerät.

<p>
  <img src="app/screenshots/1_uebersicht_fotos.png" width="200" alt="Übersicht">
  <img src="app/screenshots/2_rezept_foto.png" width="200" alt="Rezeptansicht">
  <img src="app/screenshots/3_kochen.png" width="200" alt="Kochansicht">
  <img src="app/screenshots/11_ueberrasch_mich.png" width="200" alt="Überrasch mich">
</p>

## Installieren

**Mit [Obtainium](https://github.com/ImranR98/Obtainium) (empfohlen, mit automatischen Updates):**
1. Obtainium installieren und öffnen.
2. „App hinzufügen“ → als Quelle `https://github.com/owbua/otai` eintragen → „Hinzufügen“.
3. „Installieren“ antippen. Neue Versionen meldet Obtainium von selbst.

**Ohne Obtainium:** die neueste `otai-v….apk` unter [Releases](https://github.com/owbua/otai/releases) herunterladen und öffnen.

Voraussetzung: Android 8.0 oder neuer.

> **Umstieg von „Kochbuch“:** otai ist für Android eine neue App. In der alten App unter
> ⋮ → Einstellungen → *Alle exportieren* ein Backup speichern, in otai unter ⋮ → Einstellungen →
> *Datei importieren* laden. Rezepte, Fotos, Notizen, Wochenplan, Einkaufsliste und Vorrat sind dann übernommen.

## Funktionen

- **Übersicht:** Suche über Titel, Tags und Zutaten; Filter (Favoriten, ≤ 30 Min, **Aus Vorrat**, häufigste Tags); Kacheln mit MaterialShapes oder eigenem Foto; Mehrfachauswahl (lange drücken) zum Löschen, Teilen oder Exportieren.
- **Rezeptansicht:** Portionen-Stepper mit skalierten Mengen, Zutaten zum Abhaken, Tipps, Nährwerte, Notizen; Foto antippen zum Zoomen.
- **Kochansicht:** ein Schritt pro Bildschirm, Zutaten „für diesen Schritt“, mehrere Timer parallel (mit Benachrichtigung), Display bleibt an.
- **Rückmeldung nach dem Kochen:** Bewertung, Mengen anpassen, Notiz – geänderte Mengen gehen direkt ins Rezept, dazu eine datierte Änderungsnotiz.
- **Wochenplan** mit begründeten Vorschlägen (Abwechslung, gemeinsame Zutaten, Favoriten, „lange nicht gekocht“).
- **Einkaufsliste** automatisch aus dem Plan, zusammengefasst und skaliert; **Vorrat** und Grundzutaten werden berücksichtigt; als Text teilen.
- **Überrasch mich:** zufällige Rezepte von chefkoch.de – passend zum Vorrat (einstellbar, wie viele Zutaten fehlen dürfen) oder ganz beliebig; fehlende Zutaten per Tipp auf die Einkaufsliste.
- **Import:** von Webseiten mit schema.org/Recipe (z. B. Chefkoch) per Link oder *Teilen → otai*, als JSON, als Rezept-Paket (ZIP mit Fotos) oder als Backup.
- **Export:** einzelne Rezepte als JSON, Auswahl als Rezept-Paket, alles als Backup-ZIP.
- **Rezepte mit KI umwandeln:** Der Prompt unter ⋮ → Einstellungen → *KI-Prompt kopieren* macht aus PDF, Foto oder Text ein importierbares Rezept.

## Kochen und Timer

Wenn du ein Rezept im Wochenplan öffnest, übernimmt die Kochansicht die geplante Portionszahl. Die Rückmeldung markiert genau diesen Eintrag als gekocht.

Koch-Timer laufen nach dem Schließen der Kochansicht weiter. Öffne das Rezept und starte die Kochansicht erneut, um sie zu pausieren oder zurückzusetzen. Android kann den App-Prozess beenden, ohne dass der nächste Alarm verloren geht. Nach einem Geräteneustart oder einem erzwungenen Stopp sind die Alarme nicht mehr aktiv.

Erlaube Benachrichtigungen für otai. Ab Android 12 kann Android zusätzlich nach dem Zugriff auf „Alarme & Erinnerungen“ fragen. Ohne diesen Zugriff können Alarme im Hintergrund verspätet eintreffen.

## Backups wiederherstellen

Unter **Einstellungen → Datei importieren** kannst du auch ZIP-Backups über 100 MiB öffnen. Während des Imports braucht otai Platz für eine temporäre Kopie der ZIP und die wiederhergestellten Dateien. Fotos liest die App einzeln. Eine ZIP darf bis zu 20.000 Einträge enthalten, jede einzelne Datei bis zu 20 MiB und alle JSON-Dateien zusammen bis zu 100 MiB.

Beim Zusammenführen bleiben vorhandene Einkaufs-Häkchen erhalten und die Häkchen aus dem Backup kommen dazu. Wählst du bei einem Rezeptkonflikt **Als Kopie**, verweist der importierte Wochenplan auf die Kopie. Fehlende Fotos und nicht lesbare Küchendaten meldet die App beim Import.

## Rezeptformat

Rezepte sind schlichte JSON-Dateien im Format `kochbuch-rezept/1` (der Name stammt aus der Zeit vor der Umbenennung und bleibt aus Kompatibilitätsgründen).
Beschreibung: [`rezept-format/SCHEMA.md`](rezept-format/SCHEMA.md), JSON-Schema: [`rezept-format/rezept.schema.json`](rezept-format/rezept.schema.json),
Beispiele: [`rezept-format/beispiele/`](rezept-format/beispiele), Prompt: [`rezept-format/claude-prompt.md`](rezept-format/claude-prompt.md).

## Internet und Datenschutz

Die App geht nur ins Netz, wenn du es auslöst: Import von einer Webseite, Foto von der Originalseite nachladen oder „Überrasch mich“.
Blockiert eine Seite einfache Abrufe, lädt die App sie unsichtbar in der System-WebView – wie ein Browser. Es gibt keine Analyse, keine Werbung und keinen eigenen Server.

## Selbst bauen

Voraussetzungen: JDK 17 oder neuer, Android SDK mit Plattform 37.

```bash
./gradlew testDebugUnitTest   # Unit-Tests, rendert Screenshots nach app/screenshots/
./gradlew assembleDebug       # Debug-APK
./gradlew assembleRelease     # Release-APK (ohne Release-Schlüssel mit dem lokalen Debug-Schlüssel signiert)
```

Technik: Kotlin, Jetpack Compose, material3 (Expressive), Navigation Compose, kotlinx.serialization; Screenshot-Tests mit Robolectric und Roborazzi. minSdk 26, targetSdk 36.

### Releases

Steht auf `main` eine neue `versionName` in `app/build.gradle.kts`, für die es noch kein Release gibt, veröffentlicht der Workflow [`release.yml`](.github/workflows/release.yml) automatisch eins:
Tests, signierter Release-Build, Signaturprüfung, Tag `vX.Y.Z` und GitHub-Release mit `otai-vX.Y.Z.apk`. Ein selbst gesetzter Tag `vX.Y.Z` startet denselben Ablauf.
Der Signaturschlüssel liegt nur als Repository-Secret vor (`OTAI_KEYSTORE_BASE64`, `OTAI_KEYSTORE_PASSWORD`), nie im Repo.

## Entstehung

otai ist mit [Claude Code](https://claude.com/claude-code) entstanden: Der Code wurde von der KI geschrieben, Ideen, Design-Vorgaben und Tests am Gerät kamen von mir.
Funktionsideen stammen unter anderem aus [openCook](https://github.com/oliexdev/openCook) (Web-Import, Wochenplan, Einkaufsliste) und [Voice](https://github.com/PaulWoitaschek/Voice) (Übergangsanimationen) – übernommen wurde nur die Idee, kein Code.

## Lizenz

otai steht unter der [GNU General Public License v3.0](LICENSE).

Enthaltene Fremdbestandteile:
- Schrift **Roboto Flex** – SIL Open Font License 1.1 ([`app/src/main/assets/RobotoFlex-OFL.txt`](app/src/main/assets/RobotoFlex-OFL.txt))
- **Material Symbols** (als Vektorpfade) – Apache License 2.0
