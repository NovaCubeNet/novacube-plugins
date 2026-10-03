#!/bin/bash
# Build-Script für das NovaCube-Bridge-Plugin.
#
# Output: target/novacube-bridge-1.0.0.jar
# Die JAR ist ein Fat-Jar mit allen Dependencies (nur Spigot-API,
# die ist "provided" und wird nicht mit gepackt).
#
# Voraussetzungen:
#   - JDK 21 (java -version muss 21 zeigen)
#   - Maven 3.8+ (mvn -v)
#   - Internet-Zugriff beim ersten Build (Maven lädt Spigot-API herunter)

set -e
cd "$(dirname "$0")"

if ! java -version 2>&1 | grep -q '"21'; then
  echo "FEHLER: JDK 21 ist erforderlich. Aktuelle Version:"
  java -version
  exit 1
fi

if ! command -v mvn >/dev/null; then
  echo "FEHLER: Maven ist nicht installiert (mvn nicht im PATH)."
  exit 1
fi

# Clean + package
mvn clean package -DskipTests

# Erfolg prüfen
JAR="target/novacube-bridge-1.0.0.jar"
if [ ! -f "$JAR" ]; then
  echo "FEHLER: Build hat keine $JAR erzeugt."
  exit 1
fi

# SHA-256 ausgeben — den brauchst du, um die Version im NovaCube-
# Plugin-Store zu registrieren
echo ""
echo "✓ Build erfolgreich: $JAR"
echo ""
echo "Größe:    $(stat -c%s "$JAR" 2>/dev/null || stat -f%z "$JAR") Bytes"
echo "SHA-256:  $(sha256sum "$JAR" 2>/dev/null | cut -d' ' -f1 || shasum -a 256 "$JAR" | cut -d' ' -f1)"
echo ""
echo "Installation:"
echo "  1. JAR in <server>/plugins/ legen"
echo "  2. Server neu starten"
echo "  3. Token aus plugins/NovaCubeBridge/token.txt lesen"
echo "  4. Plugin-Version im NovaCube-Store registrieren (siehe README)"
