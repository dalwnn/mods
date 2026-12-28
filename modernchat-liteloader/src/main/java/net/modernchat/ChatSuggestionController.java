package net.modernchat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.util.TabCompleter;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextFormatting;

/**
 * Replicates modern (1.13+) Minecraft's {@code CommandSuggestions} popup and inline grey ghost
 * preview inside 1.12.2's {@link GuiChat}.
 *
 * - Auto-requests completions (debounced) as you type `/` commands and filters cached completions
 *   at 0ms latency while typing within the same word token.
 * - Routes requests through vanilla's {@link TabCompleter#requestCompletions(String)} so server
 *   packets, clientcommands-liteloader, and Forge ClientCommandHandler all integrate automatically.
 * - Never spams the chat window with comma-separated completion lists.
 */
public final class ChatSuggestionController {
    private static final int MAX_VISIBLE_SUGGESTIONS = 10;
    private static final int ROW_HEIGHT = 12;
    private static final int BOX_PADDING_X = 2;
    private static final long DEBOUNCE_NANOS = 100_000_000L; // 100 ms

    private final GuiChat chatGui;
    private final GuiTextField inputField;
    private final TabCompleter tabCompleter;

    // Raw completions from server / client mods for the last requested prefix
    private final List<String> rawCompletions = new ArrayList<>();
    private String rawContext = null; // text[0..tokenStart] when rawCompletions were fetched
    private String rawToken = "";     // token that was actually requested (only reuse cache when narrowing!)

    // Currently filtered suggestions shown in the popup
    private final List<String> filtered = new ArrayList<>();
    private int selectedIndex = 0;
    private int scrollOffset = 0;
    private boolean popupVisible = false;
    private boolean manuallyDismissed = false;
    private boolean cyclingTab = false;
    private String cycleBaseText = null;
    private int cycleTokenStart = 0;

    // Pending debounced server request
    private String pendingPrefix = null;
    private long pendingRequestTime = 0L;
    private String inFlightContext = null;
    private String inFlightToken = "";

    // Last rendered popup bounds for mouse hover/click/scroll
    private int boxX, boxY, boxWidth, boxHeight;
    private int lastMouseX = -1, lastMouseY = -1;

    // Track last text/cursor so edits trigger live updates cleanly
    private String lastObservedText = "";
    private int lastObservedCursor = 0;

    public ChatSuggestionController(GuiChat chatGui, GuiTextField inputField, TabCompleter tabCompleter) {
        this.chatGui = chatGui;
        this.inputField = inputField;
        this.tabCompleter = tabCompleter;
        if (inputField != null) {
            this.lastObservedText = inputField.getText();
            this.lastObservedCursor = inputField.getCursorPosition();
        }
    }

    public TabCompleter getTabCompleter() {
        return tabCompleter;
    }

    public boolean isPopupVisible() {
        return popupVisible && !filtered.isEmpty();
    }

    public void dismiss() {
        popupVisible = false;
        manuallyDismissed = true;
        cyclingTab = false;
    }

    public void clearAll() {
        rawCompletions.clear();
        rawContext = null;
        rawToken = "";
        filtered.clear();
        popupVisible = false;
        manuallyDismissed = false;
        cyclingTab = false;
        pendingPrefix = null;
        inFlightContext = null;
        inFlightToken = "";
    }

    /**
     * Called each tick from {@link GuiChat#updateScreen()}. Flushes any debounced completion request.
     */
    public void tick() {
        if (inputField == null) {
            return;
        }
        // Catch external text changes (e.g., initial "/" key opening chat)
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        if (!text.equals(lastObservedText) || cursor != lastObservedCursor) {
            onInputChanged(false);
        }

        if (pendingPrefix != null && System.nanoTime() >= pendingRequestTime) {
            String prefix = pendingPrefix;
            pendingPrefix = null;
            sendCompletionRequestNow(prefix);
        }
    }

