package dev.webconsole.web;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;

import java.util.List;

/** One connected browser. All sends are non-blocking and thread-safe. */
public final class ClientSession {
    private static final Gson GSON = new Gson();

    private final Channel channel;

    public ClientSession(Channel channel) {
        this.channel = channel;
    }

    public Channel channel() {
        return channel;
    }

    public boolean isActive() {
        return channel.isActive();
    }

    public void send(String json) {
        if (channel.isActive()) {
            channel.writeAndFlush(new TextWebSocketFrame(json));
        }
    }

    public void sendWelcome(String version, String session) {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "welcome");
        frame.addProperty("version", version);
        frame.addProperty("session", session);
        send(GSON.toJson(frame));
    }

    public void sendError(String message) {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "error");
        frame.addProperty("message", message);
        send(GSON.toJson(frame));
    }

    public void sendStatus(String message) {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "status");
        frame.addProperty("message", message);
        send(GSON.toJson(frame));
    }

    public void sendPong() {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "pong");
        send(GSON.toJson(frame));
    }

    public void sendComplete(long id, int start, int end, List<String> items) {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "complete");
        frame.addProperty("id", id);
        frame.addProperty("start", start);
        frame.addProperty("end", end);

        JsonArray array = new JsonArray();
        for (String item : items) {
            array.add(item);
        }
        frame.add("items", array);

        send(GSON.toJson(frame));
    }
}
