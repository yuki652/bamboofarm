package com.example.bamboofarm;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * วิ่งปลูกแบบต่อเนื่อง ไม่หยุดหันแบบบอท
 *
 * ทิศที่หันหน้า (yaw) ล็อกไว้ทิศเดียวตลอดทั้งงาน แต่ละเลน (แถว) ทำ 2 จังหวะ:
 *   1) วิ่งสปรินต์ไปข้างหน้า ไปยังปลายเลน
 *   2) เดินถอยหลังกลับมา ระหว่างถอยจะก้มมองพื้นข้างหน้า (ช่องที่เพิ่งเดินผ่าน)
 *      แล้วกดคลิกขวาปลูกไผ่ต่อเนื่อง ไม่ต้องหยุดเดิน
 * จบเลนแล้วก้าวข้างไปเลนถัดไป (ไม่ต้องหมุนตัว) แล้ววิ่งต่อ
 *
 * การปลูกใช้ปุ่มคลิกขวาของเกมเอง จึงมีท่าแกว่งแขนและเล็งตรงตำแหน่งจริง
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    private enum Phase { GOTO, PLANT }
    private static Phase phase = Phase.GOTO;

    // การหมุนมุมมอง: หมุนแบบ "ชะลอเข้าหาเป้า" (ease-out) ไม่กระชาก
    private static final float EASE = 0.4f;          // สัดส่วนของมุมที่เหลือที่หมุนต่อ tick (น้อย = นุ่มขึ้น/ช้าลง)
    private static final float LOOK_MAX = 20.0f;     // องศา/tick สูงสุดตอนวิ่ง
    private static final float AIM_MAX = 25.0f;      // องศา/tick สูงสุดตอนเล็งปลูก
    private static final double MIN_PLANT_DIST = 0.8; // ไม่ปลูกช่องที่ชิดตัวเกินไป (กันชนตัวผู้เล่น)
    private static final int USE_COOLDOWN = 4;       // tick ระหว่างการกดคลิกขวา (เท่าเกมปกติ)
    private static final int STUCK_TICKS = 50;

    // แกนของงาน: F = ทิศที่หันหน้า, L = ทิศซ้ายมือ (เลขจำนวนเต็ม)
    private static int fx, fz, lx, lz;
    private static float laneYaw;
    private static int aMin, aMax;      // ช่วงของเลนตามแกน F
    private static int bFirst, bStep;   // เลนแรกอยู่ที่ b ไหน และก้าวไปทางไหน
    private static int nLanes, lane;

    private static int exitWait;
    private static int stuck;
    private static double lastProgress;
    private static int useCooldown;
    private static boolean useRelease;

    // มุมที่ต้องการหมุนไป (ตั้งตอนต้น tick แล้วไปหมุนจริงตอนท้าย tick เพื่อให้กล้องสอดแทรกนุ่ม)
    private static boolean wantTurn;
    private static float wantYaw, wantPitch, wantMax;
    private static boolean endHooked;

    public static int areaOf(BlockPos a, BlockPos b) {
        return (Math.abs(a.getX() - b.getX()) + 1) * (Math.abs(a.getZ() - b.getZ()) + 1);
    }

    // พิกัดเฉพาะงาน: a = ตามทิศหน้า, b = ตามทิศซ้าย (จุดกลางช่องเป็นเลขจำนวนเต็ม)
    private static double aOf(double x, double z) { return (x - 0.5) * fx + (z - 0.5) * fz; }
    private static double bOf(double x, double z) { return (x - 0.5) * lx + (z - 0.5) * lz; }
    private static double worldX(double a, double b) { return a * fx + b * lx + 0.5; }
    private static double worldZ(double a, double b) { return a * fz + b * lz + 0.5; }
    private static int laneB() { return bFirst + lane * bStep; }

    public static void start(LocalPlayer p) {
        BlockPos pa = SurveyWand.a, pb = SurveyWand.b;
        int minX = Math.min(pa.getX(), pb.getX()), maxX = Math.max(pa.getX(), pb.getX());
        int minZ = Math.min(pa.getZ(), pb.getZ()), maxZ = Math.max(pa.getZ(), pb.getZ());

        // เลนวิ่งตามด้านที่ยาวกว่า ทิศหน้าชี้ออกจากฝั่งที่ผู้เล่นยืนอยู่
        boolean alongX = (maxX - minX) >= (maxZ - minZ);
        double cx = (minX + maxX + 1) / 2.0, cz = (minZ + maxZ + 1) / 2.0;
        if (alongX) { fx = p.getX() < cx ? 1 : -1; fz = 0; }
        else        { fz = p.getZ() < cz ? 1 : -1; fx = 0; }
        lx = fz;
        lz = -fx;
        laneYaw = (float) (Math.atan2(-fx, fz) * 180.0 / Math.PI);

        int aA = pa.getX() * fx + pa.getZ() * fz, aB = pb.getX() * fx + pb.getZ() * fz;
        int bA = pa.getX() * lx + pa.getZ() * lz, bB = pb.getX() * lx + pb.getZ() * lz;
        aMin = Math.min(aA, aB);
        aMax = Math.max(aA, aB);
        int bMin = Math.min(bA, bB), bMax = Math.max(bA, bB);

        double bp = bOf(p.getX(), p.getZ());
        if (Math.abs(bp - bMin) <= Math.abs(bp - bMax)) { bFirst = bMin; bStep = 1; }
        else { bFirst = bMax; bStep = -1; }
        nLanes = bMax - bMin + 1;
        lane = 0;

        phase = Phase.GOTO;
        exitWait = 0;
        useCooldown = 0;
        useRelease = false;
        wantTurn = false;
        resetProgress();
        if (!endHooked) {
            ClientTickEvents.END_CLIENT_TICK.register(BambooPlanter::endTick);
            endHooked = true;
        }
        active = true;
        SurveyWand.msg(p, "เริ่มวิ่งปลูก " + areaOf(pa, pb) + " ช่อง (" + nLanes
                + " เลน) /plant stop เพื่อหยุด ถือไผ่ไว้ใน hotbar");
    }

    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        wantTurn = false;
        releaseKeys(Minecraft.getInstance());
        if (announce) {
            // ปลูกครบแล้ว: ล้างมาร์คทิ้ง ไฮไลต์สีฟ้าจะได้ไม่กลับมาเมื่อขุดไผ่ไปเก็บ
            SurveyWand.a = null;
            SurveyWand.b = null;
            if (p != null) SurveyWand.msg(p, "ปลูกครบแล้ว (ล้างมาร์คแล้ว)");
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

    private static void resetProgress() {
        stuck = 0;
        lastProgress = Double.MAX_VALUE;
    }

    private static void nextLane(Minecraft mc, LocalPlayer p) {
        releaseKeys(mc);
        lane++;
        if (lane >= nLanes) {
            stop(p, true);
            return;
        }
        phase = Phase.GOTO;
        exitWait = 0;
        resetProgress();
    }

    public static void tick(Minecraft mc) {
        if (!active) return;

        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null || mc.gameMode == null
                || !level.dimension().equals(SurveyWand.dimension)) {
            active = false;
            releaseKeys(mc);
            return;
        }
        // เปิดเมนูอยู่ (เมาส์ไม่ได้ถูกล็อกในเกม) -> พัก
        if (!mc.mouseHandler.isMouseGrabbed()) {
            releaseKeys(mc);
            return;
        }
        if (!selectBamboo(p)) {
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดวิ่งปลูก");
            stop(p, false);
            return;
        }

        // ปล่อยปุ่มคลิกขวาที่กดไว้ใน tick ก่อน และนับถอยหลังคูลดาวน์
        if (useRelease) {
            mc.options.keyUse.setDown(false);
            useRelease = false;
        }
        if (useCooldown > 0) useCooldown--;

        if (phase == Phase.GOTO) gotoStart(mc, p);
        else plantBackwards(mc, p, level);
    }

    /** วิ่ง (สปรินต์) ไปจุดเริ่มเลน = ช่องก่อนถึงปลายเลน 1 ช่อง */
    private static void gotoStart(Minecraft mc, LocalPlayer p) {
        double tx = worldX(aMax - 1, laneB());
        double tz = worldZ(aMax - 1, laneB());
        double dx = tx - p.getX(), dz = tz - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist < 0.3) {
            releaseKeys(mc);
            phase = Phase.PLANT;
            exitWait = 0;
            resetProgress();
            return;
        }

        want(laneYaw, 20.0f, LOOK_MAX);
        steer(mc, p, dx, dz, 0.3, 0.3);

        if (dist > lastProgress - 0.01) stuck++; else stuck = 0;
        lastProgress = Math.min(lastProgress, dist);
        if (stuck > STUCK_TICKS) nextLane(mc, p); // ไปไม่ได้ ข้ามเลนนี้
    }

    /** เดินถอยหลังไปตามเลน ระหว่างทางมองพื้นข้างหน้าแล้วปลูกต่อเนื่อง */
    private static void plantBackwards(Minecraft mc, LocalPlayer p, ClientLevel level) {
        double a = aOf(p.getX(), p.getZ());
        double b = bOf(p.getX(), p.getZ());
        int bl = laneB();
        boolean atExit = a <= (aMin - 1) + 0.15;

        // ถอยหลังจนถึงช่องนอกปลายเลน พร้อมประคองให้อยู่กลางเลน
        double lat = bl - b;
        double rx = (atExit ? 0 : -fx * 5.0) + lx * lat;
        double rz = (atExit ? 0 : -fz * 5.0) + lz * lat;
        steer(mc, p, rx, rz, 0.3, 0.12);

        // หาช่องข้างหน้า (ช่องที่เพิ่งเดินผ่าน) ที่ยังไม่ได้ปลูกและไม่ชิดตัวเกินไป
        int pj = (int) Math.round(a);
        BlockPos target = null;
        for (int c = pj + 1; c <= Math.min(aMax, pj + 3); c++) {
            if (c < aMin) continue;
            if (c - a < MIN_PLANT_DIST) continue;
            int cx = c * fx + bl * lx;
            int cz = c * fz + bl * lz;
            BlockPos t = findPlantPos(level, cx, cz, p.blockPosition().getY());
            if (t != null) { target = t; break; }
        }

        if (target != null) {
            Vec3 aim = aimPoint(level, target);
            // เล็งจากตำแหน่งตาที่คาดว่าจะอยู่ใน tick หน้า (ชดเชยการเดินถอยหลัง) จะได้ไม่ตามหลัง
            Vec3 eye = p.getEyePosition().add(p.getDeltaMovement());
            double dx = aim.x - eye.x, dy = aim.y - eye.y, dz = aim.z - eye.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            float yaw = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
            float pitch = (float) (-(Mth.atan2(dy, horiz) * 180.0 / Math.PI));
            want(yaw, pitch, AIM_MAX);

            // กดปลูกเมื่อเส้นสายตาตกลงในช่องเป้าหมายจริงๆ
            boolean air = level.getBlockState(target).isAir();
            if (useCooldown == 0 && looksAt(p, target, air ? target.getY() : target.getY() + 0.3)) {
                mc.options.keyUse.setDown(true); // เกมจะคลิกขวาปลูกเอง (แกว่งแขนตามปกติ)
                useRelease = true;
                useCooldown = USE_COOLDOWN;
            }
        } else {
            // ไม่มีเป้า: มองไปข้างหน้าเฉียงลงเล็กน้อย
            want(laneYaw, 35.0f, AIM_MAX);
        }

        if (atExit) {
            // อยู่ที่ปลายเลนแล้ว: รออีกสักครู่ให้ปลูกช่องสุดท้ายเสร็จ แล้วไปเลนถัดไป
            exitWait++;
            if (exitWait >= 12) nextLane(mc, p);
        } else {
            if (a > lastProgress - 0.01) stuck++; else stuck = 0;
            lastProgress = Math.min(lastProgress, a);
            if (stuck > STUCK_TICKS) nextLane(mc, p);
        }
    }

    /**
     * กดปุ่มเดินให้ตัวละครเคลื่อนไปตามเวกเตอร์ (rx, rz) ในโลก โดยคิดเทียบกับทิศที่หันอยู่ตอนนี้
     * (หน้า/หลัง/ซ้าย/ขวา) จึงเดินถอยหลังหรือก้าวข้างได้โดยไม่ต้องหันตัว
     */
    private static void steer(Minecraft mc, LocalPlayer p, double rx, double rz, double fThr, double sThr) {
        double yaw = Math.toRadians(p.getYRot());
        double f = rx * -Math.sin(yaw) + rz * Math.cos(yaw);
        double s = rx * Math.cos(yaw) + rz * Math.sin(yaw);
        mc.options.keyUp.setDown(f > fThr);
        mc.options.keyDown.setDown(f < -fThr);
        mc.options.keyLeft.setDown(s > sThr);
        mc.options.keyRight.setDown(s < -sThr);
        mc.options.keySprint.setDown(f > 2.5 && Math.abs(s) < 1.0);
        mc.options.keyJump.setDown(p.horizontalCollision && p.onGround());
    }

    /** ขอหมุนมุมมองไปทางนี้ (ไปหมุนจริงตอนท้าย tick) */
    private static void want(float yaw, float pitch, float max) {
        wantYaw = yaw;
        wantPitch = pitch;
        wantMax = max;
        wantTurn = true;
    }

    /** ท้าย tick: หมุนเข้าหามุมที่ขอแบบชะลอลง กล้องจะสอดแทรกระหว่างเฟรมให้เองจึงลื่น */
    private static void endTick(Minecraft mc) {
        if (!active || !wantTurn) return;
        wantTurn = false;
        LocalPlayer p = mc.player;
        if (p == null) return;
        float dy = Mth.wrapDegrees(wantYaw - p.getYRot());
        float dp = wantPitch - p.getXRot();
        p.setYRot(p.getYRot() + ease(dy, wantMax));
        p.setXRot(Mth.clamp(p.getXRot() + ease(dp, wantMax), -90.0f, 90.0f));
    }

    private static float ease(float diff, float max) {
        if (Math.abs(diff) < 0.2f) return diff;
        return Mth.clamp(diff * EASE, -max, max);
    }

    /** เส้นสายตาปัจจุบันตัดระนาบพื้น planeY ในช่อง target หรือไม่ (เผื่อขอบช่อง 0.12) */
    private static boolean looksAt(LocalPlayer p, BlockPos target, double planeY) {
        Vec3 eye = p.getEyePosition();
        double yaw = Math.toRadians(p.getYRot());
        double pitch = Math.toRadians(p.getXRot());
        double dx = -Math.sin(yaw) * Math.cos(pitch);
        double dy = -Math.sin(pitch);
        double dz = Math.cos(yaw) * Math.cos(pitch);
        if (dy > -0.05) return false;
        double t = (planeY - eye.y) / dy;
        if (t <= 0 || t > 4.5) return false;
        double hx = eye.x + dx * t;
        double hz = eye.z + dz * t;
        double m = 0.12;
        return hx > target.getX() + m && hx < target.getX() + 1 - m
                && hz > target.getZ() + m && hz < target.getZ() + 1 - m;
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
