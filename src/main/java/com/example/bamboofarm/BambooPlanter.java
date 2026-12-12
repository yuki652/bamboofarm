package com.example.bamboofarm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import net.minecraft.world.phys.Vec3;

/**
 * วิ่งปลูกแบบคนจริง:
 *  - วิ่งเป็นเลนยาวๆ (เลนละ 3 แถว) แล้วเลี้ยวโค้งตอนปลายเลน ไม่หักมุม ไม่หยุดหันหน้า
 *  - หน้าจอมองไปทางที่วิ่งเสมอ (ก้มเล็กน้อย + แกว่งนิดๆ) ไม่หันไปเล็งช่องที่ปลูก
 *  - ปลูกทุกช่องที่อยู่ในระยะมือ (ซ้าย/ขวา/ข้างหน้า/ข้างหลัง) ด้วยการวางตรงๆ จึงปลูกไวมาก
 *  - ถ้าปลูกไม่ทัน ตัวละครจะชะลอ/หยุดรอเอง
 *  - ทำงานต่อได้แม้ย่อหน้าต่าง
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    // ---- การปลูก ----
    private static final double REACH = 4.0;          // ระยะวางสูงสุด (ตาถึงผิวบนของพื้น)
    private static final int PLACE_INTERVAL = 1;      // วางทุกกี่ tick (1 = ทุก tick ~20 ต้น/วินาที)
    private static final int MAX_ATTEMPTS = 3;        // ลองซ้ำต่อช่องกี่ครั้งก่อนยอมแพ้
    private static final int BACKLOG_STOP = 3;        // มีช่องรอปลูกในระยะเกินนี้ -> หยุดวิ่งรอ
    private static final int LANE_ROWS = 3;           // เลนละกี่แถว (ปลูกซ้าย-ขวาของเลนได้ด้วย)

    // ---- การวิ่ง ----
    private static final double CORNER_RADIUS = 1.8;  // เข้าใกล้จุดเลี้ยวเท่านี้ก็เลี้ยวเลย (ตัดโค้ง)
    private static final double CLEAN_STOP_DIST = 2.0;// ช่วงเก็บตก: วิ่งเข้าไปใกล้ช่องเท่านี้แล้วหยุด
    private static final int STUCK_TICKS = 40;        // ไม่ขยับกี่ tick ถือว่าติด
    private static final int CLEAN_TIMEOUT = 160;     // เก็บตกไม่คืบหน้าเกินนี้ให้ข้ามช่อง
    private static final int PRUNE_INTERVAL = 10;     // ตัดช่องที่ปลูกแล้วออกจากรายการทุกกี่ tick

    // ---- การหมุนหัวแบบนุ่ม ----
    private static final float YAW_GAIN = 0.28f;
    private static final float YAW_MAX = 12.0f;       // องศา/tick สูงสุดซ้าย-ขวา
    private static final float YAW_ACCEL = 2.5f;
    private static final float PITCH_GAIN = 0.20f;
    private static final float PITCH_MAX = 4.0f;
    private static final float PITCH_ACCEL = 1.0f;
    private static final float LOOK_PITCH = 35.0f;    // ก้มลงกี่องศาระหว่างวิ่งปลูก

    private static final List<double[]> way = new ArrayList<>();   // จุดเลี้ยวของเลน (x,z)
    private static final List<int[]> pending = new ArrayList<>();  // ช่อง (x,z) ที่ยังต้องปลูก
    private static final Map<Long, Integer> attempts = new HashMap<>();
    private static final Set<Long> skipped = new HashSet<>();

    private static int wp;
    private static int t;
    private static int placed;
    private static int lastPlaceTick;
    private static int lastProgress;
    private static int stuck;
    private static int areaRefY;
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
        areaRefY = a.getY();

        // เริ่มจากมุมที่ใกล้ผู้เล่นที่สุด
        boolean startMaxZ = p.getZ() > (minZ + maxZ + 1) / 2.0;
        boolean dirPositive = !(p.getX() > (minX + maxX + 1) / 2.0);

        way.clear();
        int depth = maxZ - minZ + 1;
        int lanes = (depth + LANE_ROWS - 1) / LANE_ROWS;
        for (int k = 0; k < lanes; k++) {
            int z0, z1;
            if (startMaxZ) {
                z1 = maxZ - LANE_ROWS * k;
                z0 = Math.max(minZ, z1 - (LANE_ROWS - 1));
            } else {
                z0 = minZ + LANE_ROWS * k;
                z1 = Math.min(maxZ, z0 + (LANE_ROWS - 1));
            }
            double cz = (z0 + z1 + 1) / 2.0; // กลางเลน
            double xa = (dirPositive ? minX : maxX) + 0.5;
            double xb = (dirPositive ? maxX : minX) + 0.5;
            way.add(new double[] {xa, cz});
            way.add(new double[] {xb, cz});
            dirPositive = !dirPositive;
        }

        pending.clear();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                pending.add(new int[] {x, z});
            }
        }
        attempts.clear();
        skipped.clear();

        wp = 0;
        t = 0;
        placed = 0;
        lastPlaceTick = -100;
        lastProgress = 0;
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
        SurveyWand.msg(p, "เริ่มวิ่งปลูก " + pending.size() + " ช่อง (/plant stop เพื่อหยุด) ถือไผ่ไว้ใน hotbar ย่อหน้าต่างได้");
    }

    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        Minecraft mc = Minecraft.getInstance();
        releaseKeys(mc);
        restoreOptions(mc);
        if (announce && p != null) SurveyWand.msg(p, "ปลูกครบแล้ว (วางไป " + placed + " ต้น)");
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

        t++;
        int refY = p.blockPosition().getY();
        if (t % PRUNE_INTERVAL == 0) prune(level, refY);

        // 1) ปลูกทุกช่องที่อยู่ในระยะมือ (วางตรงๆ ไม่ต้องหันหน้า)
        int backlog = plantNearby(mc, p, level, refY);

        // 2) เลือกจุดหมายที่จะวิ่งไป: จุดเลี้ยวของเลน หรือ (หลังจบเลน) ช่องที่ตกค้าง
        while (wp < way.size()
                && Math.hypot(way.get(wp)[0] - p.getX(), way.get(wp)[1] - p.getZ()) < CORNER_RADIUS) {
            wp++;
            lastProgress = t;
        }
        boolean cleanup = wp >= way.size();
        double tx, tz;
        int[] cleanCell = null;
        if (!cleanup) {
            tx = way.get(wp)[0];
            tz = way.get(wp)[1];
        } else {
            cleanCell = nearestPending(level, p, refY);
            if (cleanCell == null) {
                if (backlog == 0) {
                    stop(p, true);
                } else {
                    releaseKeys(mc); // ยังมีช่องในระยะรอวาง
                }
                return;
            }
            tx = cleanCell[0] + 0.5;
            tz = cleanCell[1] + 0.5;
            if (t - lastProgress > CLEAN_TIMEOUT) { // ช่องนี้ไม่คืบหน้า ข้าม
                skipped.add(key(cleanCell[0], cleanCell[1]));
                lastProgress = t;
                return;
            }
        }

        // 3) หมุนหัวช้าๆ ไปตามทางที่วิ่ง (ไม่เล็งช่องปลูก) + แกว่งนิดๆ ให้ดูเป็นคน
        double dx = tx - p.getX();
        double dz = tz - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        float yaw = dist < 0.4 ? p.getYRot()
                : (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        yaw += 1.5f * (float) Math.sin(t * 0.11) + 0.8f * (float) Math.sin(t * 0.29 + 1.0);
        float pitch = LOOK_PITCH + 3.0f * (float) Math.sin(t * 0.06) + 1.0f * (float) Math.sin(t * 0.21);
        turn(p, yaw, pitch);
        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));

        // 4) วิ่ง: ระหว่างเลี้ยวยังเดินต่อ (ไม่หยุดนิ่ง) แต่จะไม่ sprint ถ้ายังหันไม่ตรง
        boolean wantMove = (!cleanup || dist > CLEAN_STOP_DIST) && backlog <= BACKLOG_STOP;
        boolean forward = wantMove && yawErr < 110.0f;
        mc.options.keyUp.setDown(forward);
        mc.options.keySprint.setDown(forward && yawErr < 30.0f);
        mc.options.keyJump.setDown(forward && p.horizontalCollision && p.onGround());

        if (forward) {
            Vec3 pos = p.position();
            if (lastPos != null && pos.distanceToSqr(lastPos) < 0.0009) stuck++; else stuck = 0;
            lastPos = pos;
            if (stuck > STUCK_TICKS) { // ติดสิ่งกีดขวาง -> ข้ามจุดนี้
                if (!cleanup) wp++; else skipped.add(key(cleanCell[0], cleanCell[1]));
                resetMotion();
                lastProgress = t;
            }
        } else {
            resetMotion();
        }
    }

    /** วางไผ่ทุกช่องที่อยู่ในระยะ คืนจำนวนช่องในระยะที่ยังรอปลูก */
    private static int plantNearby(Minecraft mc, LocalPlayer p, ClientLevel level, int refY) {
        Vec3 eye = p.getEyePosition();
        int backlog = 0;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;

        for (int[] c : pending) {
            if (Math.abs(c[0] + 0.5 - p.getX()) > REACH + 1 || Math.abs(c[1] + 0.5 - p.getZ()) > REACH + 1) continue;
            if (skipped.contains(key(c[0], c[1]))) continue;
            BlockPos spot = findPlantPos(level, c[0], c[1], refY);
            if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS) continue;

            Vec3 hit = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
            double d = eye.distanceTo(hit);
            if (d > REACH) continue;
            backlog++;
            if (d < bestDist) {
                bestDist = d;
                best = spot;
            }
        }

        if (best != null && t - lastPlaceTick >= PLACE_INTERVAL) {
            Vec3 hit = new Vec3(best.getX() + 0.5, best.getY(), best.getZ() + 0.5);
            BlockHitResult result = new BlockHitResult(hit, Direction.UP, best.below(), false);
            mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
            attempts.merge(best.asLong(), 1, Integer::sum);
            placed++;
            lastPlaceTick = t;
            lastProgress = t;
            backlog--;
        }
        return backlog;
    }

    /** ตัดช่องที่ปลูกแล้ว/ปลูกไม่ได้ออกจากรายการ */
    private static void prune(ClientLevel level, int refY) {
        Iterator<int[]> it = pending.iterator();
        while (it.hasNext()) {
            int[] c = it.next();
            if (!level.hasChunkAt(new BlockPos(c[0], refY, c[1]))) continue;
            BlockPos s1 = findPlantPos(level, c[0], c[1], refY);
            BlockPos s2 = s1 != null ? s1 : findPlantPos(level, c[0], c[1], areaRefY);
            BlockPos spot = s1 != null ? s1 : s2;
            if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS
                    || skipped.contains(key(c[0], c[1]))) {
                it.remove();
            }
        }
    }

    /** ช่องที่ยังต้องปลูกและใกล้ผู้เล่นที่สุด (ใช้ตอนเก็บตก) */
    private static int[] nearestPending(ClientLevel level, LocalPlayer p, int refY) {
        int[] best = null;
        double bestD = Double.MAX_VALUE;
        for (int[] c : pending) {
            if (skipped.contains(key(c[0], c[1]))) continue;
            if (!level.hasChunkAt(new BlockPos(c[0], refY, c[1]))) continue;
            BlockPos spot = findPlantPos(level, c[0], c[1], refY);
            if (spot == null) spot = findPlantPos(level, c[0], c[1], areaRefY);
            if (spot == null || attempts.getOrDefault(spot.asLong(), 0) >= MAX_ATTEMPTS) continue;
            double dx = c[0] + 0.5 - p.getX();
            double dz = c[1] + 0.5 - p.getZ();
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    /**
     * หมุนมุมมองเข้าหาเป้าหมายแบบนุ่ม: ความเร็วหมุนแปรตามระยะที่เหลือ
     * และเปลี่ยนความเร็วได้ทีละนิดเท่านั้น จึงเลี้ยวเป็นโค้งไม่สะบัด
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

    /** หาตำแหน่งที่ปลูกได้ในคอลัมน์ (x,z) ใกล้ความสูง refY คืน null ถ้าปลูกแล้ว/ปลูกไม่ได้ */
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
