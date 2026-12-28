package net.modernchat;

import java.io.File;

import com.mumfrey.liteloader.LiteMod;

import net.minecraft.client.Minecraft;

public class LiteModModernChat implements LiteMod {
    @Override
    public String getName() {
        return "Modern Chat";
    }

    @Override
    public String getVersion() {
        return "0.1.0";
    }

    @Override
    public void init(File configPath) {
        Minecraft mc = Minecraft.getMinecraft();
        File mcDir = (mc != null && mc.mcDataDir != null) ? mc.mcDataDir : configPath.getParentFile();
        if (mcDir != null) {
            ChatHistoryManager.init(mcDir);
        }
    }

    @Override
    public void upgradeSettings(String version, File configPath, File oldConfigPath) {
    }
}
