package com.crystalgraphics.mc.modern.platform.service;

import com.crystalgraphics.platform.service.CgI18n;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;

/**
 * A key's text in the player's language, from the table Minecraft's client fills, which answers a missing key with
 * itself. Never its {@code I18n}, which formats: a text holding {@code %s} would read "Format error: ...".
 */
public final class HostI18nModern implements CgI18n.Host {

    @Override
    public String translate(String key) {
        //? if >=1.16 {
        String text = Language.getInstance().getOrDefault(key);
        //?} else {
        /*String text = Language.getInstance().getElement(key);
        *///?}
        return text.equals(key) ? null : text;
    }

    @Override
    public String language() {
        // The option, not the manager's selection: its getter is obfuscated on 1.13.2 and changes type twice after.
        return Minecraft.getInstance().options.languageCode;
    }
}
