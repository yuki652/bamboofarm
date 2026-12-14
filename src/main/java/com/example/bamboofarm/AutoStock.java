package com.example.bamboofarm;

import java.lang.reflect.Field;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Auto stock: ไผ่หมดตอนปลูก -> เติมไผ่จาก barrel ที่ home "stock" แล้วกลับมาปลูกต่อ วนไปจนปลูกเสร็จ
 *
 *   /home stock -> รอ 3 วิ -> เปิด barrel -> shift+คลิกขวาไผ่ 1 ครั้ง -> กด E (ปิด) -> /back -> /plant start
 *
 * เปิด/ปิดด้วยคำสั่ง /auto stock (หรือ /auto stock on | off) หรือกดปุ่ม N
 * มีแถบสถานะ (เขียว=เปิด / แดง=ปิด) ใต้หลอด % ใน HUD
 */
public final class AutoStock {
    private AutoStock() {}

    public static boolean enabled;

    private enum Stage { IDLE, HOME_WAIT, FIND, OPEN_WAIT, TAKE_WAIT, CLOSE_WAIT, SEND_BACK, BACK_WAIT, WAIT_RETURN, SETTLE }

    // ---- จังหวะเวลา (tick: 20 tick = 1 วินาที) ----
    private static final int HOME_WAIT_TICKS = 60;   // รอ 3 วิหลัง /home stock
    private static final int FIND_TIMEOUT = 40;      // รอให้เจอ barrel (เผื่อชังก์ยังโหลด)
    private static final int OPEN_TIMEOUT = 30;      // รอให้หน้าต่าง barrel เปิด
    private static final int MAX_OPEN_TRIES = 3;
    private static final int TAKE_DELAY = 8;         // หน่วงก่อนคลิกไผ่ (เหมือนคนมองหา)
    private static final int CLOSE_DELAY = 8;        // หน่วงก่อนกด E
    private static final int BACK_DELAY = 4;         // หน่วงระหว่างกด E กับ /back
    private static final int BACK_WAIT_TICKS = 60;   // รอให้ /back วาร์ปเสร็จก่อน /plant start
    private static final int MAX_STALLED_ROUNDS = 3; // วนเติมแล้วไม่คืบหน้ากี่รอบถึงหยุด
    private static final int RETURN_WAIT_TICKS = 200; // รอให้ /back พากลับถึงที่เดิมได้นานสุด (10 วิ)
    private static final double RETURN_RADIUS = 8.0; // ถือว่ากลับถึงแล้วเมื่ออยู่ห่างจุดเดิมไม่เกินนี้
    private static final int SETTLE_TICKS = 20;      // รอให้ชังก์โหลดหลังกลับถึง ก่อนเริ่มปลูก
    private static final double BARREL_REACH = 4.6;

    private static Stage stage = Stage.IDLE;
    private static int timer;
    private static int tries;
    private static BlockPos barrel;
    private static float progressAtBegin = -1f;
    private static int stalledRounds;
    private static KeyMapping toggleKey;
    private static Vec3 returnPos;       // ตำแหน่งที่ยืนอยู่ก่อนไป /home stock (/back ต้องพากลับมาตรงนี้)
    private static BlockPos savedA;      // สำรองมาร์คไว้ เผื่อถูกล้าง
    private static BlockPos savedB;

    // ---- HUD: แถบใต้หลอด % (ตำแหน่งคำนวณจากแผง BambooUi + BambooProgress) ----
    private static final int X = 6;
    private static final int W = 150;
    private static final int H = 14;
    private static final int PANEL_BOTTOM = 6 + (5 + 12 + 12 * 2 + 4 + 14 + 5);
    private static final int BAR_Y = PANEL_BOTTOM + 4 + 14 + 4;
    private static final int COLOR_ON = 0xFF2F9E2E;
    private static final int COLOR_OFF = 0xFFC02828;
    private static final int COLOR_TEXT = 0xFFFFFFFF;

    private static Field visibleField;
    private static boolean reflectTried;

