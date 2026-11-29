package com.crystalgraphics.mc.v1710.platform.service;

import com.crystalgraphics.platform.service.CgI18n;
import net.minecraft.client.Minecraft;
import net.minecraft.util.StatCollector;

/**
 * A key's text in the player's language, from the table Minecraft's client fills, which answers a missing key with
 * itself. Never its {@code I18n}, which formats: a text holding {@code %s} would read "Format error: ...".
 */
public final class HostI18n1710 implements CgI18n.Host {

    @Override
    public String translate(String key) {
        String text = StatCollector.translateToLocal(key);
        return text.equals(key) ? null : text;
    }

    @Override
    public String language() {
        return Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage().getLanguageCode();
    }
}
