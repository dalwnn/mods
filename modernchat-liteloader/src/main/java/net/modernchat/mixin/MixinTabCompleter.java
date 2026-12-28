package net.modernchat.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.util.TabCompleter;
import net.modernchat.ModernChatHooks;

/**
 * Routes incoming tab-completion lists for {@code GuiChat} into {@code ChatSuggestionController}.
 *
 * Uses {@code priority = 100} (applied BEFORE default priority-1000 mixins) so that other mods'
 * {@code @ModifyVariable} injectors at {@code @At("HEAD")} (such as clientcommands-liteloader's
 * {@code MixinTabCompleter}) are prepended ahead of us and run FIRST, merging their client-side
 * completions into {@code newCompl} before we intercept and cancel vanilla's destructive behavior.
 */
@Mixin(value = TabCompleter.class, priority = 100)
public abstract class MixinTabCompleter {

    @Inject(method = {
            "a([Ljava/lang/String;)V",
            "func_186840_a([Ljava/lang/String;)V",
            "setCompletions([Ljava/lang/String;)V"
    }, at = @At("HEAD"), cancellable = true, remap = false)
    private void onSetCompletions(String[] newCompl, CallbackInfo ci) {
        if (ModernChatHooks.handleTabCompletions((TabCompleter) (Object) this, newCompl)) {
            ci.cancel();
        }
    }
}