    /**
     * Called right after the player types, deletes, pastes, or moves the cursor in the chat box.
     */
    public void onInputChanged(boolean fromHistoryNavigation) {
        if (inputField == null) {
            return;
        }
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        lastObservedText = text;
        lastObservedCursor = cursor;
        cyclingTab = false;
        manuallyDismissed = false;

        if (fromHistoryNavigation) {
            // Don't auto-pop suggestions over a recalled history message unless the user edits it
            popupVisible = false;
            pendingPrefix = null;
            return;
        }

        if (text.isEmpty() || !text.startsWith("/")) {
            // In regular chat, only show popup if explicitly requested with Tab
            if (!popupVisible) {
                filtered.clear();
                pendingPrefix = null;
                return;
            }
        }

        String prefix = text.substring(0, Math.min(cursor, text.length()));
        int tokenStart = getTokenStart(prefix);
        String context = prefix.substring(0, tokenStart);
        String token = prefix.substring(tokenStart);

        // Drop stale server replies from an earlier argument context while typing fast on multiplayer
        if (inFlightContext != null && !inFlightContext.equals(context)) {
            return;
        }
        inFlightContext = null;

        if (canReuseCachedCompletions(context, token)) {
            // Same word position and strictly narrowing the requested prefix — filter at 0ms latency!
            refilter(token, true);
        } else if (text.startsWith("/")) {
            // New argument, backspaced past cached prefix, or special trigger char — schedule debounced request
            if (!context.equals(rawContext)) {
                filtered.clear();
                popupVisible = false;
            }
            pendingPrefix = prefix;
            pendingRequestTime = System.nanoTime() + DEBOUNCE_NANOS;
        } else {
            popupVisible = false;
            filtered.clear();
            pendingPrefix = null;
        }
    }

    /**
     * Returns true only when {@code rawCompletions} was fetched for the same argument context and a
     * shorter-or-equal prefix of {@code token} (and no new dynamic trigger char like '!' was typed).
     */
    boolean canReuseCachedCompletions(String context, String token) {
        if (rawCompletions.isEmpty() || !context.equals(rawContext)) {
            return false;
        }
        String lowerToken = token.toLowerCase(Locale.ROOT);
        String lowerRaw = rawToken.toLowerCase(Locale.ROOT);
        if (!lowerToken.startsWith(lowerRaw)) {
            return false;
        }
        // Re-query when dynamic prefix characters are newly typed (e.g. "!curses", "@p", "minecraft:")
        if (hasSpecialTrigger(token) && !hasSpecialTrigger(rawToken)) {
            return false;
        }
        return true;
    }

    private static boolean hasSpecialTrigger(String token) {
        return token.startsWith("!") || token.startsWith("@") || token.indexOf(':') >= 0
                || token.indexOf('[') >= 0 || token.indexOf('{') >= 0;
    }

