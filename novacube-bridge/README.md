# NovaCube Bridge

Brücke zwischen deinem Minecraft-Server und dem NovaCube-Dashboard. Ermöglicht:

- **Inventar-Inspektion pro Spieler** aus dem Dashboard (Hauptinventar, Hotbar, Rüstung, Off-Hand)
- **Ender-Chest-Inspektion** pro Spieler
- **Snapshot-Cache** im RAM, damit auch für offline Spieler aktuelle Daten vorliegen

## Kompatibilität

- **Spigot**, **Paper**, **Purpur** ab Minecraft 1.21.x
- Java 21 (Java 25 funktioniert vermutlich auch, wurde aber nicht getestet)
- Keine Paper-API-Abhängigkeit → maximale Kompatibilität mit Spigot-Derivaten

## Architektur

```
NovaCube Dashboard  ──HTTPS──▶  NovaCube API  ──WebSocket──▶  NovaCube Agent
                                                                       │
                                                                       │ HTTP (127.0.0.1:8765)
                                                                       │   + Token aus token.txt
                                                                       ▼
                                                              NovaCube Bridge Plugin
                                                                       │
                                                                       │ liest via Bukkit-API
                                                                       ▼
                                                              Minecraft Player.inventory
```

Das Plugin exportiert einen Mini-HTTP-Server auf **127.0.0.1:8765** (Loopback only, nicht übers Netzwerk erreichbar). Der NovaCube-Agent auf demselben Host ruft die Endpoints mit dem Token aus `token.txt` auf.

## Endpoints

| Method | Path                  | Beschreibung                                  |
|--------|-----------------------|-----------------------------------------------|
| GET    | `/health`             | Liveness-Check (200 = Plugin läuft)           |
| GET    | `/version`            | Plugin-Version + Server-UUID                 |
| GET    | `/inventory/{uuid}`   | 41-Slot Survival-Inventar (siehe `PlayerInventorySnapshot`) |
| GET    | `/enderchest/{uuid}`  | 27-Slot Ender-Chest (siehe `EnderChestSnapshot`)             |
| GET    | `/inventory/{uuid}?refresh=1` | Force-Refresh (langsamer, aber aktuellster Stand) |

Alle Endpoints außer `/health` und `/version` benötigen den Header `X-NovaCube-Token`.

## Slot-Mapping

### Player-Inventar (41 Slots)
```
Slot 0-8:   Hotbar (unten im UI, 1×9)
Slot 9-35:  Main-Inventar (3×9)
Slot 36:    Helm
Slot 37:    Brustplatte
Slot 38:    Hose
Slot 39:    Schuhe
Slot 40:    Off-Hand (Schild, Karte, Fackel, etc.)
```

### Ender-Chest (27 Slots)
```
Slot 0-26:  3×9-Grid
```

## Build

**Voraussetzungen:**
- JDK 21
- Maven 3.8+
- Internet-Zugriff (beim ersten Build, lädt Spigot-API)

**Build-Befehl:**

```bash
cd novacube-plugins/novacube-bridge
./build.sh        # Linux/macOS
# oder:
mvn clean package # Windows
```

**Output:** `target/novacube-bridge-1.0.0.jar`

## Installation

1. **JAR in `plugins/` legen:**
   ```bash
   cp target/novacube-bridge-1.0.0.jar /opt/novacube/agent/data/servers/<server-id>/
   ```
   Oder via Dashboard: Server → Plugins → "NovaCube"-Tab → Installieren

2. **Server neu starten** (das Plugin lädt beim `STARTUP`)

3. **Token auslesen:**
   ```bash
   cat /opt/novacube/agent/data/servers/<server-id>/plugins/NovaCubeBridge/token.txt
   # → TOKEN=AbCdEf123...
   # → PORT=8765
   ```

## Release (automatisch über GitHub Actions)

Ein Push auf `main`, der `novacube-bridge/**` ändert, startet den
Workflow `.github/workflows/release.yml`:

