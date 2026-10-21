package net.novacube.bridge.http;

import com.sun.net.httpserver.HttpServer;
import net.novacube.bridge.NovaCubeBridge;
import net.novacube.bridge.cache.SnapshotCache;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Mini-HTTP-Server auf einem Loopback-Port (Default 8765).
 *
 * Endpoints:
 *   GET /health
 *     → 200 "ok" — Agent prüft, ob das Plugin läuft
 *   GET /inventory/{uuid}
 *     → JSON PlayerInventorySnapshot (41 Slots)
 *   GET /enderchest/{uuid}
 *     → JSON EnderChestSnapshot (27 Slots)
 *
 * Auth:
 *   Der Token wird beim Plugin-Start generiert und in
 *   plugins/NovaCubeBridge/token.txt geschrieben. Der Agent liest
 *   diese Datei und sendet den Token als Header:
 *     X-NovaCube-Token: <token>
 *   Ohne gültigen Token → 403.
 *
 * Bindung:
 *   Wir binden AUSSCHLIESSLICH auf 127.0.0.1 (Loopback). Das
 *   schließt aus, dass jemand übers Netzwerk direkt auf den Server
 *   zugreift. Nur der Agent (auf demselben Host) kann den Server
 *   erreichen.
 *
 * Threading:
 *   com.sun.net.httpserver.HttpServer ist multi-threaded. Bukkit-
 *   API-Zugriffe MÜSSEN auf den Main-Thread synchronisiert werden
 *   (BukkitScheduler.runTask). Wir setzen dafür einen kleinen
 *   Thread-Pool auf.
 */
public class NovaCubeHttpServer {
    private final NovaCubeBridge plugin;
    private final SnapshotCache cache;
    private final int port;
    private final String authToken;

    private HttpServer server;

    public NovaCubeHttpServer(NovaCubeBridge plugin, SnapshotCache cache, int port, String authToken) {
        this.plugin = plugin;
        this.cache = cache;
        this.port = port;
        this.authToken = authToken;
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "NovaCube-Bridge-HTTP");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/health", new HealthHandler());
        server.createContext("/inventory/", new InventoryHandler());
        server.createContext("/enderchest/", new EnderChestHandler());
        server.createContext("/version", new VersionHandler());
        server.start();
        plugin.getLogger().info("HTTP-Server läuft auf http://127.0.0.1:" + port);
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    public int getPort() { return port; }

    // ── Handlers ─────────────────────────────────────────────────

    private boolean checkAuth(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        String provided = exchange.getRequestHeaders().getFirst("X-NovaCube-Token");
        if (provided == null || !provided.equals(authToken)) {
            writeJson(exchange, 403, "{\"error\":\"invalid or missing token\"}");
            return false;
        }
        return true;
    }

    private class HealthHandler implements com.sun.net.httpserver.HttpHandler {
        @Override
        public void handle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
            writeJson(ex, 200, "{\"ok\":true,\"version\":\"" + NovaCubeBridge.VERSION + "\"}");
        }
    }

    private class VersionHandler implements com.sun.net.httpserver.HttpHandler {
        @Override
        public void handle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
            // Bukkit-Server hat keine "Server-UUID" — wir nehmen den
            // Servernamen + Port als Identifikator. Das reicht für den
            // Agent, um den richtigen Server in der NovaCube-DB zu finden.
            String serverName = plugin.getServer().getName().replace("\"", "\\\"");
            writeJson(ex, 200, "{\"version\":\"" + NovaCubeBridge.VERSION +
                    "\",\"serverName\":\"" + serverName + "\",\"port\":" + port + "}");
        }
    }

    private class InventoryHandler implements com.sun.net.httpserver.HttpHandler {
        @Override
        public void handle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
            if (!checkAuth(ex)) return;
            String path = ex.getRequestURI().getPath();
            // /inventory/{uuid} → strip prefix
            String uuidStr = path.substring("/inventory/".length());
            UUID uuid;
            try { uuid = UUID.fromString(uuidStr); }
            catch (IllegalArgumentException e) {
                writeJson(ex, 400, "{\"error\":\"invalid uuid\"}");
                return;
            }

            // Optional force-refresh: ?refresh=1
            boolean forceRefresh = "1".equals(
                ex.getRequestURI().getQuery() == null ? null : ex.getRequestURI().getQuery()
            );

            // WICHTIG: callSyncMethod liefert ein Future<String> — .toString()
            // ohne .get() würde das Future-Objekt selbst serialisieren
            // (org.bukkit.craftbukkit.scheduler.CraftFuture@<hash>). Wir warten
            // daher explizit auf das Ergebnis, mit Timeout gegen hängende
            // Main-Thread-Tasks.
            String json;
            try {
                json = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                    Player p = Bukkit.getPlayer(uuid);
                    if (forceRefresh && p != null) cache.forceRefresh(p);
                    var snap = cache.getInventory(uuid);
                    if (snap == null) {
                        return "{\"error\":\"no snapshot — der Spieler war seit der Plugin-Installation noch nie auf diesem Server\"}";
                    }
                    return plugin.getGson().toJson(snap);
                }).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Fehler beim Capturen des Inventars", e);
                writeJson(ex, 500, "{\"error\":\"internal: " + e.getMessage() + "\"}");
                return;
            }

            if (json.startsWith("{\"error")) {
                writeJson(ex, 404, json);
            } else {
                writeJson(ex, 200, json);
            }
        }
    }

    private class EnderChestHandler implements com.sun.net.httpserver.HttpHandler {
        @Override
        public void handle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
            if (!checkAuth(ex)) return;
            String path = ex.getRequestURI().getPath();
            String uuidStr = path.substring("/enderchest/".length());
            UUID uuid;
            try { uuid = UUID.fromString(uuidStr); }
            catch (IllegalArgumentException e) {
                writeJson(ex, 400, "{\"error\":\"invalid uuid\"}");
                return;
            }

            // siehe InventoryHandler: .get() abwarten, nicht .toString() auf dem Future
            String json;
            try {
                json = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                    var snap = cache.getEnderChest(uuid);
                    if (snap == null) {
                        return "{\"error\":\"no snapshot — der Spieler war seit der Plugin-Installation noch nie auf diesem Server\"}";
                    }
                    return plugin.getGson().toJson(snap);
                }).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Fehler beim Capturen des EnderChests", e);
                writeJson(ex, 500, "{\"error\":\"internal: " + e.getMessage() + "\"}");
                return;
            }

            if (json.startsWith("{\"error")) {
                writeJson(ex, 404, json);
            } else {
                writeJson(ex, 200, json);
            }
        }
    }

    private void writeJson(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        // CORS ist hier irrelevant (Loopback only), aber wir setzen
        // den Header für Debug-Tools
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
