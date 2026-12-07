# AniSentinel

Aktueller Debug-Build: **v0.25.28 (VersionCode 80)**. AniWorld V2 liefert Kalendertermine, das Freigabesignal für einzelne Sprachspuren und Terminverschiebungen über den aktuellen FAQ-Beitrag. [APK auf GitHub](https://github.com/schmitt627235-prog/AniSentinel/releases/tag/v0.25.28-aniworld-v2) · [Release Notes](RELEASE_NOTES_0.25.28.md)

„Heiß erwartete Titel“ zeigt reale, noch nicht gestartete Anime nach AniList-Popularity, bietet dynamische Saisonfilter und führt zu einer eigenen Future-Detailseite. Titelbezogene Anime2You-Meldungen werden automatisch aktualisiert und auf Trailer/Teaser, Starttermine, Verschiebungen, Disc-Releases sowie Anbieter-/Lizenzmeldungen derselben Staffel begrenzt. Die vier Einstellungsbereiche Kalender, Sync & Backup, Datenschutz und Anbieter bleiben funktionsfähig.

AKIBA PASS wird für von JustWatch zugeordnete Titel über öffentliche Produktseiten geprüft; bestätigte kaufbare Staffeln und Episoden erhalten Anbieterlinks. Apple TV wird über eine eindeutige JustWatch-DE-Anbieterreferenz zugeordnet. Staffeln und Folgen stammen aus der öffentlichen Apple-TV-Ansicht und ihren nachgeladenen Metadatenseiten. Solche Katalogeinträge sind **keine bestätigte Abspiel- oder Apple-TV+-Abo-Verfügbarkeit**. Nicht bei Apple gelistete Folgen werden weder aus AniWorld noch aus JustWatch ergänzt. Ein unvollständiger Abruf ersetzt keinen vollständigeren bestätigten Katalog. Der Debug-Signaturschlüssel bleibt ausschließlich lokal außerhalb des Repositories.

Der Bereich **Entdecken** zeigt aus dem deutschen JustWatch-Datenbestand nur sicher als Anime erkannte Serien und Filme sowie ausdrücklich belegte Live-Action-Adaptionen. Der allgemeine JustWatch-Film- und Serienkatalog wird dort nicht angeboten.

> ⚠️ **Entwicklungs- und Testversion:** AniSentinel befindet sich in aktiver Entwicklung. Externe Webseiten und inoffizielle Schnittstellen können sich ändern; Provideradapter und historische Importe werden weiterhin mit realen Releases validiert.

## Was ist AniSentinel?

AniSentinel ist eine native Android-App für deutsche Anime-Releasetermine. Sie bündelt aktuelle und historische Termine, Favoriten, Countdown-Anzeigen, Providerzuordnungen und Benachrichtigungen in einer responsiven Jetpack-Compose-Oberfläche.

Releaseinformationen verschiedener Quellen werden über eine kanonische Identität aus Titel-ID, realer Staffel, Folge und Sprachfassung verbunden. AniWorld-, JustWatch- und Provider-IDs bleiben Herkunftsnachweise und dürfen weder Verschiebungen noch Verfügbarkeit auf eine andere Episode übertragen.

## Screenshots

| Startseite | Kalender |
|---|---|
| ![Startseite](docs/screenshots/01_startseite.png) | ![Kalender](docs/screenshots/02_kalender.png) |

| Favoriten – Aktuell | Favoriten – Demnächst |
|---|---|
| ![Favoriten – Aktuell](docs/screenshots/03_favoriten_aktuell.png) | ![Favoriten – Demnächst](docs/screenshots/04_favoriten_demnaechst.png) |

| Favoriten – Season | Heiß erwartet |
|---|---|
| ![Favoriten – Season](docs/screenshots/05_favoriten_season.png) | ![Heiß erwartete Titel](docs/screenshots/06_heiss_erwartet.png) |

| Benachrichtigungen | Seitenmenü |
|---|---|
| ![Benachrichtigungen](docs/screenshots/07_benachrichtigungen.png) | ![Seitenmenü](docs/screenshots/08_sidemenue.png) |

## Hauptfunktionen

- deutscher Anime-Releasekalender mit getrennten `GER_SUB`- und `GER_DUB`-Einträgen
- Startseite, Kalender, Favoriten, Entdecken, Einstellungen und Detailansicht
- sekundengenaue Countdowns aus fester Zielzeit ohne Drift
- stille Release-Prüfstarts sowie deduplizierte Availability- und technische Fehlermeldungen
- provider-first Verfügbarkeitsprüfung über öffentliche Crunchyroll-, Netflix-, Disney+-, ADN- und ANIVERSE-Metadaten
- AniWorld als Quelle aktueller deutscher Termine und als letzter technischer Fallback
- historische Crunchyroll-Termine für gezielt synchronisierte Monate
- News- und Verschiebungssignale über Anime2You
- sichere HTTPS-Deep-Links zu real ermittelten Providerseiten
- Room als alleinige lokale UI-Datenbasis; DataStore für Einstellungen
- reale JustWatch-DE-Titelmetadaten für Handlung und Genres sowie Studioangaben, sofern die öffentliche Quelle sie eindeutig liefert
- Pull-to-Refresh in den datenabhängigen Hauptansichten; bestehende Room-Daten bleiben bei Netzwerkfehlern sichtbar
- kanonische Anime-Staffeln getrennt von providerabhängigen Staffelnummern
- persistente Providerwahl pro Anime und Staffel; die Episodenansicht übernimmt die reale Staffel-/Saga-Struktur des gewählten Direktanbieters
- globale, rückwärtskompatible Sichtbarkeitsfilter für Crunchyroll, ADN, Netflix, Disney+ und aniverse
- Kalenderfilter für Sprachfassung, vergangene Termine und Favoriten
- versionierter lokaler JSON-Export/-Import über Androids System-Dateiauswahl, einschließlich eines auswählbaren AniList-Bestands für „Heiß erwartete Titel“
- lokale Datenschutzübersicht mit Berechtigungsstatus und bestätigungspflichtiger Löschung von Nutzerdaten
- „Heiß erwartete Titel“ aus AniLists dokumentierter GraphQL-API: ausschließlich `NOT_YET_RELEASED`, Popularity-Ranking, 24-Stunden-Cache und ehrlicher DACH-Lizenzstatus

### Heiß erwartete Titel

AniList liefert für diesen getrennten Future-Bereich Nutzerinteresse, Status, geplanten Start, Cover, Format, Studio und Fortsetzungsbeziehungen. Die Sortierung entspricht absteigend der echten AniList-Popularity; die UI bezeichnet diese Zahl deshalb als vorgemerkte Nutzer und nicht als Stimmen. Laufende Titel werden nicht in dieser Liste geführt.

Der Liveabruf erfolgt über AniLists offiziellen GraphQL-Endpunkt. Da AniList die öffentliche API zeitweise mit HTTP 403 und dem Hinweis auf schwere Stabilitätsprobleme deaktiviert, enthält die APK zusätzlich den letzten erfolgreich geprüften AniList-Grundbestand. Eine frische Installation zeigt dadurch auch während eines API-Ausfalls Titel statt `Alle (0)`. Ein späterer erfolgreicher Liveabruf ersetzt diesen Bestand automatisch; Pull-to-Refresh bleibt ein echter Aktualisierungsversuch. Der aktuelle Bestand kann außerdem im lokalen Backup mitgesichert und nach einer Neuinstallation wiederhergestellt werden.

Die automatische AniSearch-Anreicherung ist derzeit aus dem regulären Produktivabruf genommen. Reale Gerätetests erhielten bereits beim ersten normalen Inhaltsrequest HTTP 429, ohne `Retry-After`; weitere Requests wurden von AniSentinel korrekt durch einen globalen Cooldown verhindert. Für Anime-Metadaten steht zudem keine allgemein freigegebene offizielle API bereit. AniSentinel versucht deshalb weder, das Limit zu umgehen, noch AniSearch durch Browser-Imitation, Proxys oder wiederholte Requests zu belasten. Der vorbereitete konservative Titel-, Staffel- und Cour-Abgleich bleibt gekapselt im Quellcode und wird wieder produktiv eingebunden, sobald für das Projekt ein zulässiger AniSearch-API-Zugang bereitsteht.

Eine DACH-Bestätigung entsteht ausschließlich durch den deutschen Eintrag innerhalb dieses regionalen Blocks. Publisher und `Veröffentlicht` werden aus demselben Ländereintrag gelesen. `dachAvailableFrom`, `sourceObservedAt` und `firstDetectedAt` bleiben getrennt, damit ein Erkennungsdatum niemals als Verfügbarkeitsbeginn erscheint. Suchtreffer, Detail-HTML sowie positive und negative Nachweise werden begrenzt gecacht; HTTP 429 oder Zugriffssperren stoppen die Anreicherung, ohne gültige Cachewerte zu löschen.

### Release-Lifecycle und Providerwahl

Ein überfälliger Release bleibt nur während seines fachlich relevanten Beobachtungsfensters im engen AUTO-Watcher. Ein bekannter Episodennachfolger beendet den alten Watcher nach einer kurzen Karenz; spätestens nach 24 Stunden wird ein weiterhin unbestätigter Eintrag als `STALE_UNCONFIRMED` geführt. Dabei wird weder Verfügbarkeit erfunden noch eine technische Push-Meldung erzeugt. Historien- und Providerbackfills dürfen den Status später weiterhin korrigieren.

Technische Providerfehler werden pro Provider persistent gezählt. Eine sichtbare Systemmeldung ist frühestens nach drei aufeinanderfolgenden Fehlern über mindestens zehn Minuten möglich. Ein sechs Stunden langer providerweiter Cooldown verhindert, dass ein einzelner Crunchyroll-Ausfall für jeden Favoriten eine eigene Meldung erzeugt. `AVAILABLE` oder `NOT_AVAILABLE_YET` setzt den Fehlerzustand zurück.

Room trennt `AnimeSeason`, `ProviderSeasonMapping` und `ProviderPreference`. Eine manuelle Staffelwahl hat Vorrang, danach folgt eine Anime-Vorgabe, anschließend ein für die konkrete deutsche Staffel bestätigtes Crunchyroll-Angebot und erst danach ein anderer bestätigter DACH-Anbieter. Fehlt ein belegtes Angebot, zeigt die App dies ehrlich an.

### JustWatch-Metadaten

Bei einem eindeutig zugeordneten deutschen JustWatch-Katalogtitel speichert AniSentinel Handlung, Genres und vorhandene Produktionsangaben lokal in Room. Bereits gespeicherte stabile JustWatch-IDs werden bevorzugt; ohne ID gilt ein konservativer Abgleich aus Titel, Jahr und Inhaltstyp. Mehrdeutige Kandidaten bleiben leer, damit beispielsweise `One Piece` und `One Piece (2023)` nicht vermischt werden.

Dieser Metadatenweg ist strikt von der Episodenprüfung getrennt: JustWatch ordnet Titel und Streaminganbieter zu, bestätigt aber weder eine konkrete Episode noch deren deutsche Sprachfassung.

### Manuelles Aktualisieren

Pull-to-Refresh synchronisiert die für die sichtbare Ansicht relevanten Daten aus den aktivierten Quellen. Fällige, noch nicht bestätigte Favoriten können dabei direkt beim Anbieter geprüft werden. Bereits bestätigte Episoden werden nicht unnötig erneut geprüft; der manuelle Refresh startet keine historischen Watcher oder künstlichen Due-Ereignisse.

### Favoriten-Kategorien

Beim Hinzufügen oder Wiederherstellen eines Favoriten startet AniSentinel automatisch einen persistenten historischen Backfill. Der Zustand wird pro Favorit in Room gespeichert und nach App- oder Geräteneustarts fortgesetzt. Erst ein real importierter oder sicher angereicherter Crunchyroll-/ADN-Termin schließt den Backfill ab. Fehlende Providerzuordnungen und technische Fehler bleiben wiederholbar, sodass `Abgeschlossen` ohne alte Screenshots oder gespeicherte Kategoriezuordnungen aus echten Release-Daten neu entstehen kann.

- **Aktuell:** mindestens ein konkreter Release liegt heute
- **Demnächst:** kein heutiger, aber ein konkreter zukünftiger Release ist bekannt
- **Abgeschlossen:** mindestens ein vergangener Release ist bekannt und es gibt weder heute noch zukünftig einen konkreten Termin

Historische Crunchyroll-/ADN-Releases zählen für diese UI-Kategorisierung als reale Historie. Sie bleiben gleichzeitig strikt von Alarmen, Benachrichtigungen, AUTO-Watcher, WorkManager-Prüfungen und Fallbacks ausgeschlossen. Wird später ein neuer konkreter Termin importiert, wechselt der Titel automatisch von „Abgeschlossen“ zu „Demnächst“.

## Datenschutzfreundlich – kein Login erforderlich

AniSentinel benötigt keinen Crunchyroll-, ADN-, AniWorld-, Anime2You- oder JustWatch-Login. Die App speichert keine Streaming-Passwörter, Account-Cookies oder persönlichen Sitzungstokens. Sie ruft öffentlich beziehungsweise anonym erreichbare Metadaten ab und speichert Favoriten, Termine und Einstellungen lokal auf dem Gerät.

Das ist kein Versprechen, dass keinerlei Netzwerkdaten übertragen werden: Bei einer Synchronisation verbindet sich die App mit den unten dokumentierten Quellen. Es gibt keine Wiedergabe-, Download-, DRM- oder Streamingfunktion.

## Verschiebungen

Kurze Einzelverschiebungen gelten nur für die konkret betroffene Folge. Bei einer Pause von mindestens zwei Wochen oder unbekannter Wiederaufnahme wird der alte Wochenrhythmus nicht fortgeschrieben. Ein neuer Sendetag beziehungsweise eine neue Uhrzeit wird erst aus einem realen Quelltermin nach der Pause übernommen.

AniSentinel ermittelt den aktuellen Beitrag „Animeverschiebungen“ über die [AniWorld-Startseite](https://aniworld.to/) und übernimmt dort auch Datumsangaben mit explizitem Jahr. Aktuelle Meldungen erscheinen dauerhaft aus Room unter „Entdecken & Mehr → Verschiebungen“ mit interner Detailansicht und einem getrennten Link zur Originalmeldung.

Wenn Titel, Staffel, Episode und deutsche Sprachfassung eindeutig zu einem vorhandenen Release passen, erscheint der Zustand zusätzlich direkt im Kalender, bei Favoriten, auf der Startseite und in der Detailansicht. Der ursprüngliche Termin bleibt nachvollziehbar. Ein belastbarer Ersatztermin wird gespeichert und neu geplant; ohne Ersatztermin werden Due-Alarm, AUTO-Prüfung und Fallback gestoppt.

GER SUB und GER DUB werden getrennt behandelt. Gründe und Ersatztermine erscheinen nur, wenn AniWorld sie tatsächlich nennt. Eine unveränderte Meldung erzeugt weder einen zweiten Room-Eintrag noch eine weitere Benachrichtigung. Bereits direkt bestätigte Verfügbarkeit wird nicht überschrieben.

## Release- und Verfügbarkeitsüberwachung

JustWatch ordnet einen Titel dem deutschen Anbieterkatalog zu, bestätigt aber keine einzelne Episode. Für konkrete Releaseprüfungen nutzt AniSentinel, soweit vorhanden, öffentliche Metadaten des jeweiligen Anbieters und gleicht Titel, Staffel, Episode und Sprachfassung ab. Ein Katalogeintrag allein bestätigt noch keine Abspiel- oder Abo-Verfügbarkeit.

```text
JustWatch → Anbieterzuordnung in Deutschland
Crunchyroll/Netflix/Disney+/ADN/ANIVERSE/AKIBA PASS → anbieterspezifische Episodenprüfung
Apple TV → separater öffentlicher Staffel-/Episodenkatalog, keine Abo-Bestätigung
ab T+10 beim Releasecheck → kontrollierter AniWorld-Sicherheitsfallback
```

Ein direkt bestätigtes `AVAILABLE` wird sofort gespeichert und kann genau eine Benachrichtigung auslösen. `NOT_AVAILABLE_YET` bedeutet eine technisch erfolgreich ausgewertete Providerantwort ohne Zielrelease; `CHECK_FAILED` bezeichnet ausschließlich technische oder parserseitige Fehler. Ab T+10 läuft AniWorld als unabhängiger Sicherheitsfallback, unabhängig davon, ob der direkte Weg negativ oder technisch fehlgeschlagen ist. Nach einer AniWorld-Bestätigung werden direkte Providerprüfungen weitergeführt, damit der stärkere Direktbeleg später samt Episodenlink gespeichert werden kann.

### Watch-Profile

Manuell: 30 Sekunden, 1 Minute, 2 Minuten, 5 Minuten, 10 Minuten, 15 Minuten, 30 Minuten oder 1 Stunde.

Automatisch:

| Abstand zum Releasetermin | Prüfintervall |
|---|---:|
| 0–5 Minuten | 30 Sekunden |
| 5–10 Minuten | 1 Minute |
| 10–60 Minuten | 5 Minuten |
| 1–4 Stunden | 30 Minuten |
| danach | 1 Stunde |

## Kalender und historische Releases

- aktuell und zukünftig: deutsche Termine aus dem AniWorld-V2-Kalender, getrennt nach Untertiteln und Synchro
- vergangene Crunchyroll-Inhalte: anonyme strukturierte Serien-, Staffel- und Episodenmetadaten
- vergangene ADN-Inhalte: nur eindeutig öffentlich belegte Metadaten
- historische Einträge bleiben in Room erhalten und lösen niemals Alarme, Watcher oder Benachrichtigungen aus
- `/de/videos/new` ist ausschließlich ein Releasesignal und niemals allein ein Verfügbarkeitsnachweis

Fehlende Termine oder Sprachfassungen werden nicht geraten. Ein japanischer Ausstrahlungstermin wird nicht als deutscher Providertermin ausgegeben.

## Datenquellen und technische Referenzen

| Quelle | Tatsächliche Rolle |
|---|---|
| [AniWorld-Kalender](https://aniworld.to/animekalender) | Kalender-JSON für deutsche Termine und Freigabesignale, Verschiebungen aus dem aktuellen FAQ-Beitrag |
| [Crunchyroll Deutschland](https://www.crunchyroll.com/de/videos/new) | anonyme Katalog-, Serien-, Staffel- und Episodenmetadaten; direkte Prüfung und Historie |
| [Netflix Deutschland](https://www.netflix.com/de/) | öffentliche Titelseite nach JustWatch-Auflösung; konkrete Episode nur bei belastbarer Sprach-/Verfügbarkeitsevidenz |
| [Disney+ Deutschland](https://www.disneyplus.com/de-de) | öffentliche Entity-, Staffel- und Episodenmetadaten nach JustWatch-Auflösung |
| [ADN Deutschland](https://animationdigitalnetwork.com/de/) | anonyme DE-Katalog-/Episodenmetadaten einschließlich Platzhalterprüfung |
| [ANIVERSE bei Prime Video](https://www.primevideo.com/-/de_DE/channel/0bc7238a-ac57-4e04-a3f3-1be6f9aefa32) | öffentliche Prime-Titelseite; Bestätigung nur mit konkreter Episode und ANIVERSE-Channelnachweis |
| [AKIBA PASS](https://www.akibapass.tv/products) | öffentliche Produkt- und Staffelseiten; bestätigte kaufbare Episoden mit Sprachfassung und Anbieterlink |
| [Apple TV Deutschland](https://tv.apple.com/de) | öffentlicher Staffel-/Episodenkatalog einschließlich nachgeladener Metadaten; keine automatische Apple-TV+-Abo- oder Abspielbestätigung |
| [Anime2You](https://www.anime2you.de/feed/) | öffentlicher RSS-Feed und titelbezogene Suche für News und Releasesignale |
| [JustWatch Deutschland](https://www.justwatch.com/de) | Katalog- und Providerzuordnung, nicht Episodenbestätigung |
| [AniList](https://anilist.co) | zukünftige Anime und Popularitätsreihenfolge über GraphQL; geprüfter APK-/Backup-Bestand als Ausfallsicherung |
| [AniSearch](https://www.anisearch.de) | automatische DACH-Anreicherung derzeit pausiert; Wiederaufnahme bei freigegebenem API-Zugang |

[crunchy-labs/crunchyroll-rs](https://github.com/crunchy-labs/crunchyroll-rs) und [anidl/multi-downloader-nx](https://github.com/anidl/multi-downloader-nx) dienten ausschließlich als technische Recherchegrundlagen. AniSentinel ist weder Bestandteil noch offizieller Client dieser Projekte oder der genannten Anbieter. Wiedergabe-, Download-, Entschlüsselungs- und DRM-Logik wurde nicht übernommen.

AniSearch- und ältere AnimeRadar-Komponenten sind als gekapselte Entwicklungs- und Diagnosepfade im Quellcode vorhanden, aber nicht die aktive deutsche Release- oder Providerbestätigung. AniList ist ausschließlich für den getrennten Bereich „Heiß erwartete Titel“ aktiv und bestimmt keine deutschen Episoden- oder Providerbestätigungen.

## Installation und Build

Voraussetzungen:

- JDK 17 für Gradle 8.9
- Android SDK 35 und Android SDK Build-Tools 35.0.0
- Android-Gerät oder Emulator ab Android 8.0 (API 26)

Windows PowerShell:

```powershell
$env:JAVA_HOME = 'C:\Pfad\zum\JDK-17'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat testDebugUnitTest assembleDebug
```

Die veröffentlichte APK ist mit einem neuen Debug-Schlüssel signiert. Bei einer Installation mit der alten Signatur zuerst ein App-Backup erstellen, dann die alte App deinstallieren, die neue APK installieren und das Backup wiederherstellen.

Die Debug-APK liegt anschließend unter `app/build/outputs/apk/debug/app-debug.apk`. Für ein verbundenes, autorisiertes Gerät:

```powershell
& "$env:ANDROID_HOME\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
```

## Technischer Aufbau

- Kotlin und Jetpack Compose mit Material 3
- Room mit KSP und exportierten Schemata
- DataStore für lokale Einstellungen
- WorkManager und AlarmManager für begrenzte Releaseprüfungen
- Repository- und Adaptergrenzen zwischen UI, Domain, Datenbank und externen Quellen
- Fixture-, Parser-, Domain-, Room-, Golden-, Navigations- und reale Gerätediagnosetests

## Diagnose- und Teststatus

Für v0.25.28 bestanden alle 22 gezielten AniWorld-Tests für Kalender, Episoden-Fallback und Terminverschiebungen. Der Debug-Build wurde auf einem Android-Gerät installiert und erfolgreich gestartet.

## Bekannte Einschränkungen

- externe Webseiten und inoffizielle Endpunkte können Markup, Schema oder Zugriff ändern
- ADN liefert anonym nicht für jede Episode einen exakten historischen Termin
- historische Monate werden gezielt synchronisiert, nicht massenhaft gecrawlt
- Provider- und Sprachverfügbarkeit wird nur bei belastbarer Evidenz bestätigt
- Debug-APK ist mit einem Entwicklungsschlüssel signiert und nicht für Stores vorgesehen

## Rechtliche Hinweise

AniSentinel ist ein unabhängiges Entwicklungsprojekt und kein offizieller Client von Crunchyroll, ADN, AniWorld, Anime2You oder JustWatch. Marken und Inhalte gehören ihren jeweiligen Rechteinhabern. Die Implementierung verwendet keine Login-Daten, keine Stream-URLs, keine Downloads und keine DRM-Umgehung. Abrufe sollen sparsam, zweckgebunden und mit lokaler Persistenz erfolgen.

## Weiterführende Dokumentation

- [Produktbeschreibung](docs/01_PRODUCT_SPEC.md)
- [Architektur](docs/04_ARCHITECTURE.md)
- [Provider-Checker](docs/06_PROVIDER_CHECKERS.md)
- [Release-Wächter](docs/05_RELEASE_WATCHER.md)
- [Validierung v0.24.7](docs/VALIDATION_V24_7_PROVIDER_FALLBACK.md)

## 🤖 Hinweis zur KI-Nutzung – Transparenz ist mir wichtig

Die Ideen, das Konzept und die Funktionen von AniSentinel stammen von mir.
ChatGPT nutze ich, um zu prüfen, ob und wie meine Ideen technisch umsetzbar sind, Lösungswege zu besprechen und Probleme zu analysieren.
Die Umsetzung im Code erfolgt anschließend mit Unterstützung von GPT Codex.
Welche Funktionen entwickelt werden und wie sich AniSentinel weiterentwickelt, entscheide ich selbst und prüfe die umgesetzten Änderungen anschließend.
