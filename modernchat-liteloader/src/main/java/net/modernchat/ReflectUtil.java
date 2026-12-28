package net.modernchat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.util.TabCompleter;

/**
 * Cached reflection accessors using Notch, SRG, and MCP names so the mod runs
 * identically on Vanilla+LiteLoader, Forge+LiteLoader, and dev environments
 * without needing a Mixin refmap.
 */
public final class ReflectUtil {
    private static Field guiChatInputField;
    private static Field guiChatTabCompleter;
    private static Field textFieldLineScrollOffset;
    private static Field guiNewChatSentMessages;
    private static Method tabCompleterRequestCompletions;

    // Optional Forge ClientCommandHandler support (null on vanilla LiteLoader)
    private static boolean forgeChecked;
    private static Object forgeClientCommandHandler;
    private static Field forgeLatestAutoComplete;

    private ReflectUtil() {
    }

    private static Field findField(Class<?> clazz, String... names) {
        for (String name : names) {
            try {
                Field f = clazz.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> clazz, Class<?>[] params, String... names) {
        for (String name : names) {
            try {
                Method m = clazz.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    public static GuiTextField getInputField(GuiChat chat) {
        if (guiChatInputField == null) {
            guiChatInputField = findField(GuiChat.class, "inputField", "field_146415_a", "a");
        }
        if (guiChatInputField == null) {
            return null;
        }
        try {
            return (GuiTextField) guiChatInputField.get(chat);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    public static TabCompleter getTabCompleter(GuiChat chat) {
        if (guiChatTabCompleter == null) {
            guiChatTabCompleter = findField(GuiChat.class, "tabCompleter", "field_184096_i", "i");
        }
        if (guiChatTabCompleter == null) {
            return null;
        }
        try {
            return (TabCompleter) guiChatTabCompleter.get(chat);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    public static int getLineScrollOffset(GuiTextField field) {
        if (textFieldLineScrollOffset == null) {
            textFieldLineScrollOffset = findField(GuiTextField.class, "lineScrollOffset", "field_146225_q", "r");
        }
        if (textFieldLineScrollOffset == null) {
            return 0;
        }
        try {
            return textFieldLineScrollOffset.getInt(field);
        } catch (IllegalAccessException e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<String> getSentMessagesField(GuiNewChat chat) {
        if (guiNewChatSentMessages == null) {
            guiNewChatSentMessages = findField(GuiNewChat.class, "sentMessages", "field_146248_g", "g");
        }
        if (guiNewChatSentMessages == null) {
            return chat.getSentMessages();
        }
        try {
            return (java.util.List<String>) guiNewChatSentMessages.get(chat);
        } catch (IllegalAccessException e) {
            return chat.getSentMessages();
        }
    }

    /**
     * Invokes {@code TabCompleter.requestCompletions(prefix)} so both vanilla server packets
     * and third-party mixins (like clientcommands-liteloader's MixinTabCompleter) receive the prefix.
     */
    public static boolean invokeRequestCompletions(TabCompleter completer, String prefix) {
        if (completer == null) {
            return false;
        }
        if (tabCompleterRequestCompletions == null) {
            tabCompleterRequestCompletions = findMethod(
                    TabCompleter.class,
                    new Class<?>[] { String.class },
                    "requestCompletions", "func_186838_a", "a");
        }
        if (tabCompleterRequestCompletions == null) {
            return false;
        }
        try {
            tabCompleterRequestCompletions.invoke(completer, prefix);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Reads Forge's {@code ClientCommandHandler.instance.latestAutoComplete} if Forge is installed.
     */
    public static String[] getForgeClientCompletions() {
        if (!forgeChecked) {
            forgeChecked = true;
            try {
                Class<?> cch = Class.forName("net.minecraftforge.client.ClientCommandHandler");
                Field instField = cch.getField("instance");
                forgeClientCommandHandler = instField.get(null);
                forgeLatestAutoComplete = cch.getField("latestAutoComplete");
            } catch (Throwable ignored) {
                forgeClientCommandHandler = null;
                forgeLatestAutoComplete = null;
            }
        }
        if (forgeClientCommandHandler == null || forgeLatestAutoComplete == null) {
            return null;
        }
        try {
            return (String[]) forgeLatestAutoComplete.get(forgeClientCommandHandler);
        } catch (IllegalAccessException e) {
            return null;
        }
    }
}