1. Maven baut die JAR mit JDK 21.
2. Der Workflow legt sie als `bridge.jar` (immer der neueste Stand),
   versionierte JAR-Kopie, `version.txt` (Build-Version, POM-Version,
   SHA-256, Dateigröße) und `icon.svg` im Dashboard-Repo ab.
3. Der Release-PR wird automatisch in `NovaCubeNet/novacube-dashboard`
   erstellt und gemergt; Vercel veröffentlicht danach:
   - `https://www.novacube.net/downloads/plugins/novacube-bridge/bridge.jar`
   - `https://www.novacube.net/downloads/plugins/novacube-bridge/version.txt`
   - `https://www.novacube.net/downloads/plugins/novacube-bridge/icon.svg`
4. Die API liest `version.txt` beim Store-Abruf und registriert neue
   Builds automatisch als `latestVersion`. Der Agent lädt die JAR
   direkt von Vercel.

Voraussetzung: Das Secret `DASHBOARD_REPO_TOKEN` im Plugin-Repo hat
Schreibzugriff auf `NovaCubeNet/novacube-dashboard` (Contents + Pull
requests).

**Wichtig:** `bridge.jar` und `version.txt` stammen immer aus demselben
Build. Eine manuelle Registrierung über `/api/uploads` ist nicht mehr
nötig; das alte `release.ps1` bleibt nur als Fallback für den
Notfall erhalten.

## Sicherheit

- **Loopback-Bindung:** Der HTTP-Server hört ausschließlich auf 127.0.0.1, nicht auf 0.0.0.0. Von außen nicht erreichbar.
- **Token-Auth:** Jeder Request braucht `X-NovaCube-Token`-Header. Token wird beim ersten Start generiert (192 Bit Entropy).
- **Token-File Permissions:** `token.txt` wird mit `0600` (nur Owner lesen) geschrieben.
- **Rate-Limiting:** Aktuell nicht implementiert. Da der Server nur Loopback ist, ist das Brute-Force-Risiko minimal. Bei Bedarf nachrüstbar.

## Befehle

| Befehl | Beschreibung |
|--------|--------------|
| `/novacube-bridge` | Zeigt Hilfe |
| `/novacube-bridge status` | Zeigt Plugin-Status (HTTP-Port, Spielerzahl) |
| `/novacube-bridge token` | Zeigt den Auth-Token (OP-Permission) |
| `/novacube-bridge reload` | Config neu laden |

## Permissions

| Permission | Default | Beschreibung |
|------------|---------|--------------|
| `novacube.bridge.admin` | OP | Zugriff auf `/novacube-bridge token` und `reload` |
| `novacube.bridge.bypass` | false | API-Zugriff ohne Token (nur für lokale Tests) |

## Konfiguration

In `plugins/NovaCubeBridge/config.yml`:

```yaml
http:
  port: 8765               # Loopback-Port
auth:
  token: ""                # Wird automatisch generiert
refresh:
  intervalTicks: 200       # 10s — wie oft der Cache für online Spieler aktualisiert wird
```

## Troubleshooting

**"Could not bind to 127.0.0.1:8765"** — Port belegt. Ändere `http.port` in `config.yml` und starte den Server neu.

**"401 invalid token"** — Token im Agent stimmt nicht mit `token.txt` überein. Lade die `token.txt` manuell oder starte den Agent neu (er liest sie automatisch).

**Inventar ist leer für offline Spieler** — Der Spieler war nach dem letzten Server-Restart nie auf dem Server. Der Cache ist absichtlich nur in-memory (kein Disk-Cache).

## Versionierung

Wir folgen [Semantic Versioning](https://semver.org/). Aktuell in 1.0.0:
- Erste stabile Version mit Inventar + Ender-Chest Capture
- 192-Bit Auth-Token
- RAM-only Cache

Geplant für 1.1.0:
- Konsolen-Forwarding (vom Dashboard aus auf der MC-Konsole Befehle senden)
- Player-Statistiken (Hunger, XP, Health, Inventar-History)

Geplant für 1.2.0:
- World-Backup-Auslöser via API
- Plugin-Hot-Reload
