package dev.webconsole;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Small JSON config stored at {@code config/webconsole.json}.
 *
 * <p>There is deliberately no authentication or access control here: the console is
 * intended for trusted LAN use.</p>
 */
public final class ConsoleConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("WebConsole");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "webconsole.json";

    /** Address to bind. Defaults to all interfaces. */
    public String bind = "0.0.0.0";
    /** TCP port for the HTTP/WebSocket server. */
    public int port = 8150;
    /** How many recent log lines to keep for new clients. */
    public int maxLogLines = 5000;
    /** Maximum characters per rendered log line. */
    public int maxLineLength = 8192;
    /** Maximum accepted command length. */
    public int maxCommandLength = 4096;
    /** Set to false to capture logs but not open a socket. */
    public boolean enabled = true;

    public static ConsoleConfig load() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        ConsoleConfig config = new ConsoleConfig();

        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                ConsoleConfig loaded = GSON.fromJson(reader, ConsoleConfig.class);
                if (loaded != null) {
                    config = loaded;
                }
            } catch (Exception e) {
                LOGGER.warn("Could not read {}, using defaults", path, e);
            }
        } else {
            try {
                Files.createDirectories(path.getParent());
                try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                    GSON.toJson(config, writer);
                }
            } catch (IOException e) {
                LOGGER.warn("Could not write default config {}", path, e);
            }
        }

        config.sanitize();
        return config;
    }

    private void sanitize() {
        if (bind == null || bind.isBlank()) {
            bind = "0.0.0.0";
        }
        port = Math.max(0, Math.min(65535, port));
        maxLogLines = Math.max(100, Math.min(100_000, maxLogLines));
        maxLineLength = Math.max(256, Math.min(65_536, maxLineLength));
        maxCommandLength = Math.max(64, Math.min(16_384, maxCommandLength));
    }
}
