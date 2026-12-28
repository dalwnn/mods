package net.modernchat.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.GuiNewChat;
import net.modernchat.ChatHistoryManager;
import net.modernchat.ReflectUtil;

/**
 * Keeps sent chat/command history across disconnects and persists it to command_history.txt.
 */
@Mixin(GuiNewChat.class)
public abstract class MixinGuiNewChat {

    /**
     * Prevents vanilla from wiping {@code sentMessages} when disconnecting or switching worlds.
     */
    @ModifyVariable(method = {
            "a(Z)V",
            "func_146231_a(Z)V",
            "clearChatMessages(Z)V"
    }, at = @At("HEAD"), argsOnly = true, remap = false)
    private boolean preserveSentHistoryOnClear(boolean clearSentMsgHistory) {
        return false;
    }

    /**
     * Persists every sent message/command and keeps vanilla's list deduplicated in sync.
     */
    @Inject(method = {
            "a(Ljava/lang/String;)V",
            "func_146239_a(Ljava/lang/String;)V",
            "addToSentMessages(Ljava/lang/String;)V"
    }, at = @At("HEAD"), cancellable = true, remap = false)
    private void onAddToSentMessages(String message, CallbackInfo ci) {
        ChatHistoryManager.recordSentMessage(message);
        GuiNewChat self = (GuiNewChat) (Object) this;
        List<String> sent = ReflectUtil.getSentMessagesField(self);
        if (sent != null) {
            sent.clear();
            sent.addAll(ChatHistoryManager.getHistory());
            ci.cancel();
        }
    }
}