    /**
     * Handles the Tab key (with optional Shift for reverse cycling).
     */
    public void onTabPressed(boolean shiftDown) {
        if (inputField == null) {
            return;
        }
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        if (cursor <= 0 || text.isEmpty()) {
            return;
        }

        manuallyDismissed = false;

        if (isPopupVisible()) {
            if (cyclingTab) {
                cycleSelection(shiftDown ? -1 : 1);
                applySuggestionForCycle();
            } else {
                // First Tab press while popup is open: accept the currently selected suggestion
                if (filtered.size() == 1) {
                    applySelectedSuggestion(true);
                } else {
                    String prefix = text.substring(0, Math.min(cursor, text.length()));
                    cycleTokenStart = getTokenStart(prefix);
                    cycleBaseText = text;
                    cyclingTab = true;
                    applySuggestionForCycle();
                }
            }
            return;
        }

        // Popup not open yet: fetch completions immediately (no debounce)
        String prefix = text.substring(0, Math.min(cursor, text.length()));
        int tokenStart = getTokenStart(prefix);
        String context = prefix.substring(0, tokenStart);
        String token = prefix.substring(tokenStart);

        // Drop stale server replies from an earlier argument context while typing fast on multiplayer
        if (inFlightContext != null && !inFlightContext.equals(context)) {
            return;
        }
        inFlightContext = null;

        if (canReuseCachedCompletions(context, token)) {
            refilter(token, true);
            if (filtered.size() == 1) {
                applySelectedSuggestion(true);
            } else if (!filtered.isEmpty()) {
                popupVisible = true;
                cycleTokenStart = tokenStart;
                cycleBaseText = text;
                cyclingTab = true;
                applySuggestionForCycle();
            }
            return;
        }

        // For non-command chat, immediately populate matching player names while waiting for server
        if (!text.startsWith("/")) {
            List<String> players = getOnlinePlayerNames();
            if (!players.isEmpty()) {
                rawContext = context;
                rawToken = "";
                rawCompletions.clear();
                rawCompletions.addAll(players);
                refilter(token, true);
            }
        }

        pendingPrefix = null;
        sendCompletionRequestNow(prefix);
    }

    /**
     * Moves suggestion highlight up (-1) or down (+1).
     */
    public void cycleSelection(int delta) {
        if (filtered.isEmpty()) {
            return;
        }
        int size = filtered.size();
        selectedIndex = (selectedIndex + delta) % size;
        if (selectedIndex < 0) {
            selectedIndex += size;
        }
        ensureSelectionVisible();
    }

    /**
     * Called by {@code MixinTabCompleter} when server + client-mod completions arrive.
     */
    public void onCompletionsReceived(String[] newCompletions) {
        if (inputField == null) {
            return;
        }
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        String prefix = text.substring(0, Math.min(cursor, text.length()));
        int tokenStart = getTokenStart(prefix);
        String context = prefix.substring(0, tokenStart);
        String token = prefix.substring(tokenStart);

        // Drop stale server replies from an earlier argument context while typing fast on multiplayer
        if (inFlightContext != null && !inFlightContext.equals(context)) {
            return;
        }
        String fetchedToken = inFlightContext != null ? inFlightToken : token;
        inFlightContext = null;
        inFlightToken = "";

        Set<String> merged = new LinkedHashSet<>();
        if (newCompletions != null) {
            for (String s : newCompletions) {
                if (s != null && !s.isEmpty()) {
                    merged.add(TextFormatting.getTextWithoutFormattingCodes(s));
                }
            }
        }
        // Also merge Forge ClientCommandHandler completions if present
        String[] forgeCompl = ReflectUtil.getForgeClientCompletions();
        if (forgeCompl != null) {
            for (String s : forgeCompl) {
                if (s != null && !s.isEmpty()) {
                    merged.add(TextFormatting.getTextWithoutFormattingCodes(s));
                }
            }
        }

        rawContext = context;
        rawToken = fetchedToken;
        rawCompletions.clear();
        rawCompletions.addAll(merged);

        if (!manuallyDismissed) {
            refilter(token, true);
        }
    }

    private void sendCompletionRequestNow(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.player == null || mc.player.connection == null) {
            return;
        }
        int tokenStart = getTokenStart(prefix);
        String context = prefix.substring(0, tokenStart);
        String token = prefix.substring(tokenStart);
        inFlightContext = context;
        inFlightToken = token;
        ReflectUtil.invokeRequestCompletions(tabCompleter, prefix);

