package net.novacube.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.novacube.bridge.cache.SnapshotCache;
import net.novacube.bridge.http.NovaCubeHttpServer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

/**
 * NovaCube Bridge — Plugin-Hauptklasse.
 *
 * Verantwortlichkeiten:
 *  - Generiert beim ersten Start einen Auth-Token (128 Bit Zufall)
 *    und schreibt ihn in plugins/NovaCubeBridge/token.txt
 *  - Startet den HTTP-Server auf 127.0.0.1:8765
 *  - Hält den SnapshotCache frisch via Tick-Loop
 *
 * Token-Datei Format:
 *   TOKEN=<base64-128bit>
 *   PORT=8765
 *
 * Der NovaCube-Agent liest die Token-Datei aus, schickt den Token
 * mit jedem Request als X-NovaCube-Token Header. So stellen wir
 * sicher, dass NUR der Agent Zugriff auf die Inventory-Endpoints hat
 * (Token wird bei Plugin-Install neu generiert, der Agent holt ihn
 * sich frisch ab).
 */
public class NovaCubeBridge extends JavaPlugin {
    public static final String VERSION = "1.0.0";

    private SnapshotCache cache;
    private NovaCubeHttpServer httpServer;
    private Gson gson;
    private String authToken;
    private int httpPort = 8765;

    @Override
    public void onEnable() {
        // Gson-Konfig: keine HTML-Escapes (wir schicken JSON an einen
        // Browser, nicht in HTML-Context), pretty printing aus
        // Performance-Gründen aus.
        this.gson = new GsonBuilder()
                .disableHtmlEscaping()
                .create();

        // Token + Port aus config.yml
        this.authToken = getConfig().getString("auth.token", "");
        this.httpPort = getConfig().getInt("http.port", 8765);

        if (this.authToken.isEmpty()) {
            this.authToken = generateSecureToken();
            getConfig().set("auth.token", this.authToken);
            getConfig().set("http.port", this.httpPort);
            saveConfig();
            getLogger().info("Neuer Auth-Token generiert (siehe config.yml).");
        }

        // Token-Datei für den Agent schreiben (Backup, falls der Agent
        // die config.yml nicht lesen kann — z.B. weil der Server-User
        // keinen Zugriff auf den Plugin-Ordner hat)
        try {
            writeTokenFile();
        } catch (IOException e) {
            getLogger().warning("Konnte token.txt nicht schreiben: " + e.getMessage());
        }

        // Snapshot-Cache initialisieren (lädt gespeicherte Snapshots von
        // der Platte — offline Spieler behalten so ihr Inventar über
        // Server-Restarts hinweg)
        // Refresh alle 10s (= 200 Ticks) — frische Daten für offline Spieler
        this.cache = new SnapshotCache(200L, getDataFolder(), this.gson, this);

        // Event-Listener registrieren
        Bukkit.getPluginManager().registerEvents(cache, this);

        // HTTP-Server starten
        try {
            this.httpServer = new NovaCubeHttpServer(this, cache, httpPort, authToken);
            this.httpServer.start();
        } catch (IOException e) {
            getLogger().severe("Konnte HTTP-Server nicht starten: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Tick-Loop für periodische Snapshot-Refreshs
        // HINWEIS: In Spigot 1.21.4 ist getCurrentTick() nicht auf Bukkit/Server
        // verfügbar (es gibt es nur im Scheduler). Da unser onTick eh nur
        // die Differenz zur letzten Aktualisierung prüft, ist ein
        // monoton steigender Counter hier genauso gut.
        final long[] tickCounter = { 0 };
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            tickCounter[0] += 20;
            cache.onTick(tickCounter[0], Bukkit.getOnlinePlayers());
        }, 20L, 20L);  // alle 20 Ticks prüfen (= jede Sekunde), Refresh wird intern durch Intervall gefiltert

        getLogger().info("NovaCube Bridge v" + VERSION + " aktiv (HTTP auf 127.0.0.1:" + httpPort + ")");
    }

    @Override
    public void onDisable() {
        if (httpServer != null) httpServer.stop();
        if (cache != null) {
            cache.shutdown(); // wartet auf offene Snapshot-Schreibvorgänge, leert dann den RAM
        }
    }

    public Gson getGson() { return gson; }
    public String getAuthToken() { return authToken; }
    public int getHttpPort() { return httpPort; }

    // ── Token-File ──────────────────────────────────────────────

    private void writeTokenFile() throws IOException {
        File pluginDir = getDataFolder();
        if (!pluginDir.exists()) pluginDir.mkdirs();
        Path tokenFile = Paths.get(pluginDir.getAbsolutePath(), "token.txt");
        // Im Token-File stehen Port UND Token — der Agent liest beides
        String content = "TOKEN=" + authToken + "\nPORT=" + httpPort + "\n";
        Files.write(tokenFile, content.getBytes());
        // Token-File restriktiv machen — andere User auf dem System
        // sollen den Token NICHT lesen können (er gibt Vollzugriff auf
        // jeden Spieler-Inventar)
        try {
            tokenFile.toFile().setReadable(false, false);
            tokenFile.toFile().setReadable(true, true);  // owner darf lesen
            tokenFile.toFile().setWritable(false, false);
            tokenFile.toFile().setWritable(true, true);
        } catch (Exception ignored) {}
    }

    private String generateSecureToken() {
        // 128 Bit = 16 Bytes Entropie, reicht für API-Token
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    // ── Commands ────────────────────────────────────────────────

    @Override
    public boolean onCommand(CommandSender sender, Command command,
                             String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("novacube-bridge")) return false;
        if (args.length == 0) {
            sender.sendMessage("§7NovaCube-Bridge §fv" + VERSION);
            sender.sendMessage("§7  /novacube-bridge status");
            sender.sendMessage("§7  /novacube-bridge token §7(zeigt den Auth-Token)");
            sender.sendMessage("§7  /novacube-bridge reload");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "status":
                sender.sendMessage("§aNovaCube-Bridge aktiv");
                sender.sendMessage("§7  HTTP: §fhttp://127.0.0.1:" + httpPort);
                sender.sendMessage("§7  Online-Spieler: §f" + Bukkit.getOnlinePlayers().size());
                return true;
            case "token":
                if (!sender.hasPermission("novacube.bridge.admin")) {
                    sender.sendMessage("§cKeine Berechtigung.");
                    return true;
                }
                sender.sendMessage("§7Token: §f" + authToken);
                sender.sendMessage("§7(Steht auch in §fplugins/NovaCubeBridge/token.txt§7)");
                return true;
            case "reload":
                reloadConfig();
                sender.sendMessage("§aConfig neu geladen. Für HTTP-Änderungen Restart erforderlich.");
                return true;
        }
        return false;
    }
}
