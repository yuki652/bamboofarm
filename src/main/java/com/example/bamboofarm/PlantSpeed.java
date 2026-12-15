package com.example.bamboofarm;

import java.lang.reflect.Field;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * ระดับความเร็วการวิ่งปลูก 1-5 ปรับด้วยลูกศร ↑ (เร็วขึ้น) / ↓ (ช้าลง)
 *
 * ความเร็วที่ตัวละครวิ่งได้ถูกเกมจำกัดไว้ ระดับนี้จึงปรับ "ความไวของการปลูก":
 * หัวหมุนไวขึ้น, ปลูกตั้งแต่ช่องยังอยู่ไกลขึ้น (ไม่ต้องรอเข้าใกล้), วางถี่ขึ้น,
 * และระดับ 4-5 วางตรงๆ เลยโดยไม่รอ crosshair ชี้ช่อง
 */
public final class PlantSpeed {
    private PlantSpeed() {}

    public static final int MIN_LEVEL = 1;
    public static final int MAX_LEVEL = 5;
    public static int level = 3;

    //                                  ระดับ:  1      2      3      4      5
    private static final String[] LABEL = {"ช้า", "ปกติ", "เร็ว", "เร็วมาก", "สุด"};
    private static final float[] TURN = {0.7f, 1.0f, 1.6f, 2.4f, 3.2f};           // ตัวคูณความไวการหมุนหัว
    private static final double[] PLACE_DIST = {1.15, 1.3, 1.8, 2.4, 3.0};         // วางเมื่อช่องอยู่ใกล้เท่านี้ (แนวราบ)
    private static final float[] ALIGN_TOL = {10f, 10f, 14f, 20f, 28f};            // เล็งคลาดได้กี่องศา
    private static final int[] MISS_TICKS = {6, 5, 3, 2, 1};                       // crosshair ชี้พลาดกี่ tick ถึงวางตรงๆ
    private static final int[] DIRECT_DELAY = {4, 3, 2, 1, 1};                     // หน่วงระหว่างวางตรงๆ (tick)

    public static float turnMul() { return TURN[level - 1]; }
    public static double placeDist() { return PLACE_DIST[level - 1]; }
    public static float alignTol() { return ALIGN_TOL[level - 1]; }
    public static int missTicks() { return MISS_TICKS[level - 1]; }
    public static int directDelay() { return DIRECT_DELAY[level - 1]; }
    /** ระดับ 4-5: วางตรงๆ เลย ไม่รอ crosshair */
    public static boolean preferDirect() { return level >= 4; }

    // ---- HUD: แถบใต้แถบ Auto Stock ----
    private static final int X = 6;
    private static final int W = 150;
    private static final int H = 14;
    private static final int PANEL_BOTTOM = 6 + (5 + 12 + 12 * 2 + 4 + 14 + 5);
    private static final int BAR_Y = PANEL_BOTTOM + 4 + 14 + 4 + 14 + 4; // ใต้หลอด % และแถบ Auto Stock

    private static Field visibleField;
    private static boolean reflectTried;

    public static void init() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "speed"));
        KeyMapping up = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.bamboofarm.speed_up", InputConstants.Type.KEYBOARD, InputConstants.KEY_UP, category));
        KeyMapping down = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.bamboofarm.speed_down", InputConstants.Type.KEYBOARD, InputConstants.KEY_DOWN, category));

        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            boolean changed = false;
            while (up.consumeClick()) {
                if (level < MAX_LEVEL) { level++; changed = true; }
            }
            while (down.consumeClick()) {
                if (level > MIN_LEVEL) { level--; changed = true; }
            }
            if (changed && mc.player != null) {
                SurveyWand.msg(mc.player, "ความเร็วปลูก: ระดับ " + level + "/" + MAX_LEVEL + " (" + LABEL[level - 1] + ")");
            }
        });

        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "speed"),
                PlantSpeed::render);
    }

    private static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        if (!panelVisible()) return;

        Font font = Minecraft.getInstance().font;
        graphics.fill(X, BAR_Y, X + W, BAR_Y + H, 0x80000000);
        graphics.outline(X, BAR_Y, W, H, 0xA1FFFFFF);

        int innerW = W - 4;
        int fillW = Math.round(innerW * (level / (float) MAX_LEVEL));
        graphics.fill(X + 2, BAR_Y + 2, X + 2 + fillW, BAR_Y + H - 2, 0xFF2F6FDE);

        String label = "ความเร็ว [↑/↓]: " + level + "/" + MAX_LEVEL + " " + LABEL[level - 1];
        graphics.text(font, label, X + (W - font.width(label)) / 2, BAR_Y + (H - 9) / 2 + 1, 0xFFFFFFFF, true);
    }

    /** ซ่อนแถบตามแผง: อ่านตัวแปร visible ของ BambooUi (ถ้าอ่านไม่ได้ให้แสดงไว้) */
    private static boolean panelVisible() {
        try {
            if (visibleField == null && !reflectTried) {
                reflectTried = true;
                Field f = BambooUi.class.getDeclaredField("visible");
                f.setAccessible(true);
                visibleField = f;
            }
            return visibleField == null || visibleField.getBoolean(null);
        } catch (Exception e) {
            return true;
        }
    }
}
