package com.crystalgraphics.mc.legacy.platform.service;

import com.crystalgraphics.platform.service.CgI18n;
import net.minecraft.client.Minecraft;
//? if >=1.9 {
import net.minecraft.util.text.translation.I18n;
//?} else {
/*import net.minecraft.util.StatCollector;
*///?}

/**
 * A key's text in the player's language, from the table Minecraft's client fills, which answers a missing key with
 * itself. Never the client's {@code I18n}, which formats: a text holding {@code %s} would read "Format error: ...".
 */
public final class HostI18nLegacy implements CgI18n.Host {

    @Override
    public String translate(String key) {
        //? if >=1.9 {
        String text = I18n.translateToLocal(key);
        //?} else {
        /*String text = StatCollector.translateToLocal(key);
        *///?}
        return text.equals(key) ? null : text;
    }

    @Override
    public String language() {
        return Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage().getLanguageCode();
    }
}
