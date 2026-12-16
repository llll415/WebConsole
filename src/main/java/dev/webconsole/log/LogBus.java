package dev.webconsole.log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.webconsole.web.ClientSession;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Keeps a bounded ring of rendered log lines and fans new lines out to connected clients.
 *
 * <p>Sequence numbers are assigned per line. Clients use them to avoid duplicating the
 * history frame when they reconnect.</p>
 */
public final class LogBus {
    private static final Gson GSON = new Gson();
    private static volatile LogBus instance = new LogBus(5000);

    private final int capacity;
    private final Object lock = new Object();
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final List<ClientSession> clients = new ArrayList<>();
    private final String sessionId = UUID.randomUUID().toString();
    private long seq;

    private LogBus(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    public static LogBus get() {
        return instance;
    }

    public static void init(int capacity) {
        instance = new LogBus(capacity);
    }

    public String sessionId() {
        return sessionId;
    }

    public void appendLine(String line) {
        if (line == null) {
            return;
        }
        appendLines(List.of(line));
    }

    public void appendLines(List<String> newLines) {
        if (newLines == null || newLines.isEmpty()) {
            return;
        }

        synchronized (lock) {
            long firstSeq = seq + 1;
            for (String line : newLines) {
                seq++;
                lines.addLast(line);
                if (lines.size() > capacity) {
                    lines.removeFirst();
                }
            }

            if (clients.isEmpty()) {
                return;
            }

            JsonArray array = new JsonArray();
            for (String line : newLines) {
                array.add(line);
            }

            JsonObject frame = new JsonObject();
            frame.addProperty("type", "log");
            frame.addProperty("session", sessionId);
            frame.addProperty("firstSeq", firstSeq);
            frame.add("lines", array);
            String json = GSON.toJson(frame);

            for (ClientSession client : clients) {
                client.send(json);
            }
        }
    }

    /**
     * Sends the current history and then subscribes the client. Both actions happen
     * under the same lock as {@link #appendLines(List)} so the client cannot see a
     * live line before the history snapshot.
     */
    public void addClient(ClientSession client) {
        synchronized (lock) {
            JsonArray array = new JsonArray();
            for (String line : lines) {
                array.add(line);
            }

            JsonObject frame = new JsonObject();
            frame.addProperty("type", "history");
            frame.addProperty("session", sessionId);
            frame.addProperty("firstSeq", lines.isEmpty() ? seq + 1 : seq - lines.size() + 1);
            frame.add("lines", array);

            clients.add(client);
            client.send(GSON.toJson(frame));
        }
    }

    public void removeClient(ClientSession client) {
        synchronized (lock) {
            clients.remove(client);
        }
    }
}