    public static void init() {
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess) -> registerCommand(dispatcher));

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "autostock"));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.bamboofarm.auto_stock", InputConstants.Type.KEYBOARD, InputConstants.KEY_N, category));

        ClientTickEvents.START_CLIENT_TICK.register(AutoStock::tick);

        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(BambooFarmClient.MOD_ID, "autostock"),
                AutoStock::render);
    }

    // ------------------------------------------------------------------ คำสั่ง

    private static void registerCommand(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("auto")
                .then(ClientCommands.literal("stock")
                        .executes(ctx -> {
                            setEnabled(!enabled);
                            ctx.getSource().sendFeedback(Component.literal(statusMessage()));
                            return 1;
                        })
                        .then(ClientCommands.literal("on").executes(ctx -> {
                            setEnabled(true);
                            ctx.getSource().sendFeedback(Component.literal(statusMessage()));
                            return 1;
                        }))
                        .then(ClientCommands.literal("off").executes(ctx -> {
                            setEnabled(false);
                            ctx.getSource().sendFeedback(Component.literal(statusMessage()));
                            return 1;
                        }))));
    }

    private static String statusMessage() {
        return "Auto stock: " + (enabled ? "เปิด" : "ปิด");
    }

    private static void setEnabled(boolean on) {
        enabled = on;
        if (!on) {
            stage = Stage.IDLE; // ปิดระหว่างทำงาน -> ยกเลิกขั้นตอนที่ค้างอยู่
            stalledRounds = 0;
            progressAtBegin = -1f;
        }
    }

    // ------------------------------------------------------------- เริ่มขั้นตอน

    /** เรียกจาก BambooPlanter ตอนไผ่หมด (planter หยุดแล้ว แต่ยังเก็บมาร์คไว้) */
    public static void begin(LocalPlayer p) {
        // กันวนเติมซ้ำๆ โดยไม่คืบหน้า (เช่น barrel ว่าง หรือไผ่เข้าช่อง hotbar ไม่ได้)
        if (progressAtBegin >= 0f && BambooPlanter.progress <= progressAtBegin + 0.001f) {
            stalledRounds++;
        } else {
            stalledRounds = 0;
        }
        progressAtBegin = BambooPlanter.progress;
        returnPos = p.position();
        savedA = SurveyWand.a;
        savedB = SurveyWand.b;
        if (stalledRounds >= MAX_STALLED_ROUNDS) {
            fail(p, "เติมไผ่หลายรอบแล้วไม่คืบหน้า หยุด auto stock");
            return;
        }

        SurveyWand.msg(p, "Auto stock: ไผ่หมด ไป /home stock");
        p.connection.sendCommand("home stock");
        stage = Stage.HOME_WAIT;
        timer = HOME_WAIT_TICKS;
    }

    private static void fail(LocalPlayer p, String reason) {
        restoreMarks();
        stage = Stage.IDLE;
        enabled = false;
        stalledRounds = 0;
        progressAtBegin = -1f;
        if (p != null) SurveyWand.msg(p, "Auto stock: " + reason);
    }

    // --------------------------------------------------------------------- tick

    private static void tick(Minecraft mc) {
        while (toggleKey.consumeClick()) {
            setEnabled(!enabled);
            if (mc.player != null) SurveyWand.msg(mc.player, statusMessage());
        }
        if (stage == Stage.IDLE) return;

        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null || mc.gameMode == null) {
            stage = Stage.IDLE;
            return;
        }
        // ปิด auto stock หรือผู้เล่นสั่งปลูกเอง -> ยกเลิกขั้นตอน
        if (!enabled || BambooPlanter.active) {
            stage = Stage.IDLE;
            return;
        }

        switch (stage) {
            case HOME_WAIT -> {
                if (--timer <= 0) {
                    stage = Stage.FIND;
                    timer = FIND_TIMEOUT;
                }
            }
            case FIND -> {
                barrel = findBarrel(level, p);
                if (barrel != null) {
                    tries = 1;
                    openBarrel(mc, p);
                    stage = Stage.OPEN_WAIT;
                    timer = OPEN_TIMEOUT;
                } else if (--timer <= 0) {
                    fail(p, "ไม่เจอ barrel ใกล้ตัวที่ home stock");
                }
            }
            case OPEN_WAIT -> {
                if (p.containerMenu != p.inventoryMenu) {
                    stage = Stage.TAKE_WAIT;
                    timer = TAKE_DELAY;
                } else if (--timer <= 0) {
                    if (++tries > MAX_OPEN_TRIES) {
                        fail(p, "เปิด barrel ไม่ได้");
                    } else {
                        openBarrel(mc, p);
                        timer = OPEN_TIMEOUT;
                    }
                }
            }
            case TAKE_WAIT -> {
                if (--timer > 0) return;
                if (p.containerMenu == p.inventoryMenu) {
                    fail(p, "หน้าต่าง barrel ปิดไปก่อน");
                } else if (takeBamboo(mc, p)) {
                    stage = Stage.CLOSE_WAIT;
                    timer = CLOSE_DELAY;
                } else {
                    p.closeContainer();
                    fail(p, "ใน barrel ไม่มีไผ่แล้ว");
                }
            }
            case CLOSE_WAIT -> {
                if (--timer > 0) return;
                p.closeContainer(); // = กด E
                stage = Stage.SEND_BACK;
                timer = BACK_DELAY;
            }
            case SEND_BACK -> {
                if (--timer > 0) return;
                p.connection.sendCommand("back");
                stage = Stage.BACK_WAIT;
                timer = BACK_WAIT_TICKS;
            }
            case BACK_WAIT -> {
                if (--timer > 0) return;
                stage = Stage.WAIT_RETURN; // ยังไม่ปลูกจนกว่าจะกลับถึงที่เดิมจริงๆ
                timer = RETURN_WAIT_TICKS;
            }
            case WAIT_RETURN -> {
                if (returnPos == null || p.position().distanceTo(returnPos) <= RETURN_RADIUS) {
                    stage = Stage.SETTLE;
                    timer = SETTLE_TICKS;
                } else if (--timer <= 0) {
                    fail(p, "/back ยังพากลับพื้นที่ปลูกไม่ได้ (มาร์คยังอยู่ ลอง /back แล้วกด C หรือ /plant start เอง)");
                }
            }
            case SETTLE -> {
                if (--timer > 0) return;
                stage = Stage.IDLE;
                restoreMarks();
                SurveyWand.setActive(p, true); // = /plant start
            }
            default -> stage = Stage.IDLE;
        }
    }

    // ------------------------------------------------------------ การกระทำย่อย

    /** ถ้ามาร์คถูกล้างระหว่างทาง ให้ใส่คืนจากที่สำรองไว้ */
    private static void restoreMarks() {
        if (SurveyWand.a == null && savedA != null) SurveyWand.a = savedA;
        if (SurveyWand.b == null && savedB != null) SurveyWand.b = savedB;
    }

    private static BlockPos findBarrel(ClientLevel level, LocalPlayer p) {
        Vec3 eye = p.getEyePosition();
        BlockPos origin = p.blockPosition();
        BlockPos best = null;
        double bestD = BARREL_REACH * BARREL_REACH;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -5; dx <= 5; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -5; dz <= 5; dz++) {
                    m.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (!level.getBlockState(m).is(Blocks.BARREL)) continue;
                    double d = eye.distanceToSqr(m.getX() + 0.5, m.getY() + 0.5, m.getZ() + 0.5);
                    if (d <= bestD) {
                        bestD = d;
                        best = m.immutable();
                    }
                }
            }
        }
        return best;
    }

    /** มองไปที่ barrel แล้วคลิกขวาเปิด */
    private static void openBarrel(Minecraft mc, LocalPlayer p) {
        Vec3 eye = p.getEyePosition();
        Vec3 center = new Vec3(barrel.getX() + 0.5, barrel.getY() + 0.5, barrel.getZ() + 0.5);
        Direction face = Direction.getApproximateNearest(
                eye.x - center.x, eye.y - center.y, eye.z - center.z);
        Vec3 hit = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);

        double dx = hit.x - eye.x;
        double dy = hit.y - eye.y;
        double dz = hit.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        p.setYRot((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
        p.setXRot((float) (-Math.toDegrees(Math.atan2(dy, horiz))));

        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, barrel, false));
    }

    /** shift+คลิกขวาที่กองไผ่ช่องแรกใน barrel 1 ครั้ง (ย้ายเข้ากระเป๋า) */
    private static boolean takeBamboo(Minecraft mc, LocalPlayer p) {
        AbstractContainerMenu menu = p.containerMenu;
        int containerSlots = menu.slots.size() - 36; // ที่เหลือคือกระเป๋าผู้เล่น 36 ช่อง
        for (int i = 0; i < containerSlots; i++) {
            if (menu.slots.get(i).getItem().is(Items.BAMBOO)) {
                mc.gameMode.handleContainerInput(menu.containerId, i, 1, ContainerInput.QUICK_MOVE, p);
                return true;
            }
        }
        return false;
    }

    // --------------------------------------------------------------------- HUD

    private static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        if (!panelVisible()) return;

        Font font = Minecraft.getInstance().font;
        graphics.fill(X, BAR_Y, X + W, BAR_Y + H, enabled ? COLOR_ON : COLOR_OFF);
        graphics.outline(X, BAR_Y, W, H, 0xFF000000);

        String key = toggleKey.getTranslatedKeyMessage().getString().toUpperCase();
        String state = stage != Stage.IDLE ? "กำลังเติมไผ่" : (enabled ? "เปิด" : "ปิด");
        String label = "[" + key + "] Auto Stock: " + state;
        graphics.text(font, label, X + (W - font.width(label)) / 2, BAR_Y + (H - 9) / 2 + 1, COLOR_TEXT, true);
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
