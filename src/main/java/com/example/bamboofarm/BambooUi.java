package com.example.bamboofarm;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

/** ปุ่มลัด M เปิด/ปิดแผงควบคุม + การทำงานของปุ่มในแผง */
public final class BambooUi {
    private BambooUi() {}

    private static KeyMapping openKey;

    public static void init() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "main"));

        openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.bamboofarm.open_ui",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_M,
                category));

        // กด M ในเกม -> เปิดแผง
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) {
                    client.gui.setScreen(new BambooUiScreen());
                }
            }
        });

        // กด M ตอนแผงเปิดอยู่ -> ปิดแผง
        ScreenEvents.BEFORE_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof BambooUiScreen)) return;
            ScreenKeyboardEvents.beforeKeyPress(screen).register((s, keyEvent) -> {
                if (openKey.matches(keyEvent)) {
                    client.gui.setScreen(null);
                }
            });
        });
    }

    private static LocalPlayer player() {
        return Minecraft.getInstance().player;
    }

    private static BlockPos here(LocalPlayer p) {
        return BlockPos.containing(p.getX(), p.getY(), p.getZ());
    }

    /** ปุ่ม "มาร์ค 1" = /set a */
    public static void markA() {
        LocalPlayer p = player();
        if (p != null) SurveyWand.setCorner(p, true, here(p));
    }

    /** ปุ่ม "มาร์ค 2" = /set b */
    public static void markB() {
        LocalPlayer p = player();
        if (p != null) SurveyWand.setCorner(p, false, here(p));
    }

    /** ปุ่ม เปิด/ปิด = /plant start หรือ /plant stop */
    public static void toggle() {
        LocalPlayer p = player();
        if (p != null) SurveyWand.setActive(p, !BambooPlanter.active);
    }
}
