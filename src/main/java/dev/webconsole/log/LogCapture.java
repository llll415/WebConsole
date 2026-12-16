package dev.webconsole.log;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Attaches a Log4j appender to the root logger as early as possible (pre-launch).
 *
 * <p>The appender renders the same information the vanilla console shows, with
 * level colours, and feeds it into {@link LogBus}. Minecraft's dedicated console
 * also writes command feedback through its logger, so command output appears here
 * without any special handling.</p>
 */
public final class LogCapture {
    private static final String APPENDER_NAME = "WebConsole";
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern ANSI_CSI = Pattern.compile("\u001B\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern ANSI_OSC = Pattern.compile("\u001B\\][^\u0007]*(?:\u0007|\u001B\\\\)");
    private static final Pattern ANSI_OTHER = Pattern.compile("\u001B[@-_]");

    private static final BlockingQueue<List<String>> QUEUE = new ArrayBlockingQueue<>(8192);
    private static final AtomicBoolean WORKER_STARTED = new AtomicBoolean();

    private static volatile int maxLineLength = 8192;
    private static WebConsoleAppender appender;
    private static LoggerContext attachedContext;

    private LogCapture() {
    }

    public static synchronized void init(int lineLimit) {
        maxLineLength = lineLimit;
        if (appender == null) {
            appender = new WebConsoleAppender();
        }
        startWorker();
        ensureAttached();
    }

    /**
     * Appenders run on whatever thread logged the message. Sending WebSocket frames
     * from that thread can make Netty log again and re-enter Log4j, so the appender
     * only formats and enqueues. A single daemon thread owns all delivery.
     */
    private static void startWorker() {
        if (!WORKER_STARTED.compareAndSet(false, true)) {
            return;
        }

        Thread worker = new Thread(() -> {
            List<List<String>> batches = new ArrayList<>();
            List<String> combined = new ArrayList<>();
            while (true) {
                try {
                    List<String> first = QUEUE.poll(1, TimeUnit.SECONDS);
                    if (first == null) {
                        continue;
                    }

                    batches.clear();
                    batches.add(first);
                    QUEUE.drainTo(batches, 63);

                    combined.clear();
                    for (List<String> batch : batches) {
                        combined.addAll(batch);
                    }
                    if (!combined.isEmpty()) {
                        LogBus.get().appendLines(combined);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable ignored) {
                    // Keep the delivery thread alive no matter what a client does.
                }
            }
        }, "webconsole-log");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Re-attaches the appender if Log4j was reconfigured (or if this is the first call).
     * Safe to call repeatedly.
     */
    public static synchronized void ensureAttached() {
        if (appender == null) {
            return;
        }

        org.apache.logging.log4j.spi.LoggerContext rawContext = LogManager.getContext(false);
        if (!(rawContext instanceof LoggerContext context)) {
            return;
        }

        boolean changed = false;
        Configuration configuration = context.getConfiguration();
        if (configuration.getAppender(APPENDER_NAME) == null) {
            if (!appender.isStarted()) {
                appender.start();
            }
            configuration.addAppender(appender);
            changed = true;
        }

        LoggerConfig root = configuration.getRootLogger();
        if (!root.getAppenders().containsKey(APPENDER_NAME)) {
            root.addAppender(appender, Level.ALL, null);
            changed = true;
        }

        if (changed || attachedContext != context) {
            context.updateLoggers();
            attachedContext = context;
        }
    }

    private static List<String> format(LogEvent event) {
        String message = messageOf(event);
        Throwable thrown = event.getThrown();
        if (thrown != null) {
            StringWriter stack = new StringWriter();
            thrown.printStackTrace(new PrintWriter(stack));
            message = message.isEmpty() ? stack.toString() : message + System.lineSeparator() + stack;
        }

        String clean = sanitize(message);
        String[] rawLines = clean.split("\n", -1);

        int end = rawLines.length;
        while (end > 0 && rawLines[end - 1].isEmpty()) {
            end--;
        }

        String time = TIME_FORMATTER.format(
                Instant.ofEpochMilli(event.getTimeMillis()).atZone(ZoneId.systemDefault()));
        String thread = sanitizeInline(event.getThreadName());
        String level = event.getLevel().name();
        String color = colorFor(event.getLevel());

        String prefix = "\u001B[90m[" + time + "]\u001B[0m "
                + "\u001B[90m[" + thread + "/\u001B[0m"
                + color + level + "\u001B[0m\u001B[90m]\u001B[0m: ";

        List<String> result = new ArrayList<>(Math.max(1, end));
        if (end == 0) {
            result.add(prefix);
            return result;
        }

        for (int i = 0; i < end; i++) {
            String line = truncate(rawLines[i]);
            if (i == 0) {
                result.add(prefix + line);
            } else {
                result.add("\u001B[90m    " + line + "\u001B[0m");
            }
        }
        return result;
    }

    private static String messageOf(LogEvent event) {
        try {
            if (event.getMessage() == null) {
                return "";
            }
            String message = event.getMessage().getFormattedMessage();
            return message == null ? "" : message;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String sanitize(String value) {
        String result = ANSI_CSI.matcher(value).replaceAll("");
        result = ANSI_OSC.matcher(result).replaceAll("");
        result = ANSI_OTHER.matcher(result).replaceAll("");

        StringBuilder builder = new StringBuilder(result.length());
        for (int i = 0; i < result.length(); i++) {
            char c = result.charAt(i);
            if (c == '\n') {
                builder.append('\n');
            } else if (c == '\t') {
                builder.append("    ");
            } else if (c >= 0x20 && c != 0x7F) {
                builder.append(c);
            }
        }
        return builder.toString();
    }

    private static String sanitizeInline(String value) {
        if (value == null) {
            return "?";
        }
        String clean = sanitize(value).replace('\n', ' ').trim();
        return clean.length() > 64 ? clean.substring(0, 64) : clean;
    }

    private static String truncate(String value) {
        int limit = maxLineLength;
        if (value.length() <= limit) {
            return value;
        }
        return value.substring(0, limit) + "...";
    }

    private static String colorFor(Level level) {
        if (level == Level.ERROR || level == Level.FATAL) {
            return "\u001B[31m";
        }
        if (level == Level.WARN) {
            return "\u001B[33m";
        }
        if (level == Level.INFO) {
            return "\u001B[32m";
        }
        if (level == Level.DEBUG || level == Level.TRACE) {
            return "\u001B[90m";
        }
        return "\u001B[37m";
    }

    private static final class WebConsoleAppender extends AbstractAppender {
        private WebConsoleAppender() {
            super(APPENDER_NAME, null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            try {
                List<String> lines = format(event);
                if (!lines.isEmpty()) {
                    // Drop only if the delivery queue is completely saturated.
                    QUEUE.offer(lines);
                }
            } catch (Throwable ignored) {
                // Logging must never break the server.
            }
        }
    }
}
