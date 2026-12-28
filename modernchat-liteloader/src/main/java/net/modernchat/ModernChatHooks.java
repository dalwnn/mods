package net.modernchat;

import net.minecraft.util.TabCompleter;

/**
 * Tracks the currently open {@link ChatSuggestionController} so {@code MixinTabCompleter}
 * only intercepts completions belonging to {@code GuiChat} (leaving command blocks untouched).
 */
public final class ModernChatHooks {
    private static ChatSuggestionController activeController;

    private ModernChatHooks() {
    }

    public static void setActiveController(ChatSuggestionController controller) {
        activeController = controller;
    }

    public static void clearActiveController(ChatSuggestionController controller) {
        if (activeController == controller) {
            activeController = null;
        }
    }

    public static boolean handleTabCompletions(TabCompleter source, String[] completions) {
        ChatSuggestionController controller = activeController;
        if (controller != null && controller.getTabCompleter() == source) {
            controller.onCompletionsReceived(completions);
            return true;
        }
        return false;
    }
}
