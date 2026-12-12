package com.example.bamboofarm;

import java.lang.reflect.Field;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

/** หลอด % ความคืบหน้าการปลูก วาดอยู่ใต้แผงควบคุม (BambooUi) */
public final class BambooProgress {
    private BambooProgress() {}

    // ต้องตรงกับแผง BambooUi: เริ่มที่ (6,6) กว้าง 150 สูง 64
    private static final int X = 6;
    private static final int W = 150;
    private static final int H = 14;
    private static final int GAP = 4;
    private static final int PANEL_BOTTOM = 6 + (5 + 12 + 12 * 2 + 4 + 14 + 5);

    private static final int COLOR_BG = 0x80000000;
    private static final int COLOR_BORDER = 0xA1FFFFFF;
    private static final int COLOR_FILL = 0xFF2F9E2E;   // เขียวเดียวกับปุ่ม "เปิด"
    private static final int COLOR_TEXT = 0xFFFFFFFF;

    private static Field visibleField;
    private static boolean reflectTried;

    public static void init() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "progress"),
                BambooProgress::render);
    }

    private static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        if (!panelVisible()) return;

        Font font = Minecraft.getInstance().font;
        float p = displayProgress();
        int y = PANEL_BOTTOM + GAP;

        graphics.fill(X, y, X + W, y + H, COLOR_BG);
        graphics.outline(X, y, W, H, COLOR_BORDER);

        int innerW = W - 4;
        int fillW = Math.round(innerW * p);
        if (fillW > 0) {
            graphics.fill(X + 2, y + 2, X + 2 + fillW, y + H - 2, COLOR_FILL);
        }

        String label = Math.round(p * 100f) + "%";
        graphics.text(font, label, X + (W - font.width(label)) / 2, y + (H - 9) / 2 + 1, COLOR_TEXT, true);
    }

    /** ค่าที่แสดง: กำลังปลูก = ค่าจริง / ปลูกครบแล้ว = 100% / มาร์คพื้นที่ใหม่ = 0% */
    private static float displayProgress() {
        if (BambooPlanter.active) return BambooPlanter.progress;
        BlockPos a = SurveyWand.a;
        BlockPos b = SurveyWand.b;
        if (a == null || b == null) return BambooPlanter.progress;
        boolean sameArea = a.equals(BambooPlanter.areaA) && b.equals(BambooPlanter.areaB);
        return sameArea ? BambooPlanter.progress : 0f;
    }

    /** ซ่อนหลอดตามแผง: อ่านตัวแปร visible ของ BambooUi (ถ้าอ่านไม่ได้ให้แสดงไว้) */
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
