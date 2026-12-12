package com.example.bamboofarm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * วิ่งปลูกไผ่ "จริงๆ" ทีละต้นตามลำดับแถวแบบงูเลื้อย
 *
 *  - หัวหันไปมองช่องที่จะปลูกจริง (ค่อยๆ หมุน ไม่สะบัด) แล้วกดคลิกขวาของเกมเอง
 *    จึงมีท่าแกว่งแขนและวางตรงตำแหน่งที่เล็งอยู่ เหมือนผู้เล่นปลูกด้วยมือ
 *  - ตัวละครไม่หยุดเลี้ยวตัวไปมองช่อง: การเคลื่อนที่แยกจากทิศที่มอง (ใช้ปุ่ม W/A/S/D ผสมกัน)
 *    ปลายแถวจึงวิ่งโค้งไปแถวใหม่ต่อเนื่อง ขณะที่หัวค่อยๆ เหลือบไปมองช่องของแถวใหม่
 *  - กดปลูกเฉพาะตอนที่ crosshair ชี้ช่องเป้าหมายจริง ถ้าถูกต้นอื่นบังนานเกินไปจะวางตรงๆ แทน (กันค้าง)
 *  - ทำงานต่อได้แม้ย่อหน้าต่าง (หน้าต่างไม่ active -> วางตรงๆ เพราะเกมไม่อัปเดต crosshair)
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    // ---- การปลูก ----
    private static final double PLACE_HORIZ = 1.3;     // ต้องเข้าใกล้ช่องเท่านี้ (แนวราบ) ลำแสงถึงไม่เฉี่ยวต้นที่ปลูกแล้ว
    private static final double NEAR_STOP = 0.8;       // ใกล้ช่องเท่านี้แล้วหยุดเดินรอวาง
    private static final double BLIND_HORIZ = 2.4;     // หน้าต่างไม่ active: วางตรงๆ ที่ระยะนี้
    private static final double REACH = 4.0;
    private static final float ALIGN_TOL = 10.0f;      // เล็งคลาดได้กี่องศาก่อนกดวาง
    private static final int MISS_TICKS_FALLBACK = 6;  // crosshair ชี้ไม่ตรงนานเท่านี้ -> วางตรงๆ แทน
    private static final int DIRECT_DELAY = 4;         // หน่วงระหว่างวางตรงๆ (เท่าดีเลย์คลิกขวาของเกม)
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_PASSES = 2;           // วนตรวจรอบสุดท้ายเพื่อซ่อมช่องที่พลาด
    private static final int TARGET_TIMEOUT = 200;     // ช่องเดียวไม่คืบหน้าเกินนี้ให้ข้าม

    // ---- การวิ่ง ----
    private static final int CARROT = 1;               // วิ่งตามช่องล่วงหน้ากี่ช่อง
    private static final double ARRIVE_DIST = 0.6;
    private static final int STUCK_TICKS = 40;

    // ---- การหมุนหัวแบบนุ่ม ----
    private static final float YAW_GAIN = 0.25f;
    private static final float YAW_MAX = 10.0f;        // องศา/tick สูงสุดซ้าย-ขวา
    private static final float YAW_ACCEL = 2.0f;
    private static final float PITCH_GAIN = 0.22f;
    private static final float PITCH_MAX = 5.0f;
    private static final float PITCH_ACCEL = 1.2f;
    private static final float PITCH_MIN_AIM = 18.0f;  // ก้มอย่างน้อยกี่องศา (ตอนช่องยังไกล)
    private static final float PITCH_MAX_AIM = 75.0f;

    private static final List<BlockPos> path = new ArrayList<>(); // ลำดับช่องแบบงูเลื้อย (y ไม่ใช้)
    private static final Map<Long, Integer> attempts = new HashMap<>();

    private static int cursor;
    private static int pass;
    private static int t;
    private static int lastProgress;
    private static int stuck;
    private static int missTicks;
    private static int directCooldown;
    private static Vec3 lastPos;
    private static float yawVel;
    private static float pitchVel;
    private static boolean savedPauseOnLostFocus;
    private static boolean pauseOverridden;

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
        attempts.clear();

        cursor = 0;
        pass = 0;
        t = 0;
        lastProgress = 0;
        missTicks = 0;
        directCooldown = 0;
        yawVel = 0;
        pitchVel = 0;
        resetMotion();

        // กันเกมเปิดเมนูพัก (pause) อัตโนมัติเวลาหน้าต่างไม่ได้โฟกัส/ถูกย่อ
        Minecraft mc = Minecraft.getInstance();
        if (!pauseOverridden) {
            savedPauseOnLostFocus = mc.options.pauseOnLostFocus;
            pauseOverridden = true;
        }
        mc.options.pauseOnLostFocus = false;

        active = true;
        SurveyWand.msg(p, "เริ่มวิ่งปลูก " + path.size() + " ช่อง (/plant stop เพื่อหยุด) ถือไผ่ไว้ใน hotbar ย่อหน้าต่างได้");
    }

    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        Minecraft mc = Minecraft.getInstance();
        releaseKeys(mc);
        restoreOptions(mc);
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
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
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
        // เปิดเมนู/แชท/ช่องเก็บของอยู่ -> พัก (ยกเว้นแผง UI ของม็อดนี้ ที่ยังปลูกต่อได้)
        var screen = mc.gui.screen();
        if (screen != null && !(screen instanceof BambooUiScreen)) {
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

        t++;
        int refY = p.blockPosition().getY();

        // 1) หาช่องถัดไปที่ต้องปลูก (ข้ามช่องที่ปลูกแล้ว/ปลูกไม่ได้)
        BlockPos spot = null;
        while (cursor < path.size()) {
            BlockPos c = path.get(cursor);
            if (!level.hasChunkAt(c)) { // ชังก์ยังไม่โหลด รอก่อน
                releaseKeys(mc);
                return;
            }
            spot = findPlantPos(level, c.getX(), c.getZ(), refY);
            if (spot != null && attempts.getOrDefault(spot.asLong(), 0) < MAX_ATTEMPTS) break;
            spot = null;
            cursor++;
            lastProgress = t;
            missTicks = 0;
        }

        if (spot == null) { // จบเส้นทาง -> ตรวจซ่อมช่องที่พลาด
            if (pass < MAX_PASSES && anyLeft(level, refY)) {
                pass++;
                cursor = 0;
                resetMotion();
                return;
            }
            stop(p, true);
            return;
        }

        if (t - lastProgress > TARGET_TIMEOUT) { // ช่องนี้ไม่คืบหน้า ข้ามไป
            attempts.merge(spot.asLong(), 1, Integer::sum);
            cursor++;
            lastProgress = t;
            missTicks = 0;
            resetMotion();
            return;
        }

        // 2) หันหัวไปมองช่องที่จะปลูกจริง (หมุนนุ่มๆ)
        Vec3 aim = aimPoint(level, spot);
        Vec3 eye = p.getEyePosition();
        double ex = aim.x - eye.x;
        double ey = aim.y - eye.y;
        double ez = aim.z - eye.z;
        double horiz = Math.sqrt(ex * ex + ez * ez);

        // ใกล้จนมุม yaw ไม่นิ่ง -> คง yaw เดิมไว้ ไม่ให้หัวส่าย
        float yaw = horiz < 0.7 ? p.getYRot()
                : (float) (Mth.atan2(ez, ex) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Mth.atan2(ey, horiz) * 180.0 / Math.PI));
        pitch = Mth.clamp(pitch, PITCH_MIN_AIM, PITCH_MAX_AIM);
        turn(p, yaw, pitch);
        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));
        float pitchErr = Math.abs(pitch - p.getXRot());

        // 3) ปลูกจริง: กดปุ่มใช้ไอเทมของเกมเอง เฉพาะตอน crosshair ชี้ช่องเป้าหมาย
        Vec3 hit = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        double horizToCell = Math.hypot(hit.x - p.getX(), hit.z - p.getZ());
        // หน้าต่างถูกย่อ หรือเปิดแผง UI อยู่: เกมไม่ประมวลผลคลิกขวา/crosshair -> วางตรงๆ แทน
        boolean windowActive = mc.isWindowActive() && screen == null;
        boolean inPosition = horizToCell <= PLACE_HORIZ && yawErr < ALIGN_TOL && pitchErr < ALIGN_TOL;
        boolean canPlace = windowActive && inPosition && hitMatches(mc, spot);
        mc.options.keyUse.setDown(canPlace);

        if (directCooldown > 0) directCooldown--;
        if (!windowActive) {
            // หน้าต่างถูกย่อ/ไม่ active: crosshair ไม่อัปเดต -> วางตรงๆ
            if (horizToCell <= BLIND_HORIZ && eye.distanceTo(hit) <= REACH) {
                directPlace(mc, p, spot, hit);
            }
        } else if (canPlace) {
            missTicks = 0;
            lastProgress = t;
        } else if (inPosition && ++missTicks >= MISS_TICKS_FALLBACK) {
            // crosshair โดนอย่างอื่นบังนานเกินไป -> วางตรงๆ กันค้าง
            directPlace(mc, p, spot, hit);
            missTicks = 0;
        }

        // 4) วิ่งไปตามเส้นทางงู (ช่องล่วงหน้า CARROT ช่อง) แยกจากทิศที่มอง ด้วยปุ่ม W/A/S/D ผสมกัน
        BlockPos carrot = path.get(Math.min(cursor + CARROT, path.size() - 1));
        double cx = carrot.getX() + 0.5 - p.getX();
        double cz = carrot.getZ() + 0.5 - p.getZ();
        double cdist = Math.sqrt(cx * cx + cz * cz);
        boolean move = cdist > ARRIVE_DIST && horizToCell > NEAR_STOP;

        boolean up = false, down = false, left = false, right = false, sprint = false;
        if (move) {
            double ux = cx / cdist;
            double uz = cz / cdist;
            double yr = Math.toRadians(p.getYRot());
            double fwd = ux * -Math.sin(yr) + uz * Math.cos(yr);   // ไปข้างหน้า(+)/ถอยหลัง(-) เทียบทิศที่มอง
            double side = ux * -Math.cos(yr) + uz * -Math.sin(yr); // ขวา(+)/ซ้าย(-)
            up = fwd > 0.3;
            down = fwd < -0.5;
            right = side > 0.3;
            left = side < -0.3;
            sprint = fwd > 0.85;
        }
        mc.options.keyUp.setDown(up);
        mc.options.keyDown.setDown(down);
        mc.options.keyRight.setDown(right);
        mc.options.keyLeft.setDown(left);
        mc.options.keySprint.setDown(sprint);
        boolean moving = up || down || left || right;
        mc.options.keyJump.setDown(moving && p.horizontalCollision && p.onGround());

        if (moving) {
            Vec3 pos = p.position();
            if (lastPos != null && pos.distanceToSqr(lastPos) < 0.0009) stuck++; else stuck = 0;
            lastPos = pos;
            if (stuck > STUCK_TICKS) { // ติดสิ่งกีดขวาง -> ข้ามช่องนี้
                cursor++;
                lastProgress = t;
                missTicks = 0;
                resetMotion();
            }
        } else {
            resetMotion();
        }
    }

    /** วางตรงๆ ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (ใช้เป็นตัวสำรอง) */
    private static void directPlace(Minecraft mc, LocalPlayer p, BlockPos spot, Vec3 hit) {
        if (directCooldown > 0) return;
        BlockHitResult result = new BlockHitResult(hit, Direction.UP, spot.below(), false);
        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
        attempts.merge(spot.asLong(), 1, Integer::sum);
        directCooldown = DIRECT_DELAY;
        lastProgress = t;
    }

    /** crosshair ชี้ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (หรือชี้พืชที่จะถูกแทนที่) หรือไม่ */
    private static boolean hitMatches(Minecraft mc, BlockPos target) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        return (hp.equals(target.below()) && bhr.getDirection() == Direction.UP) || hp.equals(target);
    }

    private static boolean anyLeft(ClientLevel level, int refY) {
        for (BlockPos c : path) {
            if (!level.hasChunkAt(c)) continue;
            BlockPos s = findPlantPos(level, c.getX(), c.getZ(), refY);
            if (s != null && attempts.getOrDefault(s.asLong(), 0) < MAX_ATTEMPTS) return true;
        }
        return false;
    }

    /**
     * หมุนมุมมองเข้าหาเป้าหมายแบบนุ่ม: ความเร็วหมุนแปรตามระยะที่เหลือ
     * และเปลี่ยนความเร็วได้ทีละนิดเท่านั้น จึงไม่สะบัด
     */
    private static void turn(LocalPlayer p, float yaw, float pitch) {
        float dyaw = Mth.wrapDegrees(yaw - p.getYRot());
        float dpitch = pitch - p.getXRot();

        yawVel = approach(yawVel, Mth.clamp(dyaw * YAW_GAIN, -YAW_MAX, YAW_MAX), YAW_ACCEL);
        pitchVel = approach(pitchVel, Mth.clamp(dpitch * PITCH_GAIN, -PITCH_MAX, PITCH_MAX), PITCH_ACCEL);

        p.setYRot(p.getYRot() + yawVel);
        p.setXRot(Mth.clamp(p.getXRot() + pitchVel, -90.0f, 90.0f));
    }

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
