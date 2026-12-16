package dev.webconsole;

import dev.webconsole.command.CommandBridge;
import dev.webconsole.log.LogBus;
import dev.webconsole.log.LogCapture;
import dev.webconsole.web.WebConsoleServer;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WebConsoleMod implements PreLaunchEntrypoint, DedicatedServerModInitializer {
    public static final String MOD_ID = "webconsole";

    private static final Logger LOGGER = LoggerFactory.getLogger("WebConsole");

    private static String version = "dev";
    private static ConsoleConfig config;
    private static CommandBridge commands;
    private static WebConsoleServer webServer;

    @Override
    public void onPreLaunch() {
        version = FabricLoader.getInstance()
                .getModContainer(MOD_ID)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");

        config = ConsoleConfig.load();
        LogBus.init(config.maxLogLines);
        LogCapture.init(config.maxLineLength);

        commands = new CommandBridge(config);

        if (config.enabled) {
            webServer = new WebConsoleServer(config, commands);
            try {
                webServer.start();
            } catch (Throwable t) {
                LOGGER.error("Failed to start the web console server", t);
                webServer = null;
            }
        } else {
            LOGGER.info("Web console is disabled in the config.");
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            WebConsoleServer server = webServer;
            if (server != null) {
                server.stop();
            }
        }, "webconsole-shutdown"));
    }

    @Override
    public void onInitializeServer() {
        LogCapture.ensureAttached();
        if (webServer != null) {
            LOGGER.info("Web console v{} initialized at {}", version, webServer.url());
        }
    }

    public static void onServerConstructed(MinecraftServer server) {
        if (commands != null) {
            commands.setServer(server);
        }
        LogCapture.ensureAttached();
    }

    public static void onServerStarting() {
        LogCapture.ensureAttached();
    }

    public static void onServerStopped() {
        LogCapture.ensureAttached();
    }

    public static String version() {
        return version;
    }
}
