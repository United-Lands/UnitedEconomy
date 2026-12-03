package org.unitedlands.economy.utils;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

public class EconomyActivityLogger {

    private static final DateTimeFormatter FILE_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter ENTRY_TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private record Entry(LocalDate date, String text) {
    }

    private static final Entry STOP = new Entry(null, null);

    private static Path logDirectory;
    private static final LinkedBlockingQueue<Entry> queue = new LinkedBlockingQueue<>();
    private static volatile Thread writerThread;

    public static void init(Path directory) {
        logDirectory = directory;
        try {
            Files.createDirectories(logDirectory);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create log directory: " + directory, e);
        }

        if (writerThread == null) {
            var thread = new Thread(EconomyActivityLogger::runWriter, "unitedeconomy-activity-log");
            thread.setDaemon(true);
            writerThread = thread;
            thread.start();
        }
    }

    public static void shutdown(long timeoutSeconds) {
        var thread = writerThread;
        if (thread == null)
            return;

        writerThread = null;
        queue.offer(STOP);
        try {
            thread.join(timeoutSeconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive())
            System.err.println("[DailyLogger] Timed out flushing activity log.");
    }

    public static void log(String message) {
        writeEntry("INFO", message);
    }

    public static void warn(String message) {
        writeEntry("WARN", message);
    }

    public static void error(String message, Throwable throwable) {
        if (throwable != null) {
            var now = LocalDateTime.now();
            var text = new StringBuilder(formatLine(now, "ERROR", message + " | " + throwable));
            for (StackTraceElement el : throwable.getStackTrace()) {
                text.append(formatLine(now, "ERROR", "    at " + el));
            }
            enqueue(now.toLocalDate(), text.toString());
        } else {
            writeEntry("ERROR", message);
        }
    }

    public static void error(String message) {
        error(message, null);
    }

    private static void writeEntry(String level, String message) {
        var now = LocalDateTime.now();
        enqueue(now.toLocalDate(), formatLine(now, level, message));
    }

    private static String formatLine(LocalDateTime time, String level, String message) {
        return "[" + time.format(ENTRY_TIMESTAMP_FORMAT) + "] [" + level + "] " + message + System.lineSeparator();
    }

    private static void enqueue(LocalDate date, String text) {
        if (logDirectory == null) {
            throw new IllegalStateException("DailyLogger has not been initialised. Call DailyLogger.init() in onEnable().");
        }

        if (writerThread == null) {
            writeDirect(date, text);
            return;
        }

        queue.offer(new Entry(date, text));
    }

    private static Path logFile(LocalDate date) {
        return logDirectory.resolve(date.format(FILE_DATE_FORMAT) + ".log");
    }

    private static void writeDirect(LocalDate date, String text) {
        try {
            Files.writeString(logFile(date), text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[DailyLogger] Failed to write to log file: " + e.getMessage());
            System.err.print(text);
        }
    }

    private static void runWriter() {
        BufferedWriter writer = null;
        LocalDate writerDate = null;
        List<Entry> batch = new ArrayList<>();
        boolean stopRequested = false;

        try {
            while (!stopRequested || !queue.isEmpty()) {
                batch.add(queue.take());
                queue.drainTo(batch);

                for (var entry : batch) {
                    if (entry == STOP) {
                        stopRequested = true;
                        continue;
                    }

                    if (writer == null || !entry.date().equals(writerDate)) {
                        closeQuietly(writer);
                        writer = open(entry.date());
                        writerDate = entry.date();
                    }

                    if (writer == null) {
                        System.err.print(entry.text());
                        continue;
                    }

                    try {
                        writer.write(entry.text());
                    } catch (IOException e) {
                        System.err.println("[DailyLogger] Failed to write to log file: " + e.getMessage());
                        System.err.print(entry.text());
                        closeQuietly(writer);
                        writer = null;
                    }
                }
                batch.clear();

                if (writer != null) {
                    try {
                        writer.flush();
                    } catch (IOException e) {
                        System.err.println("[DailyLogger] Failed to flush log file: " + e.getMessage());
                        closeQuietly(writer);
                        writer = null;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            for (var entry : batch)
                if (entry != STOP)
                    writeDirect(entry.date(), entry.text());
            Entry entry;
            while ((entry = queue.poll()) != null)
                if (entry != STOP)
                    writeDirect(entry.date(), entry.text());
        } finally {
            closeQuietly(writer);
        }
    }

    private static BufferedWriter open(LocalDate date) {
        try {
            return Files.newBufferedWriter(logFile(date), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[DailyLogger] Failed to open log file: " + e.getMessage());
            return null;
        }
    }

    private static void closeQuietly(BufferedWriter writer) {
        if (writer == null)
            return;
        try {
            writer.close();
        } catch (IOException ignored) {
        }
    }
}
