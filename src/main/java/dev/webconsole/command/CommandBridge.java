package dev.webconsole.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import dev.webconsole.ConsoleConfig;
import dev.webconsole.web.ClientSession;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Runs console commands on the server thread using the server's native console
 * command source, and asks Brigadier for native tab completions.
 */
public final class CommandBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("WebConsole");
    private static final int MAX_SUGGESTIONS = 200;

    private final ConsoleConfig config;
    private volatile MinecraftServer server;

    public CommandBridge(ConsoleConfig config) {
        this.config = config;
    }

    public void setServer(MinecraftServer server) {
        this.server = server;
    }

    public MinecraftServer getServer() {
        return server;
    }

    public void execute(String rawCommand, ClientSession client) {
        String command = rawCommand == null ? "" : rawCommand.strip();

        if (command.isEmpty()) {
            client.sendError("Empty command.");
            return;
        }
        if (command.length() > config.maxCommandLength) {
            client.sendError("Command is too long.");
            return;
        }
        if (containsControlCharacters(command)) {
            client.sendError("Command contains control characters.");
            return;
        }

        MinecraftServer current = server;
        if (current == null) {
            client.sendError("Server is not ready yet.");
            return;
        }

        try {
            // MinecraftServer.execute runs on the server thread (or queues a task for it).
            current.execute(() -> {
                try {
                    current.getCommandManager().executeWithPrefix(current.getCommandSource(), command);
                } catch (Throwable t) {
                    LOGGER.error("Failed to execute web console command: {}", command, t);
                    client.sendError("Command failed: " + t.getMessage());
                }
            });
        } catch (Throwable t) {
            client.sendError("Could not schedule command: " + t.getMessage());
        }
    }

    public void complete(String rawLine, int rawCursor, long id, ClientSession client) {
        String line = rawLine == null ? "" : rawLine;
        if (line.length() > config.maxCommandLength) {
            line = line.substring(0, config.maxCommandLength);
        }
        int cursor = Math.max(0, Math.min(rawCursor, line.length()));

        // Brigadier does not expect the leading slash that players type in chat.
        boolean slash = line.startsWith("/");
        String parseLine = slash ? line.substring(1) : line;
        int parseCursor = Math.max(0, Math.min(cursor - (slash ? 1 : 0), parseLine.length()));
        int offset = slash ? 1 : 0;

        MinecraftServer current = server;
        if (current == null) {
            client.sendComplete(id, cursor, cursor, List.of());
            return;
        }

        try {
            current.execute(() -> {
                try {
                    CommandDispatcher<ServerCommandSource> dispatcher =
                            current.getCommandManager().getDispatcher();
                    ParseResults<ServerCommandSource> parse =
                            dispatcher.parse(new StringReader(parseLine), current.getCommandSource());
                    CompletableFuture<Suggestions> future =
                            dispatcher.getCompletionSuggestions(parse, parseCursor);

                    future.whenComplete((suggestions, error) -> {
                        if (error != null || suggestions == null) {
                            client.sendComplete(id, cursor, cursor, List.of());
                            return;
                        }

                        List<String> items = new ArrayList<>();
                        LinkedHashSet<String> seen = new LinkedHashSet<>();
                        for (Suggestion suggestion : suggestions.getList()) {
                            String text = suggestion.getText();
                            if (text != null && !text.isEmpty() && seen.add(text)) {
                                items.add(text);
                                if (items.size() >= MAX_SUGGESTIONS) {
                                    break;
                                }
                            }
                        }

                        client.sendComplete(
                                id,
                                offset + suggestions.getRange().getStart(),
                                offset + suggestions.getRange().getEnd(),
                                items);
                    });
                } catch (Throwable t) {
                    LOGGER.debug("Tab completion failed", t);
                    client.sendComplete(id, cursor, cursor, List.of());
                }
            });
        } catch (Throwable t) {
            client.sendComplete(id, cursor, cursor, List.of());
        }
    }

    private static boolean containsControlCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