        // If Forge ClientCommandHandler populated client completions synchronously, show them
        // right away (even before the server replies or if a server drops unknown commands)
        String[] forgeCompl = ReflectUtil.getForgeClientCompletions();
        if (forgeCompl != null && forgeCompl.length > 0 && !manuallyDismissed) {
            Set<String> clientOnly = new LinkedHashSet<>();
            for (String s : forgeCompl) {
                if (s != null && !s.isEmpty()) {
                    clientOnly.add(TextFormatting.getTextWithoutFormattingCodes(s));
                }
            }
            if (!clientOnly.isEmpty()) {
                rawContext = context;
                rawToken = token;
                rawCompletions.clear();
                rawCompletions.addAll(clientOnly);
                refilter(token, true);
            }
        }
    }

    void refilter(String token, boolean showPopup) {
        List<String> matches = filterAndSort(rawCompletions, token);
        filtered.clear();
        filtered.addAll(matches);
        selectedIndex = 0;
        scrollOffset = 0;

        // Hide popup if the only match is already typed verbatim
        if (filtered.isEmpty() || (filtered.size() == 1 && filtered.get(0).equalsIgnoreCase(token))) {
            popupVisible = false;
        } else if (showPopup) {
            popupVisible = true;
        }
    }

    /**
     * Filters and sorts completions: case-insensitive prefix matches first (alphabetical),
     * then case-insensitive substring matches (alphabetical).
     */
    public static List<String> filterAndSort(Collection<String> candidates, String token) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        String lowerToken = token == null ? "" : token.toLowerCase(Locale.ROOT);
        List<String> prefixMatches = new ArrayList<>();
        List<String> containsMatches = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty() || !seen.add(candidate)) {
                continue;
            }
            if (lowerToken.isEmpty()) {
                prefixMatches.add(candidate);
            } else {
                String lower = candidate.toLowerCase(Locale.ROOT);
                if (lower.startsWith(lowerToken)) {
                    prefixMatches.add(candidate);
                } else if (lower.contains(lowerToken)) {
                    containsMatches.add(candidate);
                }
            }
        }

        Comparator<String> ci = String.CASE_INSENSITIVE_ORDER;
        Collections.sort(prefixMatches, ci);
        Collections.sort(containsMatches, ci);

        List<String> result = new ArrayList<>(prefixMatches.size() + containsMatches.size());
        result.addAll(prefixMatches);
        result.addAll(containsMatches);
        return result;
    }

    public static int getTokenStart(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return 0;
        }
        int lastSpace = prefix.lastIndexOf(' ');
        return lastSpace < 0 ? 0 : lastSpace + 1;
    }

    /**
     * Computes the inline ghost suffix for the currently selected suggestion, or {@code ""} if none.
     */
    public static String computeGhostSuffix(String fullText, int cursor, String suggestion) {
        if (fullText == null || suggestion == null || suggestion.isEmpty()) {
            return "";
        }
        // Only show inline ghost text when cursor is at the end of the line
        if (cursor != fullText.length()) {
            return "";
        }
        int tokenStart = getTokenStart(fullText);
        String token = fullText.substring(tokenStart);
        if (token.isEmpty()) {
            return suggestion;
        }
        if (suggestion.length() > token.length()
                && suggestion.regionMatches(true, 0, token, 0, token.length())) {
            return suggestion.substring(token.length());
        }
        return "";
    }

    private void applySelectedSuggestion(boolean closePopup) {
        if (filtered.isEmpty() || selectedIndex < 0 || selectedIndex >= filtered.size()) {
            return;
        }
        String suggestion = filtered.get(selectedIndex);
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        String beforeCursor = text.substring(0, Math.min(cursor, text.length()));
        String afterCursor = text.substring(Math.min(cursor, text.length()));
        int tokenStart = getTokenStart(beforeCursor);

        String newText = beforeCursor.substring(0, tokenStart) + suggestion + afterCursor;
        int newCursor = tokenStart + suggestion.length();
        inputField.setText(newText);
        inputField.setCursorPosition(newCursor);
        lastObservedText = inputField.getText();
        lastObservedCursor = inputField.getCursorPosition();
        cyclingTab = false;
        if (closePopup) {
            popupVisible = false;
        }
    }

    private void applySuggestionForCycle() {
        if (filtered.isEmpty() || selectedIndex < 0 || selectedIndex >= filtered.size()) {
            return;
        }
        String suggestion = filtered.get(selectedIndex);
        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        String beforeCursor = text.substring(0, Math.min(cursor, text.length()));
        String afterCursor = text.substring(Math.min(cursor, text.length()));
        int tokenStart = Math.min(cycleTokenStart, beforeCursor.length());

        String newText = beforeCursor.substring(0, tokenStart) + suggestion + afterCursor;
        int newCursor = tokenStart + suggestion.length();
        inputField.setText(newText);
        inputField.setCursorPosition(newCursor);
        lastObservedText = inputField.getText();
        lastObservedCursor = inputField.getCursorPosition();
    }

    private void ensureSelectionVisible() {
        if (selectedIndex < scrollOffset) {
            scrollOffset = selectedIndex;
        } else if (selectedIndex >= scrollOffset + MAX_VISIBLE_SUGGESTIONS) {
            scrollOffset = selectedIndex - MAX_VISIBLE_SUGGESTIONS + 1;
        }
        int maxScroll = Math.max(0, filtered.size() - MAX_VISIBLE_SUGGESTIONS);
        scrollOffset = MathHelper.clamp(scrollOffset, 0, maxScroll);
    }

    /**
     * Renders both the inline grey ghost preview (inside the chat bar) and the floating 1.13+
     * suggestion popup directly above the current word token.
     */
    public void render(FontRenderer font, int screenWidth, int screenHeight, int mouseX, int mouseY) {
        if (!isPopupVisible() || inputField == null) {
            return;
        }

        String text = inputField.getText();
        int cursor = inputField.getCursorPosition();
        String selected = filtered.get(selectedIndex);

        // 1. Render inline grey ghost preview right after typed text
        String ghost = computeGhostSuffix(text, cursor, selected);
        if (!ghost.isEmpty()) {
            int lineScroll = ReflectUtil.getLineScrollOffset(inputField);
            String visibleBefore = lineScroll <= text.length() ? text.substring(lineScroll) : "";
            String trimmedVisible = font.trimStringToWidth(visibleBefore, inputField.getWidth());
            int textEndX = 4 + font.getStringWidth(trimmedVisible);
            int remainingWidth = (screenWidth - 4) - textEndX;
            if (remainingWidth > 0) {
                String visibleGhost = font.trimStringToWidth(ghost, remainingWidth);
                if (!visibleGhost.isEmpty()) {
                    font.drawStringWithShadow(visibleGhost, textEndX, screenHeight - 12, 0xFF808080);
                }
            }
        }

        // 2. Compute floating popup dimensions and anchor X above the current token
        int visibleCount = Math.min(filtered.size(), MAX_VISIBLE_SUGGESTIONS);
        int maxEntryWidth = 0;
        for (int i = 0; i < filtered.size(); i++) {
            int w = font.getStringWidth(filtered.get(i));
            if (w > maxEntryWidth) {
                maxEntryWidth = w;
            }
        }

        boxWidth = Math.min(screenWidth - 8, maxEntryWidth + BOX_PADDING_X * 2 + 4);
        boxHeight = visibleCount * ROW_HEIGHT;

        int tokenStart = getTokenStart(text.substring(0, Math.min(cursor, text.length())));
        int lineScroll = ReflectUtil.getLineScrollOffset(inputField);
        int anchorOffset = Math.max(0, tokenStart - lineScroll);
        String visibleUpToToken = lineScroll <= text.length()
                ? text.substring(lineScroll, Math.min(text.length(), lineScroll + anchorOffset))
                : "";
        int preferredX = 4 + font.getStringWidth(visibleUpToToken) - BOX_PADDING_X;
        boxX = MathHelper.clamp(preferredX, 2, Math.max(2, screenWidth - boxWidth - 2));
        boxY = screenHeight - 14 - boxHeight;

        // 3. Mouse hover selection (only when mouse actually moves so Up/Down arrows aren't overridden)
        if (mouseX != lastMouseX || mouseY != lastMouseY) {
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            if (isMouseOverPopup(mouseX, mouseY)) {
                int hoveredRow = (mouseY - boxY) / ROW_HEIGHT;
                int hoveredIdx = scrollOffset + hoveredRow;
                if (hoveredIdx >= 0 && hoveredIdx < filtered.size()) {
                    selectedIndex = hoveredIdx;
                }
            }
        }

        // 4. Draw dark popup box + entries
        Gui.drawRect(boxX - 1, boxY - 1, boxX + boxWidth + 1, boxY + boxHeight + 1, 0xD0000000);

        boolean canScrollUp = scrollOffset > 0;
        boolean canScrollDown = scrollOffset + visibleCount < filtered.size();

        // Subtle dotted scroll indicators at top/bottom edge (matches vanilla 1.13+ CommandSuggestions)
        if (canScrollUp) {
            for (int px = 0; px < boxWidth; px += 2) {
                Gui.drawRect(boxX + px, boxY - 1, boxX + px + 1, boxY, 0xFFFFFFFF);
            }
        }
        if (canScrollDown) {
            for (int px = 0; px < boxWidth; px += 2) {
                Gui.drawRect(boxX + px, boxY + boxHeight, boxX + px + 1, boxY + boxHeight + 1, 0xFFFFFFFF);
            }
        }

        for (int i = 0; i < visibleCount; i++) {
            int idx = scrollOffset + i;
            if (idx >= filtered.size()) {
                break;
            }
            String entry = filtered.get(idx);
            int rowY = boxY + i * ROW_HEIGHT;
            boolean isSelected = idx == selectedIndex;
            if (isSelected) {
                Gui.drawRect(boxX, rowY, boxX + boxWidth, rowY + ROW_HEIGHT, 0x55FFFFFF);
            }
            int color = isSelected ? 0xFFFFFF00 : 0xFFAAAAAA;
            String drawStr = font.trimStringToWidth(entry, boxWidth - BOX_PADDING_X * 2);
            font.drawStringWithShadow(drawStr, boxX + BOX_PADDING_X, rowY + 2, color);
        }
    }

    public boolean isMouseOverPopup(int mouseX, int mouseY) {
        return isPopupVisible()
                && mouseX >= boxX && mouseX <= boxX + boxWidth
                && mouseY >= boxY && mouseY <= boxY + boxHeight;
    }

    public boolean handleMouseClick(int mouseX, int mouseY, int mouseButton) {
        if (mouseButton != 0 || !isMouseOverPopup(mouseX, mouseY)) {
            return false;
        }
        int clickedRow = (mouseY - boxY) / ROW_HEIGHT;
        int clickedIdx = scrollOffset + clickedRow;
        if (clickedIdx >= 0 && clickedIdx < filtered.size()) {
            selectedIndex = clickedIdx;
            applySelectedSuggestion(true);
            return true;
        }
        return false;
    }

    public boolean handleMouseScroll(int mouseX, int mouseY, int wheelDelta) {
        if (!isMouseOverPopup(mouseX, mouseY)) {
            return false;
        }
        int step = wheelDelta > 0 ? -1 : 1;
        int maxScroll = Math.max(0, filtered.size() - MAX_VISIBLE_SUGGESTIONS);
        scrollOffset = MathHelper.clamp(scrollOffset + step, 0, maxScroll);
        return true;
    }

    private static List<String> getOnlinePlayerNames() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.player == null || mc.player.connection == null) {
            return Collections.emptyList();
        }
        NetHandlerPlayClient conn = mc.player.connection;
        List<String> names = new ArrayList<>();
        for (NetworkPlayerInfo info : conn.getPlayerInfoMap()) {
            if (info != null && info.getGameProfile() != null && info.getGameProfile().getName() != null) {
                names.add(info.getGameProfile().getName());
            }
        }
        return names;
    }
}
