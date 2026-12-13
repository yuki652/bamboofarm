package com.example.bamboofarm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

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
 * เดินไป WALK_BLOCKS บล็อก -> หันหลังกลับ -> ปลูกช่องที่เดินผ่านมาในระยะสายตา (ไล่จากไกลสุดมาใกล้สุด)
 * -> หันกลับไปข้างหน้า -> เดินต่อ ... วนไปตามแถวแบบงูเลื้อยจนครบพื้นที่
 *
 *  - ตอนปลูกหันไปมองช่องจริงๆ (หมุนนุ่มๆ) แล้วกดคลิกขวาของเกมเอง มีท่าแกว่งแขน
 *  - กดปลูกเฉพาะตอนที่ crosshair ชี้ช่องเป้าหมายจริง ถ้าถูกบังนานเกินไปจะวางตรงๆ แทน (กันค้าง)
 *  - ย่อหน้าต่างได้: ปิด pauseOnLostFocus ระหว่างปลูก และวางตรงๆ เมื่อหน้าต่างไม่ active
 *  - ปลูกครบแล้วล้างมาร์ค A/B (เหมือนเดิม)
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    /** ความคืบหน้าการปลูก 0..1 (ให้หลอด % ใน HUD อ่าน) */
    public static float progress;
    /** พื้นที่ (มาร์ค A/B) ที่ progress นี้เป็นของ */
    public static BlockPos areaA;
    public static BlockPos areaB;

    private enum Phase { WALK, PLANT }

    // ---- จังหวะการปลูก (ปรับได้) ----
    private static final int WALK_BLOCKS = 2;          // เดินกี่บล็อกก่อนหันหลังไปปลูก
    private static final double VIEW_RANGE = 4.0;      // ปลูกช่องที่อยู่ในระยะสายตาเท่านี้ (แนวราบ)
    private static final double MIN_DIST = 1.0;        // ช่องที่ใกล้กว่านี้ (เช่น ใต้เท้า) ไม่ปลูกตอนนี้
    private static final double REACH = 4.4;           // ระยะตาถึงผิวพื้นสูงสุดตอนวางตรงๆ

    private static final double ARRIVE = 0.35;         // ถึงจุดหมายแล้ว
    private static final double CLEAN_STOP = 2.5;      // ช่วงเก็บตก: เดินเข้าใกล้ช่องเท่านี้แล้วหยุด
    private static final float ALIGN_TOL = 10.0f;      // เล็งคลาดได้กี่องศาก่อนกดปลูก
    private static final int MISS_TICKS_FALLBACK = 6;  // crosshair ชี้ไม่ตรงนานเท่านี้ -> วางตรงๆ
    private static final int DIRECT_DELAY = 4;         // หน่วงระหว่างวางตรงๆ
    private static final int MAX_ATTEMPTS = 3;
    private static final int CELL_TIMEOUT = 80;        // ช่องเดียวไม่คืบหน้าเกินนี้ให้ข้าม
    private static final int WALK_TIMEOUT = 300;
    private static final int STUCK_TICKS = 40;
    private static final int MAX_CLEANUP_ROUNDS = 8;

    // ---- การหมุนหัวแบบนุ่ม ----
    // สะบัดหันเร็วแบบคนใช้เมาส์ (หมุน 180° ใน ~0.25 วินาที) แล้วชะลอเข้าเป้านิ่งๆ ไม่เลย
    private static final float YAW_GAIN = 0.5f;
    private static final float YAW_MAX = 55.0f;        // องศา/tick สูงสุดซ้าย-ขวา
    private static final float YAW_ACCEL = 22.0f;
    private static final float PITCH_GAIN = 0.45f;
    private static final float PITCH_MAX = 25.0f;
    private static final float PITCH_ACCEL = 10.0f;
    private static final float LOOK_PITCH = 18.0f;     // ก้มกี่องศาตอนมองไปข้างหน้าตามเลน

    // จังหวะแบบคน: หยุดชั่วครู่ก่อนสะบัดหันหลัง / เว้นช่วงสุ่มระหว่างปลูกแต่ละต้น
    private static final int REACT_MIN = 2;            // tick
    private static final int REACT_RANGE = 4;           // 2..5 tick
    private static final int GAP_RANGE = 3;             // 0..2 tick
    private static final Random RNG = new Random();

    private static final List<BlockPos> path = new ArrayList<>(); // ลำดับช่องแบบงูเลื้อย (y ไม่ใช้)
    private static final List<BlockPos> queue = new ArrayList<>(); // ช่องที่จะปลูกรอบนี้ (ไกล -> ใกล้)
    private static final Map<Long, Integer> attempts = new HashMap<>();

    private static Phase phase = Phase.WALK;
    private static int walkIdx;
    private static boolean finalPhase;
    private static int cleanupRounds;
    private static double goalX, goalZ, goalStop;
    private static int qi;
    private static int cellTicks;
    private static int walkTicks;
    private static int missTicks;
    private static int pauseTicks;
    private static int directCooldown;
    private static int stuck;
    private static int t;
    private static Vec3 lastPos;
    private static float yawVel;
    private static float pitchVel;
    private static boolean savedPauseOnLostFocus;
    private static boolean pauseOverridden;
    private static boolean[] eligible;   // ช่องที่นับเป็นเป้าหมาย (ปลูกได้หรือปลูกแล้ว)
    private static int eligibleCount;

    public static int areaOf(BlockPos a, BlockPos b) {
        return (Math.abs(a.getX() - b.getX()) + 1) * (Math.abs(a.getZ() - b.getZ()) + 1);
    }

    public static void start(LocalPlayer p) {
        Minecraft mc = Minecraft.getInstance();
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
        queue.clear();
        attempts.clear();

        // นับช่องเป้าหมายทั้งหมด (ช่องที่ปลูกได้ หรือปลูกไว้แล้ว) เพื่อคิดเป็น %
        areaA = a;
        areaB = b;
        progress = 0f;
        eligible = new boolean[path.size()];
        eligibleCount = 0;
        ClientLevel lvl = mc.level;
        int startY = p.blockPosition().getY();
        for (int i = 0; i < path.size(); i++) {
            BlockPos c = path.get(i);
            boolean ok = lvl == null || !lvl.hasChunkAt(c)
                    || isPlanted(lvl, c.getX(), c.getZ(), startY)
                    || findPlantPos(lvl, c.getX(), c.getZ(), startY) != null;
            eligible[i] = ok;
            if (ok) eligibleCount++;
        }

        walkIdx = 0;
        finalPhase = false;
        cleanupRounds = 0;
        qi = 0;
        cellTicks = 0;
        walkTicks = 0;
        missTicks = 0;
        directCooldown = 0;
        pauseTicks = 0;
        t = 0;
        yawVel = 0;
        pitchVel = 0;
        resetMotion();
        setGoal(path.get(0), ARRIVE);
        phase = Phase.WALK;

        // กันเกมเปิดเมนูพัก (pause) อัตโนมัติเวลาหน้าต่างไม่ได้โฟกัส/ถูกย่อ
        if (!pauseOverridden) {
            savedPauseOnLostFocus = mc.options.pauseOnLostFocus;
            pauseOverridden = true;
        }
        mc.options.pauseOnLostFocus = false;

        active = true;
        SurveyWand.msg(p, "เริ่มเดินปลูก " + path.size() + " ช่อง (เดิน " + WALK_BLOCKS
                + " บล็อกแล้วหันหลังปลูก) /plant stop เพื่อหยุด ถือไผ่ไว้ใน hotbar");
    }

    /** announce = true หมายถึงปลูกครบแล้ว (ล้างมาร์คให้) */
    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        Minecraft mc = Minecraft.getInstance();
        releaseKeys(mc);
        restoreOptions(mc);
        if (announce) {
            progress = 1f;
            SurveyWand.a = null;
            SurveyWand.b = null;
            if (p != null) SurveyWand.msg(p, "ปลูกครบแล้ว (ล้างมาร์คแล้ว)");
        }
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

    private static void setGoal(BlockPos cell, double stopRadius) {
        goalX = cell.getX() + 0.5;
        goalZ = cell.getZ() + 0.5;
        goalStop = stopRadius;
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
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดเดินปลูก");
            stop(p, false);
            return;
        }

        t++;
        int refY = p.blockPosition().getY();
        if (t == 1 || t % 10 == 0) updateProgress(level, refY);
        if (phase == Phase.WALK) {
            walkTick(mc, p, level, refY);
        } else {
            plantTick(mc, p, level, refY);
        }
    }

    // ------------------------------------------------------------ ความคืบหน้า

    private static boolean isPlanted(ClientLevel level, int x, int z, int refY) {
        for (int dy = -2; dy <= 2; dy++) {
            BlockState st = level.getBlockState(new BlockPos(x, refY + dy, z));
            if (st.is(Blocks.BAMBOO) || st.is(Blocks.BAMBOO_SAPLING)) return true;
        }
        return false;
    }

    /** นับช่องที่ปลูกแล้วเทียบกับช่องเป้าหมายทั้งหมด (เรียกทุก 10 tick) */
    private static void updateProgress(ClientLevel level, int refY) {
        if (eligible == null || eligibleCount == 0) {
            progress = 1f;
            return;
        }
        int done = 0;
        for (int i = 0; i < path.size(); i++) {
            if (!eligible[i]) continue;
            BlockPos c = path.get(i);
            if (level.hasChunkAt(c) && isPlanted(level, c.getX(), c.getZ(), refY)) done++;
        }
        progress = Math.min(1f, done / (float) eligibleCount);
    }

    // ------------------------------------------------------------------ เดิน

    private static void walkTick(Minecraft mc, LocalPlayer p, ClientLevel level, int refY) {
        double dx = goalX - p.getX();
        double dz = goalZ - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist <= goalStop || ++walkTicks > WALK_TIMEOUT) {
            arrive(mc, p, level, refY);
            return;
        }

        // หันไปทางที่เดิน (หมุนนุ่มๆ) ก้มลงเล็กน้อย + แกว่งนิดๆ ให้ดูเป็นคน
        float yaw = dist < 0.4 ? p.getYRot()
                : (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        yaw += 1.2f * (float) Math.sin(t * 0.11);
        float pitch = LOOK_PITCH + 2.5f * (float) Math.sin(t * 0.06);
        turn(p, yaw, pitch);
        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));

        // หันกลับมาข้างหน้าแล้วค่อยออกเดิน (ไกลมากถึงจะวิ่ง)
        boolean forward = yawErr < 45.0f;
        mc.options.keyUp.setDown(forward);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keySprint.setDown(forward && dist > 6.0 && yawErr < 20.0f);
        mc.options.keyJump.setDown(forward && p.horizontalCollision && p.onGround());

        if (forward) {
            Vec3 pos = p.position();
            if (lastPos != null && pos.distanceToSqr(lastPos) < 0.0009) stuck++; else stuck = 0;
            lastPos = pos;
            if (stuck > STUCK_TICKS) { // ติดสิ่งกีดขวาง -> ถือว่าถึงแล้ว ปลูกเท่าที่ทำได้
                arrive(mc, p, level, refY);
            }
        } else {
            resetMotion();
        }
    }

    /** ถึงจุดหมายแล้ว: หยุดเดิน แล้วหันหลังไปปลูกช่องที่เดินผ่านมา */
    private static void arrive(Minecraft mc, LocalPlayer p, ClientLevel level, int refY) {
        releaseKeys(mc);
        resetMotion();
        walkTicks = 0;
        if (walkIdx >= path.size() - 1) finalPhase = true;

        buildQueue(level, p, refY);
        if (queue.isEmpty()) {
            afterPlant(mc, p, level, refY);
        } else {
            qi = 0;
            cellTicks = 0;
            missTicks = 0;
            pauseTicks = REACT_MIN + RNG.nextInt(REACT_RANGE); // หยุดชั่วครู่ก่อนสะบัดหันหลัง
            phase = Phase.PLANT;
        }
    }

    /** รวบรวมช่องที่ยังไม่ได้ปลูกในระยะสายตา เรียงจากไกลสุดไปใกล้สุด (ลำแสงจะไม่โดนต้นที่เพิ่งปลูกบัง) */
    private static void buildQueue(ClientLevel level, LocalPlayer p, int refY) {
        queue.clear();
        // รอบปกติ: เฉพาะช่องที่เดินผ่านมาแล้ว (อยู่ข้างหลัง) / รอบสุดท้าย: ทุกช่องที่เหลือ
        int from = finalPhase ? 0 : Math.max(0, walkIdx - 12);
        int to = finalPhase ? path.size() : walkIdx;

        List<double[]> found = new ArrayList<>();
        for (int i = from; i < to; i++) {
            BlockPos c = path.get(i);
            if (!level.hasChunkAt(c)) continue;
            BlockPos spot = findPlantPos(level, c.getX(), c.getZ(), refY);
            if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS) continue;
            double d = Math.hypot(c.getX() + 0.5 - p.getX(), c.getZ() + 0.5 - p.getZ());
            if (d < MIN_DIST || d > VIEW_RANGE) continue;
            found.add(new double[] {d, i});
        }
        found.sort((x, y) -> Double.compare(y[0], x[0])); // ไกลสุดก่อน
        for (double[] f : found) queue.add(path.get((int) f[1]));
    }

    /** ปลูกรอบนี้เสร็จ: ไปเดินต่อ หรือ (ถ้าสุดทางแล้ว) เก็บตกช่องที่เหลือ */
    private static void afterPlant(Minecraft mc, LocalPlayer p, ClientLevel level, int refY) {
        queue.clear();
        qi = 0;

        if (!finalPhase) {
            walkIdx = Math.min(walkIdx + WALK_BLOCKS, path.size() - 1);
            setGoal(path.get(walkIdx), ARRIVE);
            walkTicks = 0;
            resetMotion();
            phase = Phase.WALK;
            return;
        }

        // ---- เก็บตกช่องที่เหลือ ----
        if (++cleanupRounds > MAX_CLEANUP_ROUNDS) {
            stop(p, true);
            return;
        }
        BlockPos near = nearestRemaining(level, p, refY);
        if (near == null) {
            stop(p, true);
            return;
        }
        double d = Math.hypot(near.getX() + 0.5 - p.getX(), near.getZ() + 0.5 - p.getZ());
        if (d > VIEW_RANGE - 0.5) {            // ไกลไป -> เดินเข้าไปใกล้ก่อน
            setGoal(near, CLEAN_STOP);
            walkTicks = 0;
            resetMotion();
            phase = Phase.WALK;
        } else if (d < MIN_DIST) {             // อยู่ใต้เท้า -> ถอยออกมาก่อนค่อยปลูก
            BlockPos first = path.get(0);
            BlockPos last = path.get(path.size() - 1);
            double midX = (first.getX() + last.getX()) / 2.0 + 0.5;
            double cx = near.getX() + 0.5;
            goalX = cx + (cx <= midX ? 2.5 : -2.5);
            goalZ = near.getZ() + 0.5;
            goalStop = ARRIVE;
            walkTicks = 0;
            resetMotion();
            phase = Phase.WALK;
        } else {
            buildQueue(level, p, refY);
            if (queue.isEmpty()) {
                stop(p, true);
            } else {
                cellTicks = 0;
                missTicks = 0;
                phase = Phase.PLANT;
            }
        }
    }

    private static BlockPos nearestRemaining(ClientLevel level, LocalPlayer p, int refY) {
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos c : path) {
            if (!level.hasChunkAt(c)) continue;
            BlockPos spot = findPlantPos(level, c.getX(), c.getZ(), refY);
            if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS) continue;
            double dx = c.getX() + 0.5 - p.getX();
            double dz = c.getZ() + 0.5 - p.getZ();
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- ปลูก

    private static void plantTick(Minecraft mc, LocalPlayer p, ClientLevel level, int refY) {
        releaseKeys(mc); // ยืนนิ่งตอนปลูก (keyUse จะตั้งใหม่ด้านล่าง)
        if (directCooldown > 0) directCooldown--;
        if (pauseTicks > 0) { // จังหวะแบบคน: หยุดนิ่งแป๊บนึงก่อนเริ่ม/ระหว่างต้น
            pauseTicks--;
            return;
        }

        if (qi >= queue.size()) {
            afterPlant(mc, p, level, refY);
            return;
        }
        BlockPos c = queue.get(qi);
        BlockPos spot = findPlantPos(level, c.getX(), c.getZ(), refY);
        if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS) {
            nextCell(); // ปลูกแล้ว (หรือปลูกไม่ได้) -> ช่องถัดไป
            return;
        }
        if (++cellTicks > CELL_TIMEOUT) {
            attempts.merge(spot.asLong(), 1, Integer::sum);
            nextCell();
            return;
        }

        // หันไปมองช่องที่จะปลูก (หมุนนุ่มๆ)
        Vec3 aim = aimPoint(level, spot);
        Vec3 eye = p.getEyePosition();
        double ex = aim.x - eye.x;
        double ey = aim.y - eye.y;
        double ez = aim.z - eye.z;
        double horiz = Math.sqrt(ex * ex + ez * ez);
        float yaw = horiz < 0.7 ? p.getYRot()
                : (float) (Mth.atan2(ez, ex) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Mth.atan2(ey, horiz) * 180.0 / Math.PI));
        pitch = Mth.clamp(pitch, 8.0f, 80.0f);
        turn(p, yaw, pitch);
        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));
        float pitchErr = Math.abs(pitch - p.getXRot());

        // ปลูกจริง: กดปุ่มใช้ไอเทมของเกมเอง เฉพาะตอน crosshair ชี้ช่องเป้าหมาย
        Vec3 hit = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        boolean windowActive = mc.isWindowActive();
        boolean inPosition = yawErr < ALIGN_TOL && pitchErr < ALIGN_TOL;
        boolean canPlace = windowActive && inPosition && hitMatches(mc, spot);
        mc.options.keyUse.setDown(canPlace);

        if (!windowActive) {
            // หน้าต่างถูกย่อ/ไม่ active: crosshair ไม่อัปเดต -> วางตรงๆ
            if (eye.distanceTo(hit) <= REACH) directPlace(mc, p, spot, hit);
        } else if (canPlace) {
            missTicks = 0;
        } else if (inPosition && ++missTicks >= MISS_TICKS_FALLBACK) {
            // crosshair โดนอย่างอื่นบังนานเกินไป -> วางตรงๆ กันค้าง
            directPlace(mc, p, spot, hit);
            missTicks = 0;
        }
    }

    private static void nextCell() {
        qi++;
        cellTicks = 0;
        missTicks = 0;
        pauseTicks = RNG.nextInt(GAP_RANGE);
    }

    /** วางตรงๆ ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (ตัวสำรอง) */
    private static void directPlace(Minecraft mc, LocalPlayer p, BlockPos spot, Vec3 hit) {
        if (directCooldown > 0) return;
        BlockHitResult result = new BlockHitResult(hit, Direction.UP, spot.below(), false);
        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
        attempts.merge(spot.asLong(), 1, Integer::sum);
        directCooldown = DIRECT_DELAY;
    }

    /** crosshair ชี้ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (หรือชี้พืชที่จะถูกแทนที่) หรือไม่ */
    private static boolean hitMatches(Minecraft mc, BlockPos target) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        return (hp.equals(target.below()) && bhr.getDirection() == Direction.UP) || hp.equals(target);
    }

    // ------------------------------------------------------------ เครื่องมือ

    /**
     * หมุนมุมมองเข้าหาเป้าหมายแบบนุ่ม: ความเร็วหมุนแปรตามระยะที่เหลือ
     * และเปลี่ยนความเร็วได้ทีละนิดเท่านั้น จึงหันหลังกลับได้ไม่สะบัด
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
