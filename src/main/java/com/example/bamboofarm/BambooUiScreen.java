package com.example.bamboofarm;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/** แผงควบคุมมุมซ้ายบน: [มาร์ค 1] [มาร์ค 2] และปุ่ม เปิด(เขียว)/ปิด(แดง) */
public class BambooUiScreen extends Screen {
    private static final int PX = 8;       // ตำแหน่งกรอบ (มุมซ้ายบน)
    private static final int PY = 8;
    private static final int PW = 176;     // ขนาดกรอบ
    private static final int PH = 104;
    private static final int PAD = 8;
    private static final int GAP = 8;
    private static final int BTN_H = 20;

    private int toggleX;
    private int toggleY;
    private int toggleW;

    public BambooUiScreen() {
        super(Component.literal("Bamboo Farm"));
    }

    @Override
    protected void init() {
        int innerW = PW - PAD * 2;
        int half = (innerW - GAP) / 2;
        int rowY = PY + 22;

        this.addRenderableWidget(Button.builder(Component.literal("มาร์ค 1"), b -> BambooUi.markA())
                .bounds(PX + PAD, rowY, half, BTN_H).build());
        this.addRenderableWidget(Button.builder(Component.literal("มาร์ค 2"), b -> BambooUi.markB())
                .bounds(PX + PAD + half + GAP, rowY, half, BTN_H).build());

        toggleX = PX + PAD;
        toggleY = rowY + BTN_H + 6;
        toggleW = innerW;
        // ปุ่มเปิด/ปิด: ตัวปุ่มรับคลิก ส่วนสีและข้อความวาดทับใน extractRenderState
        this.addRenderableWidget(Button.builder(Component.empty(), b -> BambooUi.toggle())
                .bounds(toggleX, toggleY, toggleW, BTN_H).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);

        // กรอบสี่เหลี่ยม + หัวข้อ
        graphics.outline(PX, PY, PW, PH, 0xFFFFFFFF);
        graphics.text(this.font, "Bamboo Farm", PX + PAD, PY + 7, 0xFFFFFFFF, true);

        // ปุ่มเปิด/ปิด: เปิด = เขียว, ปิด = แดง
        boolean on = BambooPlanter.active;
        boolean hover = mouseX >= toggleX && mouseX < toggleX + toggleW
                && mouseY >= toggleY && mouseY < toggleY + BTN_H;
        int color = on ? (hover ? 0xFF3DBE3D : 0xFF2E9E2E)
                       : (hover ? 0xFFE04040 : 0xFFC02828);
        graphics.fill(toggleX, toggleY, toggleX + toggleW, toggleY + BTN_H, color);
        graphics.outline(toggleX, toggleY, toggleW, BTN_H, 0xFF000000);
        String label = on ? "เปิด" : "ปิด";
        graphics.text(this.font, label,
                toggleX + (toggleW - this.font.width(label)) / 2,
                toggleY + (BTN_H - this.font.lineHeight) / 2 + 1,
                0xFFFFFFFF, true);

        // แสดงจุดที่มาร์คไว้
        int infoY = toggleY + BTN_H + 8;
        graphics.text(this.font, "มาร์ค 1: " + fmt(SurveyWand.a), PX + PAD, infoY, 0xFFAAAAAA, false);
        graphics.text(this.font, "มาร์ค 2: " + fmt(SurveyWand.b), PX + PAD, infoY + this.font.lineHeight + 2, 0xFFAAAAAA, false);
    }

    private static String fmt(BlockPos p) {
        return p == null ? "-" : p.getX() + " " + p.getY() + " " + p.getZ();
    }
}
