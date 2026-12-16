package dev.webconsole.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.webconsole.ConsoleConfig;
import dev.webconsole.WebConsoleMod;
import dev.webconsole.command.CommandBridge;
import dev.webconsole.log.LogBus;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.ContinuationWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.util.CharsetUtil;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Embedded HTTP + WebSocket server. Serves the bundled terminal page and a
 * single WebSocket endpoint at {@code /ws}.
 */
public final class WebConsoleServer {
    private static final Logger LOGGER = LoggerFactory.getLogger("WebConsole");
    private static final int MAX_WS_FRAME = 1024 * 1024;
    private static final int MAX_TEXT_MESSAGE = 64 * 1024;

    private final ConsoleConfig config;
    private final CommandBridge commands;

    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;
    private volatile boolean stopped;

    public WebConsoleServer(ConsoleConfig config, CommandBridge commands) {
        this.config = config;
        this.commands = commands;
    }

    public synchronized void start() throws Exception {
        if (serverChannel != null) {
            return;
        }

        bossGroup = new NioEventLoopGroup(1, new DefaultThreadFactory("webconsole-boss", true));
        workerGroup = new NioEventLoopGroup(2, new DefaultThreadFactory("webconsole-io", true));

        try {
            ServerBootstrap bootstrap = new ServerBootstrap()
                    .group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .option(ChannelOption.SO_REUSEADDR, true)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel channel) {
                            ChannelPipeline pipeline = channel.pipeline();
                            pipeline.addLast(new HttpServerCodec());
                            pipeline.addLast(new HttpObjectAggregator(64 * 1024));
                            pipeline.addLast(new WebSocketServerProtocolHandler(
                                    "/ws", null, true, MAX_WS_FRAME));
                            pipeline.addLast(new WebSocketFrameAggregator(MAX_WS_FRAME));
                            pipeline.addLast(new WebSocketHandler(commands));
                            pipeline.addLast(new StaticHandler());
                        }
                    });

            ChannelFuture future = bootstrap.bind(config.bind, config.port).sync();
            serverChannel = future.channel();

            int port = config.port;
            if (serverChannel.localAddress() instanceof InetSocketAddress address) {
                port = address.getPort();
            }
            LOGGER.info("Web console listening on http://{}:{}/", config.bind, port);
        } catch (Throwable t) {
            stop();
            throw t;
        }
    }

    public synchronized void stop() {
        if (stopped) {
            return;
        }
        stopped = true;

        Channel channel = serverChannel;
        serverChannel = null;
        if (channel != null) {
            channel.close().syncUninterruptibly();
        }

        if (bossGroup != null) {
            bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
            bossGroup = null;
        }
        if (workerGroup != null) {
            workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
            workerGroup = null;
        }
    }

    public String url() {
        int port = config.port;
        if (serverChannel != null && serverChannel.localAddress() instanceof InetSocketAddress address) {
            port = address.getPort();
        }
        return "http://" + config.bind + ":" + port + "/";
    }

    private static final class WebSocketHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
        private final CommandBridge commands;
        private ClientSession session;

        private WebSocketHandler(CommandBridge commands) {
            this.commands = commands;
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
            if (event instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
                session = new ClientSession(ctx.channel());
                session.sendWelcome(WebConsoleMod.version(), LogBus.get().sessionId());
                LogBus.get().addClient(session);
            }
            super.userEventTriggered(ctx, event);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
            if (frame instanceof TextWebSocketFrame textFrame) {
                String text = textFrame.text();
                if (text.length() <= MAX_TEXT_MESSAGE) {
                    handleText(text);
                }
            } else if (frame instanceof BinaryWebSocketFrame) {
                ctx.close();
            } else if (frame instanceof PingWebSocketFrame ping) {
                ctx.writeAndFlush(new PongWebSocketFrame(ping.content().retain()));
            } else if (frame instanceof CloseWebSocketFrame || frame instanceof ContinuationWebSocketFrame) {
                ctx.close();
            }
        }

        private void handleText(String text) {
            if (session == null) {
                return;
            }

            JsonObject message;
            try {
                JsonElement parsed = JsonParser.parseString(text);
                if (!parsed.isJsonObject()) {
                    session.sendError("Invalid message.");
                    return;
                }
                message = parsed.getAsJsonObject();
            } catch (Exception e) {
                session.sendError("Invalid message.");
                return;
            }

            String type = string(message, "type");
            if (type == null) {
                return;
            }

            switch (type) {
                case "command" -> commands.execute(string(message, "command"), session);
                case "complete" -> {
                    String line = string(message, "line");
                    int cursor = number(message, "cursor", line == null ? 0 : line.length());
                    long id = longNumber(message, "id", 0L);
                    commands.complete(line, cursor, id, session);
                }
                case "ping" -> session.sendPong();
                default -> {
                    // Unknown message types are ignored for forward compatibility.
                }
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            if (session != null) {
                LogBus.get().removeClient(session);
                session = null;
            }
            super.channelInactive(ctx);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            LOGGER.debug("Web console WebSocket error", cause);
            ctx.close();
        }
    }

    private static final class StaticHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
        private static final Map<String, Resource> RESOURCES = Map.of(
                "/", new Resource("web/index.html", "text/html; charset=utf-8"),
                "/index.html", new Resource("web/index.html", "text/html; charset=utf-8"),
                "/app.js", new Resource("web/app.js", "application/javascript; charset=utf-8"),
                "/app.css", new Resource("web/app.css", "text/css; charset=utf-8"),
                "/favicon.svg", new Resource("web/favicon.svg", "image/svg+xml"));

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
            if (!request.decoderResult().isSuccess()) {
                sendError(ctx, request, HttpResponseStatus.BAD_REQUEST);
                return;
            }

            HttpMethod method = request.method();
            if (method != HttpMethod.GET && method != HttpMethod.HEAD) {
                sendError(ctx, request, HttpResponseStatus.METHOD_NOT_ALLOWED);
                return;
            }

            String path = new QueryStringDecoder(request.uri()).path();
            Resource resource = RESOURCES.get(path);
            if (resource == null) {
                sendError(ctx, request, HttpResponseStatus.NOT_FOUND);
                return;
            }

            byte[] body;
            try (InputStream input = WebConsoleServer.class.getResourceAsStream("/" + resource.path)) {
                if (input == null) {
                    sendError(ctx, request, HttpResponseStatus.NOT_FOUND);
                    return;
                }
                body = input.readAllBytes();
            } catch (IOException e) {
                sendError(ctx, request, HttpResponseStatus.INTERNAL_SERVER_ERROR);
                return;
            }

            ByteBuf content = method == HttpMethod.HEAD
                    ? Unpooled.EMPTY_BUFFER
                    : Unpooled.wrappedBuffer(body);
            FullHttpResponse response = new DefaultFullHttpResponse(
                    HttpVersion.HTTP_1_1,
                    HttpResponseStatus.OK,
                    content);

            response.headers().set(HttpHeaderNames.CONTENT_TYPE, resource.contentType);
            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, body.length);
            response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
            response.headers().set("X-Content-Type-Options", "nosniff");

            boolean keepAlive = HttpUtil.isKeepAlive(request);
            HttpUtil.setKeepAlive(response, keepAlive);
            ChannelFuture future = ctx.writeAndFlush(response);
            if (!keepAlive) {
                future.addListener(ChannelFutureListener.CLOSE);
            }
        }

        private static void sendError(ChannelHandlerContext ctx, FullHttpRequest request,
                                      HttpResponseStatus status) {
            byte[] body = (status + "\n").getBytes(StandardCharsets.UTF_8);
            ByteBuf content = request.method() == HttpMethod.HEAD
                    ? Unpooled.EMPTY_BUFFER
                    : Unpooled.wrappedBuffer(body);

            FullHttpResponse response = new DefaultFullHttpResponse(
                    HttpVersion.HTTP_1_1,
                    status,
                    content);
            response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, body.length);

            boolean keepAlive = HttpUtil.isKeepAlive(request);
            HttpUtil.setKeepAlive(response, keepAlive);
            ChannelFuture future = ctx.writeAndFlush(response);
            if (!keepAlive) {
                future.addListener(ChannelFutureListener.CLOSE);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }

    private record Resource(String path, String contentType) {
    }

    private static String string(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        try {
            return element.getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    private static int number(JsonObject object, String key, int fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return element.getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static long longNumber(JsonObject object, String key, long fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return element.getAsLong();
        } catch (Exception e) {
            return fallback;
        }
    }
}
