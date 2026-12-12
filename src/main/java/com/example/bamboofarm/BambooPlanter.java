package com.example.bamboofarm;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * วิ่งแล้วปลูกต่อเนื่อง ไม่หยุดหันหลัง
 *
 * หลักการ: เล็งไปที่ "ช่องถัดไปที่ยังไม่ได้ปลูก" ซึ่งอยู่ข้างหน้าเสมอ (มองต่ำลงเล็กน้อยเหมือนคนวิ่งปลูก)
 * วิ่ง (sprint) เข้าหาช่องนั้นจนถึงระยะที่วางได้ แล้วกดปุ่มใช้ไอเทมของเกมเอง
 * กดเฉพาะตอนที่ crosshair ของเกมชี้ถูกช่องจริง (กันไม่ให้ไปคลิกโดนต้นที่ปลูกแล้ว)
 * หัวหมุนแบบค่อยเป็นค่อยไป ไม่หมุนสะบัดไปมองช่องข้างหลังอีกต่อไป
 *
 * โหมด warp (ค่าเริ่มต้น): วาร์ปไปยืนใกล้ช่องแล้ววางไผ่ตรงๆ โดยไม่หันหัว/ไม่เดิน
 * (ตั้ง BambooPlanter.warp = false เพื่อกลับไปโหมดวิ่งปลูก)
 *
 * ทำงานต่อได้แม้ย่อหน้าต่าง/สลับไปโปรแกรมอื่น: ปิด pauseOnLostFocus ระหว่างปลูก
 * และถ้าหน้าต่างไม่ active (crosshair ไม่อัปเดต) จะวางตรงๆ แทนการกดปุ่ม
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;
    /** true = วาร์ปแล้ววางตรงๆ ไม่หันหัว, false = วิ่งปลูกเหมือนเดิม */
    public static boolean warp = true;

    // การหมุนหัวแบบนุ่ม: เร่งทีละนิด -> ชะลอตอนใกล้ถึง (ไม่หมุนเร็วคงที่แล้วหยุดกึก)
    private static final float YAW_GAIN = 0.28f;       // ยิ่งสูงยิ่งตามเป้าไวขึ้น
    private static final float YAW_MAX = 12.0f;        // องศา/tick สูงสุดซ้าย-ขวา
    private static final float YAW_ACCEL = 2.5f;       // เร่ง/ผ่อนความเร็วได้ไม่เกินนี้ต่อ tick
    private static final float PITCH_GAIN = 0.22f;
    private static final float PITCH_MAX = 6.0f;       // องศา/tick สูงสุดก้ม-เงย
    private static final float PITCH_ACCEL = 1.2f;
    // ต้องเข้าใกล้ช่องเป้าหมายมากๆ เพื่อให้ลำแสงเล็งตกแนวดิ่งชัน ไม่ไปเฉี่ยวต้นที่เพิ่งปลูก (สาเหตุที่ปลูกได้แค่ 1-2 ต้นแล้วติด)
    private static final double WALK_STOP_DIST = 0.9;  // เข้าใกล้ช่องเป้าหมายเท่านี้แล้วปล่อยปุ่มเดิน
    private static final double PLACE_MAX_DIST = 1.15; // ระยะแนวราบสูงสุดที่ยอมกดวาง
    private static final int MISS_TICKS_FALLBACK = 6;  // crosshair ชี้ไม่ตรงนานเท่านี้ -> วางตรงๆ แทน
    private static final int DIRECT_PLACE_DELAY = 4;   // หน่วงระหว่างวางตรงๆ (เท่าดีเลย์คลิกขวาของเกม)

    // ---- โหมด warp ----
    private static final double WARP_REACH = 4.0;      // วางได้ทุกช่องที่อยู่ในระยะนี้โดยไม่ต้องขยับ
    private static final double MAX_HOP = 8.0;         // วาร์ปไกลสุดต่อครั้ง (เซิร์ฟเวอร์ vanilla ไม่ยอมเกิน ~10 บล็อก/tick)
    private static final int WARP_SETTLE_TICKS = 2;    // รอให้เซิร์ฟเวอร์รับตำแหน่งใหม่ก่อนวาง
    private static final int WARP_PLACE_DELAY = 2;     // หน่วงระหว่างวางแต่ละต้นในโหมด warp
    private static final float ALIGN_TOL = 10.0f;     // เล็งคลาดได้กี่องศาก่อนกดวาง
    private static final int STUCK_TICKS = 40;         // ไม่ขยับกี่ tick ถือว่าติด
    private static final int TARGET_TIMEOUT = 160;     // ช่องเดียวใช้เวลาเกินนี้ให้ข้าม
    private static final int MAX_PASSES = 2;           // วนตรวจรอบสุดท้ายเพื่อซ่อมช่องที่พลาด

    private static final List<BlockPos> path = new ArrayList<>(); // ลำดับช่องแบบงูเลื้อย (y ไม่ใช้)
    private static int cursor;       // ช่องที่กำลังจะปลูก
    private static int pass;
    private static int stuck;
    private static int cursorTicks;
    private static int missTicks;
    private static int directCooldown;
    private static int warpWait;
    private static boolean savedPauseOnLostFocus;
    private static boolean pauseOverridden;
    private static float yawVel;     // ความเร็วหมุนปัจจุบัน (องศา/tick)
    private static float pitchVel;
    private static int lastCursor;
    private static Vec3 lastPos;

    public static int areaOf(BlockPos a, BlockPos b) {
        return (Math.abs(a.getX() - b.getX()) + 1) * (Math.abs(a.getZ() - b.getZ()) + 1);
    }

    public static void start(LocalPlayer p) {
        BlockPos a = SurveyWand.a, b = SurveyWand.b;
        int minX = Math.min(a.getX(), b.getX()), maxX = Math.max(a.getX(), b.getX());
        int minZ = Math.min(a.getZ(), b.getZ()), maxZ = Math.max(a.getZ(), b.getZ());

        boolean startMaxZ = p.getZ() > (minZ + maxZ + 1) / 2.0;
        boolean xPositive = !(p.getX() > (minX + maxX + 1) / 2.0);

        path.clear();
        for (int zi = 0; zi <= maxZ - minZ; zi++) {
            int z = startMaxZ ? maxZ - zi : minZ + zi;
            for (int xi = 0; xi <= maxX - minX; xi++) {
                int x = xPositive ? minX + xi : maxX - xi;
                path.add(new BlockPos(x, 0, z));
            }
            xPositive = !xPositive;
        }

        cursor = 0;
        pass = 0;
        lastCursor = -1;
        yawVel = 0;
        pitchVel = 0;
        directCooldown = 0;
        warpWait = 0;
        resetMotion();

        // กันเกมเปิดเมนูพัก (pause) อัตโนมัติเวลาหน้าต่างไม่ได้โฟกัส/ถูกย่อ
        Minecraft mc = Minecraft.getInstance();
        if (!pauseOverridden) {
            savedPauseOnLostFocus = mc.options.pauseOnLostFocus;
            pauseOverridden = true;
        }
        mc.options.pauseOnLostFocus = false;

        active = true;
        SurveyWand.msg(p, (warp ? "เริ่มวาร์ปปลูก " : "เริ่มวิ่งปลูก ") + path.size() + " ช่อง (/plant stop เพื่อหยุด) ถือไผ่ไว้ใน hotbar ย่อหน้าต่างได้");
    }

    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        releaseKeys(Minecraft.getInstance());
        restoreOptions(Minecraft.getInstance());
        if (announce && p != null) SurveyWand.msg(p, "ปลูกครบแล้ว");
    }

    private static void restoreOptions(Minecraft mc) {
        if (pauseOverridden) {
            mc.options.pauseOnLostFocus = savedPauseOnLostFocus;
            pauseOverridden = false;
        }
    }

    private static void releaseKeys(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyUse.setDown(false);
    }

    private static void resetMotion() {
        stuck = 0;
        lastPos = null;
    }

    public static void tick(Minecraft mc) {
        if (!active) return;

        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null || mc.gameMode == null
                || !level.dimension().equals(SurveyWand.dimension)) {
            active = false;
            releaseKeys(mc);
            restoreOptions(mc);
            return;
        }
        // เปิดเมนู/แชท/ช่องเก็บของอยู่ -> พัก (ไม่เกี่ยวกับหน้าต่างถูกย่อหรือไม่)
        if (mc.gui.screen() != null) {
            releaseKeys(mc);
            yawVel = 0;
            pitchVel = 0;
            return;
        }

        if (!selectBamboo(p)) {
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดปลูก");
            stop(p, false);
            return;
        }

        // ข้ามช่องที่ปลูกแล้ว/ปลูกไม่ได้ จนเจอช่องที่ต้องปลูกจริง
        BlockPos target = null;
        while (cursor < path.size()) {
            BlockPos cell = path.get(cursor);
            if (!level.hasChunkAt(cell)) {
                releaseKeys(mc); // ชังก์ยังไม่โหลด รอก่อน
                return;
            }
            target = findPlantPos(level, cell.getX(), cell.getZ(), p.blockPosition().getY());
            if (target != null) break;
            cursor++;
        }

        if (target == null) { // จบรอบ -> ตรวจซ่อมช่องที่พลาด
            if (pass < MAX_PASSES && anyLeft(level, p)) {
                pass++;
                cursor = 0;
                resetMotion();
                return;
            }
            stop(p, true);
            return;
        }

        if (cursor != lastCursor) {
            lastCursor = cursor;
            cursorTicks = 0;
            missTicks = 0;
        }
        if (++cursorTicks > TARGET_TIMEOUT) { // ช่องนี้ไม่คืบหน้า ข้ามไป
            cursor++;
            resetMotion();
            releaseKeys(mc);
            return;
        }

        if (warp) {
            warpStep(mc, p, target);
            return;
        }

        // ---- เล็ง: ค่อยๆ หันไปที่ช่องข้างหน้า ----
        Vec3 aim = aimPoint(level, target);
        Vec3 eye = p.getEyePosition();
        double dx = aim.x - eye.x;
        double dy = aim.y - eye.y;
        double dz = aim.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);

        // ใกล้จนมุม yaw ไม่นิ่ง -> คง yaw เดิมไว้ ไม่ให้หัวหมุนสะบัด
        float yaw = horiz < 0.4 ? p.getYRot()
                : (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Mth.atan2(dy, horiz) * 180.0 / Math.PI));
        turn(p, yaw, pitch);

        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));
        float pitchErr = Math.abs(pitch - p.getXRot());

        // ---- วิ่ง: เข้าหาช่องเป้าหมายจนถึงระยะที่วางได้ ----
        boolean walking = horiz > WALK_STOP_DIST;
        boolean forward = walking && yawErr < 50.0f;
        mc.options.keyUp.setDown(forward);
        mc.options.keySprint.setDown(forward && yawErr < 25.0f);
        mc.options.keyJump.setDown(forward && p.horizontalCollision && p.onGround());

        if (forward) {
            Vec3 pos = p.position();
            if (lastPos != null && pos.distanceToSqr(lastPos) < 0.0009) stuck++; else stuck = 0;
            lastPos = pos;
            if (stuck > STUCK_TICKS) { // ติดสิ่งกีดขวาง ข้ามช่องนี้
                cursor++;
                resetMotion();
                releaseKeys(mc);
                return;
            }
        } else {
            resetMotion();
        }

        // ---- ปลูก: กดปุ่มใช้ไอเทมของเกมเอง เฉพาะตอน crosshair ชี้ช่องเป้าหมายจริง ----
        boolean inPosition = horiz <= PLACE_MAX_DIST && yawErr < ALIGN_TOL && pitchErr < ALIGN_TOL;
        // หน้าต่างถูกย่อ/ไม่ได้โฟกัส: เกมไม่อัปเดต crosshair -> ใช้การวางตรงๆ แทน
        boolean windowActive = mc.isWindowActive();
        boolean canPlace = windowActive && inPosition && hitMatches(mc, target);
        mc.options.keyUse.setDown(canPlace);

        if (directCooldown > 0) directCooldown--;

        if (canPlace) {
            missTicks = 0;
        } else if (inPosition) {
            boolean blind = !windowActive;
            if (blind || ++missTicks >= MISS_TICKS_FALLBACK) {
                // วางตรงๆ ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (กันค้างเวลา crosshair โดนต้นอื่นบัง)
                if (directCooldown == 0) {
                    Vec3 hit = new Vec3(target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
                    BlockHitResult result = new BlockHitResult(hit, Direction.UP, target.below(), false);
                    mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
                    directCooldown = DIRECT_PLACE_DELAY;
                }
                if (!blind) missTicks = 0;
            }
        }
    }

    /**
     * โหมด warp: ไม่เดิน ไม่หันหัว
     * - ถ้าช่องเป้าหมายอยู่ในระยะ -> วางไผ่ตรงๆ ที่ผิวบนของพื้นใต้ช่องนั้น
     * - ถ้าไกลเกิน -> วาร์ปไปยืนบนช่องเป้าหมาย (ไกลเกิน MAX_HOP จะวาร์ปเป็นทอดๆ) แล้วรอให้เซิร์ฟเวอร์รับตำแหน่งก่อน
     */
    private static void warpStep(Minecraft mc, LocalPlayer p, BlockPos target) {
        releaseKeys(mc);
        if (directCooldown > 0) directCooldown--;
        if (warpWait > 0) {
            warpWait--;
            return;
        }

        Vec3 hit = new Vec3(target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
        if (p.getEyePosition().distanceTo(hit) <= WARP_REACH) {
            if (directCooldown == 0) {
                BlockHitResult result = new BlockHitResult(hit, Direction.UP, target.below(), false);
                mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
                directCooldown = WARP_PLACE_DELAY;
            }
            return;
        }

        double dx = hit.x - p.getX();
        double dz = hit.z - p.getZ();
        double h = Math.sqrt(dx * dx + dz * dz);
        double nx, ny, nz;
        if (h <= MAX_HOP) {
            nx = hit.x;
            ny = hit.y;
            nz = hit.z;
        } else {
            double k = MAX_HOP / h;
            nx = p.getX() + dx * k;
            ny = p.getY();
            nz = p.getZ() + dz * k;
        }
        p.setPos(nx, ny, nz);
        p.setDeltaMovement(Vec3.ZERO);
        warpWait = WARP_SETTLE_TICKS;
    }

    /** crosshair ชี้ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (หรือชี้พืชที่จะถูกแทนที่) หรือไม่ */
    private static boolean hitMatches(Minecraft mc, BlockPos target) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        return (hp.equals(target.below()) && bhr.getDirection() == Direction.UP) || hp.equals(target);
    }

    private static boolean anyLeft(ClientLevel level, LocalPlayer p) {
        int refY = p.blockPosition().getY();
        for (BlockPos cell : path) {
            if (level.hasChunkAt(cell) && findPlantPos(level, cell.getX(), cell.getZ(), refY) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * หมุนมุมมองเข้าหาเป้าหมายแบบนุ่ม: ความเร็วหมุนแปรตามระยะที่เหลือ (ใกล้แล้วช้าลง)
     * และเปลี่ยนความเร็วได้ทีละนิดเท่านั้น จึงออกตัว/เบรกแบบค่อยเป็นค่อยไป
     */
    private static void turn(LocalPlayer p, float yaw, float pitch) {
        float dyaw = Mth.wrapDegrees(yaw - p.getYRot());
        float dpitch = pitch - p.getXRot();

        yawVel = approach(yawVel, Mth.clamp(dyaw * YAW_GAIN, -YAW_MAX, YAW_MAX), YAW_ACCEL);
        pitchVel = approach(pitchVel, Mth.clamp(dpitch * PITCH_GAIN, -PITCH_MAX, PITCH_MAX), PITCH_ACCEL);

        p.setYRot(p.getYRot() + yawVel);
        p.setXRot(Mth.clamp(p.getXRot() + pitchVel, -90.0f, 90.0f));
    }

    /** ขยับ current เข้าหา desired ไม่เกิน maxDelta ต่อครั้ง */
    private static float approach(float current, float desired, float maxDelta) {
        return current + Mth.clamp(desired - current, -maxDelta, maxDelta);
    }

    /** จุดที่จะเล็ง: ผิวบนของพื้น (ถ้าช่องว่าง) หรือกลางพืชที่จะถูกแทนที่ */
    private static Vec3 aimPoint(ClientLevel level, BlockPos target) {
        BlockPos ground = target.below();
        if (level.getBlockState(target).isAir()) {
            return new Vec3(ground.getX() + 0.5, ground.getY() + 0.95, ground.getZ() + 0.5);
        }
        return new Vec3(target.getX() + 0.5, target.getY() + 0.3, target.getZ() + 0.5);
    }

    private static boolean selectBamboo(LocalPlayer p) {
        Inventory inv = p.getInventory();
        if (inv.getItem(inv.getSelectedSlot()).is(Items.BAMBOO)) return true;
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).is(Items.BAMBOO)) {
                inv.setSelectedSlot(i);
                return true;
            }
        }
        return false;
    }

    /** หาตำแหน่งที่ปลูกได้ในคอลัมน์ (x,z) ใกล้ความสูงของผู้เล่น คืน null ถ้าปลูกแล้ว/ปลูกไม่ได้ */
    private static BlockPos findPlantPos(ClientLevel level, int x, int z, int refY) {
        int[] offsets = {0, 1, -1, 2, -2};
        for (int dy : offsets) {
            BlockPos pos = new BlockPos(x, refY + dy, z);
            BlockState st = level.getBlockState(pos);
            if (st.is(Blocks.BAMBOO) || st.is(Blocks.BAMBOO_SAPLING)) return null; // ปลูกแล้ว
            if (st.canBeReplaced()
                    && level.getBlockState(pos.below()).is(BlockTags.SUPPORTS_BAMBOO)) {
                return pos;
            }
        }
        return null;
    }
}
