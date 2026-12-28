package net.modernchat.mixin;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.util.TabCompleter;
import net.modernchat.ChatHistoryManager;
import net.modernchat.ChatSuggestionController;
import net.modernchat.ModernChatHooks;
import net.modernchat.ReflectUtil;

/**
 * Integrates 1.13+-style live command suggestions, inline grey ghost preview,
 * and non-destructive sent-history browsing into 1.12.2's {@link GuiChat}.
 */
@Mixin(GuiChat.class)
public abstract class MixinGuiChat extends GuiScreen {

    @Unique
    private ChatSuggestionController modernchatController;

    @Unique
    private ChatHistoryManager.Session modernchatHistory;

    @Inject(method = {
            "b()V",
            "func_73866_w_()V",
            "initGui()V"
    }, at = @At("TAIL"), remap = false)
    private void onInitGui(CallbackInfo ci) {
        GuiChat self = (GuiChat) (Object) this;
        if (this.mc != null && this.mc.ingameGUI != null) {
            ChatHistoryManager.syncIntoVanilla(this.mc.ingameGUI.getChatGUI());
        }
        GuiTextField field = ReflectUtil.getInputField(self);
        TabCompleter completer = ReflectUtil.getTabCompleter(self);
        String initialText = field != null ? field.getText() : "";

        this.modernchatHistory = new ChatHistoryManager.Session(ChatHistoryManager.getHistory(), initialText);
        this.modernchatController = new ChatSuggestionController(self, field, completer);
        ModernChatHooks.setActiveController(this.modernchatController);

        // If chat was opened with "/" (the command key), immediately request command completions
        if (initialText.startsWith("/")) {
            this.modernchatController.onInputChanged(false);
        }
    }

    @Inject(method = {
            "m()V",
            "func_146281_b()V",
            "onGuiClosed()V"
    }, at = @At("HEAD"), remap = false)
    private void onGuiClosedHead(CallbackInfo ci) {
        if (this.modernchatController != null) {
            ModernChatHooks.clearActiveController(this.modernchatController);
            this.modernchatController.clearAll();
            this.modernchatController = null;
        }
        this.modernchatHistory = null;
    }

    @Inject(method = {
            "e()V",
            "func_73876_c()V",
            "updateScreen()V"
    }, at = @At("TAIL"), remap = false)
    private void onUpdateScreen(CallbackInfo ci) {
        if (this.modernchatController != null) {
            this.modernchatController.tick();
        }
    }

    @Inject(method = {
            "a(CI)V",
            "func_73869_a(CI)V",
            "keyTyped(CI)V"
    }, at = @At("HEAD"), cancellable = true, remap = false)
    private void onKeyTypedHead(char typedChar, int keyCode, CallbackInfo ci) {
        if (this.modernchatController == null) {
            return;
        }

        // Escape: close suggestion popup first without closing chat or losing typed text
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (this.modernchatController.isPopupVisible()) {
                this.modernchatController.dismiss();
                ci.cancel();
            }
            return;
        }

        // Tab: accept / cycle suggestions cleanly without spamming chat
        if (keyCode == Keyboard.KEY_TAB) {
            this.modernchatController.onTabPressed(isShiftKeyDown());
            ci.cancel();
            return;
        }

        // Up / Down: navigate suggestions if popup is open; otherwise browse history non-destructively
        if (keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_DOWN) {
            int delta = keyCode == Keyboard.KEY_UP ? -1 : 1;
            if (this.modernchatController.isPopupVisible()) {
                this.modernchatController.cycleSelection(delta);
                ci.cancel();
                return;
            }
            if (this.modernchatHistory != null) {
                GuiTextField field = ReflectUtil.getInputField((GuiChat) (Object) this);
                if (field != null) {
                    String replacement = this.modernchatHistory.move(delta, field.getText());
                    if (replacement != null) {
                        field.setText(replacement);
                        field.setCursorPositionEnd();
                        this.modernchatController.onInputChanged(true);
                    }
                    ci.cancel();
                }
            }
            return;
        }

        // Enter: dismiss popup and let vanilla send the message
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            this.modernchatController.clearAll();
        }
    }

    @Inject(method = {
            "a(CI)V",
            "func_73869_a(CI)V",
            "keyTyped(CI)V"
    }, at = @At("TAIL"), remap = false)
    private void onKeyTypedTail(char typedChar, int keyCode, CallbackInfo ci) {
        if (this.modernchatController == null) {
            return;
        }
        if (keyCode == Keyboard.KEY_ESCAPE || keyCode == Keyboard.KEY_TAB
                || keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_DOWN
                || keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER
                || keyCode == Keyboard.KEY_PRIOR || keyCode == Keyboard.KEY_NEXT) {
            return;
        }
        this.modernchatController.onInputChanged(false);
    }

    @Inject(method = {
            "k()V",
            "func_146274_d()V",
            "handleMouseInput()V"
    }, at = @At("HEAD"), cancellable = true, remap = false)
    private void onHandleMouseInputHead(CallbackInfo ci) {
        if (this.modernchatController == null || !this.modernchatController.isPopupVisible() || this.mc == null) {
            return;
        }
        int mouseX = Mouse.getEventX() * this.width / this.mc.displayWidth;
        int mouseY = this.height - Mouse.getEventY() * this.height / this.mc.displayHeight - 1;
        if (this.modernchatController.isMouseOverPopup(mouseX, mouseY)) {
            int wheel = Mouse.getEventDWheel();
            if (wheel != 0 && this.modernchatController.handleMouseScroll(mouseX, mouseY, wheel)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = {
            "a(III)V",
            "func_73864_a(III)V",
            "mouseClicked(III)V"
    }, at = @At("HEAD"), cancellable = true, remap = false)
    private void onMouseClickedHead(int mouseX, int mouseY, int mouseButton, CallbackInfo ci) {
        if (this.modernchatController != null
                && this.modernchatController.handleMouseClick(mouseX, mouseY, mouseButton)) {
            ci.cancel();
        }
    }

    @Inject(method = {
            "a(IIF)V",
            "func_73863_a(IIF)V",
            "drawScreen(IIF)V"
    }, at = @At("TAIL"), remap = false)
    private void onDrawScreenTail(int mouseX, int mouseY, float partialTicks, CallbackInfo ci) {
        if (this.modernchatController != null) {
            this.modernchatController.render(this.fontRenderer, this.width, this.height, mouseX, mouseY);
        }
    }
}
