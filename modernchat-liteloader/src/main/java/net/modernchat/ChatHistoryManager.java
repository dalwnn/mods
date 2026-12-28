package net.modernchat;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiNewChat;

/**
 * Persists sent chat/command history across disconnects and game restarts (command_history.txt)
 * and provides non-destructive Up/Down history browsing inside GuiChat so typed drafts and
 * in-session edits are never lost.
 */
public final class ChatHistoryManager {
    private static final int MAX_HISTORY = 200;
    private static final List<String> HISTORY = new ArrayList<>();
    private static File historyFile;
    private static boolean loaded = false;

    private ChatHistoryManager() {
    }

    public static void init(File mcDir) {
        if (loaded) {
            return;
        }
        loaded = true;
        historyFile = new File(mcDir, "command_history.txt");
        loadFromDisk();
    }

    private static void ensureLoaded() {
        if (!loaded) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.mcDataDir != null) {
                init(mc.mcDataDir);
            }
        }
    }

    public static synchronized List<String> getHistory() {
        ensureLoaded();
        return new ArrayList<>(HISTORY);
    }

    /**
     * Ensures vanilla's {@code GuiNewChat.sentMessages} stays populated with our persisted history.
     */
    public static synchronized void syncIntoVanilla(GuiNewChat chatGui) {
        ensureLoaded();
        if (chatGui == null) {
            return;
        }
        List<String> vanilla = ReflectUtil.getSentMessagesField(chatGui);
        if (vanilla == null) {
            return;
        }
        if (vanilla.isEmpty() && !HISTORY.isEmpty()) {
            vanilla.addAll(HISTORY);
        }
    }

    /**
     * Records a sent message/command, deduplicating older identical entries and persisting to disk.
     */
    public static synchronized void recordSentMessage(String message) {
        ensureLoaded();
        if (message == null) {
            return;
        }
        String cleaned = message.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.isEmpty()) {
            return;
        }
        // Move duplicate to the newest slot (like modern MC / shell history)
        HISTORY.remove(cleaned);
        HISTORY.add(cleaned);
        while (HISTORY.size() > MAX_HISTORY) {
            HISTORY.remove(0);
        }
        saveToDisk();
    }

    private static void loadFromDisk() {
        if (historyFile == null || !historyFile.isFile()) {
            return;
        }
        HISTORY.clear();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(historyFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    HISTORY.remove(trimmed);
                    HISTORY.add(trimmed);
                }
            }
            while (HISTORY.size() > MAX_HISTORY) {
                HISTORY.remove(0);
            }
        } catch (IOException ignored) {
        }
    }

    private static void saveToDisk() {
        if (historyFile == null) {
            return;
        }
        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(historyFile, false), StandardCharsets.UTF_8))) {
            for (String entry : HISTORY) {
                writer.write(entry);
                writer.newLine();
            }
        } catch (IOException ignored) {
        }
    }

    /**
     * Per-open-GuiChat browsing session.
     *
     * Unlike vanilla 1.12.2 (which discards edits to history slots and loses drafts easily),
     * every slot (including the bottom draft slot {@code cursor == snapshot.size()}) is cached
     * in {@code sessionEdits} before moving Up or Down.
     */
    public static final class Session {
        private final List<String> snapshot;
        private int cursor;
        private final Map<Integer, String> sessionEdits = new HashMap<>();

        public Session(List<String> currentHistory, String initialDraft) {
            this.snapshot = new ArrayList<>(currentHistory);
            this.cursor = this.snapshot.size();
            this.sessionEdits.put(this.cursor, initialDraft == null ? "" : initialDraft);
        }

        /**
         * Moves {@code delta} steps in history (-1 = Up/older, +1 = Down/newer), saving
         * {@code currentText} for the slot being left and returning the text for the target slot,
         * or {@code null} if already at the boundary.
         */
        public String move(int delta, String currentText) {
            int max = snapshot.size();
            int next = cursor + delta;
            if (next < 0) {
                next = 0;
            } else if (next > max) {
                next = max;
            }
            if (next == cursor) {
                return null;
            }
            // Preserve whatever the player had written in the current slot (draft OR edited history!)
            sessionEdits.put(cursor, currentText == null ? "" : currentText);
            cursor = next;
            if (sessionEdits.containsKey(cursor)) {
                return sessionEdits.get(cursor);
            }
            return cursor == max ? "" : snapshot.get(cursor);
        }

        public int getCursor() {
            return cursor;
        }

        public int getSize() {
            return snapshot.size();
        }
    }
}
