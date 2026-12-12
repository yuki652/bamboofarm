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
 * วิ่งปลูกไปข้างหน้าแบบปกติ ไม่ถอยหลัง ไม่ส่ายหัว
 *
 * แต่ละเลน (แถว) ผู้เล่นหันหน้าไปตามเลนและเดินไปข้างหน้า ก้มมุมมองคงที่มองพื้นข้างหน้าประมาณ 2 ช่อง
 * ช่องไหนที่เส้นสายตาตกลงไปและยังไม่ได้ปลูกจะกดคลิกขวาปลูก (ใช้ปุ่มคลิกขวาของเกมเอง มีท่าแกว่งแขน)
 * ต้นไผ่ที่เพิ่งปลูกยังเป็น "หน่อไผ่" ที่ไม่มีการชน เดินทับไปได้
 * จบเลนแล้วเลี้ยวไปเลนถัดไปแบบวนกลับ (งูเลื้อย)
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    private enum Phase { GOTO, PLANT }
    private static Phase phase = Phase.GOTO;

    private static final float EASE = 0.3f;           // หมุนมุมมองแบบชะลอเข้าหาเป้า (น้อย = นุ่มขึ้น)
    private static final float LOOK_MAX = 20.0f;      // องศา/tick สูงสุด
    private static final float PLANT_PITCH = 40.0f;   // ก้มกี่องศาตอนปลูก (40 = มองพื้นข้างหน้าราว 2 ช่อง)
    private static final float TRAVEL_PITCH = 15.0f;  // ก้มกี่องศาตอนวิ่งไปจุดเริ่มเลน
    private static final int USE_COOLDOWN = 4;        // tick ระหว่างการกดคลิกขวา (เท่าเกมปกติ)
    private static final int PACE_EVERY = 5;          // ปล่อยปุ่มเดินหน้า 1 ใน N tick เพื่อให้ปลูกทันทุกช่อง
    private static final int STUCK_TICKS = 50;

    // แกนของงาน: F = ทิศหน้า, L = ทิศซ้าย (เลขจำนวนเต็ม)
    private static int fx, fz, lx, lz;
    private static float baseYaw;       // yaw เมื่อหันตามทิศ F
    private static int aMin, aMax;      // ช่วงของเลนตามแกน F
    private static int bFirst, bStep;   // เลนแรกอยู่ที่ b ไหน และก้าวไปทางไหน
    private static int nLanes, lane;
    private static int dir = 1;         // ทิศวิ่งของเลนนี้ตามแกน F: +1 หรือ -1 (สลับทุกเลน)

    private static int stuck;
    private static double lastProgress;
    private static int useCooldown;
    private static boolean useRelease;
    private static int paceTick;

    // มุมที่ต้องการหมุนไป (ตั้งตอนต้น tick แล้วหมุนจริงตอนท้าย tick เพื่อให้กล้องสอดแทรกนุ่ม)
    private static boolean wantTurn;
    private static float wantYaw, wantPitch, wantMax;
    private static boolean endHooked;

    public static int areaOf(BlockPos a, BlockPos b) {
        return (Math.abs(a.getX() - b.getX()) + 1) * (Math.abs(a.getZ() - b.getZ()) + 1);
    }

    // พิกัดเฉพาะงาน: a = ตามทิศ F, b = ตามทิศซ้าย (จุดกลางช่องเป็นเลขจำนวนเต็ม)
    private static double aOf(double x, double z) { return (x - 0.5) * fx + (z - 0.5) * fz; }
    private static double bOf(double x, double z) { return (x - 0.5) * lx + (z - 0.5) * lz; }
    private static double worldX(double a, double b) { return a * fx + b * lx + 0.5; }
    private static double worldZ(double a, double b) { return a * fz + b * lz + 0.5; }
    private static int laneB() { return bFirst + lane * bStep; }
    private static float laneYaw() { return dir > 0 ? baseYaw : baseYaw + 180.0f; }
    /** จุดเริ่มเลน: ห่างจากขอบพื้นที่ 2 ช่อง เพื่อให้เส้นสายตาตกที่ช่องแรกพอดี */
    private static double startA() { return dir > 0 ? aMin - 2 : aMax + 2; }

    public static void start(LocalPlayer p) {
        BlockPos pa = SurveyWand.a, pb = SurveyWand.b;
        int minX = Math.min(pa.getX(), pb.getX()), maxX = Math.max(pa.getX(), pb.getX());
        int minZ = Math.min(pa.getZ(), pb.getZ()), maxZ = Math.max(pa.getZ(), pb.getZ());

        // เลนวิ่งตามด้านที่ยาวกว่า ทิศ F ชี้ออกจากฝั่งที่ผู้เล่นยืนอยู่
        boolean alongX = (maxX - minX) >= (maxZ - minZ);
        double cx = (minX + maxX + 1) / 2.0, cz = (minZ + maxZ + 1) / 2.0;
        if (alongX) { fx = p.getX() < cx ? 1 : -1; fz = 0; }
        else        { fz = p.getZ() < cz ? 1 : -1; fx = 0; }
        lx = fz;
        lz = -fx;
        baseYaw = (float) (Math.atan2(-fx, fz) * 180.0 / Math.PI);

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
        dir = 1;

        phase = Phase.GOTO;
        useCooldown = 0;
        useRelease = false;
        wantTurn = false;
        paceTick = 0;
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
        dir = -dir;
        phase = Phase.GOTO;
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
        else plantForward(mc, p, level);
    }

    /** วิ่งไปจุดเริ่มเลน (สปรินต์ได้) พอใกล้ถึงจะหันไปทางที่จะวิ่งปลูก */
    private static void gotoStart(Minecraft mc, LocalPlayer p) {
        double tx = worldX(startA(), laneB());
        double tz = worldZ(startA(), laneB());
        double dx = tx - p.getX(), dz = tz - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist < 0.3) {
            releaseKeys(mc);
            phase = Phase.PLANT;
            paceTick = 0;
            resetProgress();
            return;
        }

        float yawToTarget = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        want(dist < 2.0 ? laneYaw() : yawToTarget, TRAVEL_PITCH, LOOK_MAX);
        steer(mc, p, dx, dz, 0.3, 0.3, true);

        if (dist > lastProgress - 0.01) stuck++; else stuck = 0;
        lastProgress = Math.min(lastProgress, dist);
        if (stuck > STUCK_TICKS) nextLane(mc, p); // ไปไม่ได้ ข้ามเลนนี้
    }

    /** เดินไปข้างหน้าตามเลน มุมมองคงที่ ช่องไหนอยู่ใต้เส้นสายตาและยังไม่ปลูกก็คลิกปลูก */
    private static void plantForward(Minecraft mc, LocalPlayer p, ClientLevel level) {
        double a = aOf(p.getX(), p.getZ());
        double b = bOf(p.getX(), p.getZ());
        int bl = laneB();

        want(laneYaw(), PLANT_PITCH, LOOK_MAX);

        // รอให้หันเข้าทิศเลนก่อนค่อยเดิน
        float yawErr = Math.abs(Mth.wrapDegrees(laneYaw() - p.getYRot()));
        float pitchErr = Math.abs(PLANT_PITCH - p.getXRot());
        if (yawErr > 8.0f) {
            releaseMovement(mc);
            return;
        }

        // เดินไปข้างหน้า พร้อมประคองให้อยู่กลางเลน (ก้าวข้างเล็กน้อยเมื่อเริ่มเบี้ยว)
        double lat = bl - b;
        double rx = dir * fx * 5.0 + lx * lat;
        double rz = dir * fz * 5.0 + lz * lat;
        steer(mc, p, rx, rz, 0.3, 0.12, false);
        // ปล่อยปุ่มเดินหน้า 1 ใน N tick ให้ความเร็วพอดีกับจังหวะคลิกขวาของเกม
        if (paceTick++ % PACE_EVERY == PACE_EVERY - 1) mc.options.keyUp.setDown(false);

        // ช่องที่เส้นสายตาตกลงไป
        if (useCooldown == 0 && pitchErr < 6.0f) {
            BlockPos cell = crosshairCell(p);
            if (cell != null) {
                double ca = aOf(cell.getX() + 0.5, cell.getZ() + 0.5);
                double cb = bOf(cell.getX() + 0.5, cell.getZ() + 0.5);
                boolean inLane = Math.round(cb) == bl && Math.round(ca) >= aMin && Math.round(ca) <= aMax;
                if (inLane && findPlantPos(level, cell.getX(), cell.getZ(), p.blockPosition().getY()) != null) {
                    mc.options.keyUse.setDown(true); // เกมจะคลิกขวาปลูกเอง (แกว่งแขนตามปกติ)
                    useRelease = true;
                    useCooldown = USE_COOLDOWN;
                }
            }
        }

        // จบเลนเมื่อเดินถึงท้ายเลน (ช่องสุดท้ายถูกปลูกไปตั้งแต่ตอนเส้นสายตาตกที่มันแล้ว)
        boolean done = dir > 0 ? a >= aMax - 0.3 : a <= aMin + 0.3;
        if (done) {
            nextLane(mc, p);
            return;
        }
        double progress = -a * dir;
        if (progress > lastProgress - 0.01) stuck++; else stuck = 0;
        lastProgress = Math.min(lastProgress, progress);
        if (stuck > STUCK_TICKS) nextLane(mc, p);
    }

    private static void releaseMovement(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
    }

    /**
     * กดปุ่มเดินให้ตัวละครเคลื่อนไปตามเวกเตอร์ (rx, rz) ในโลก โดยคิดเทียบกับทิศที่หันอยู่ตอนนี้
     * (หน้า/หลัง/ซ้าย/ขวา)
     */
    private static void steer(Minecraft mc, LocalPlayer p, double rx, double rz,
                              double fThr, double sThr, boolean allowSprint) {
        double yaw = Math.toRadians(p.getYRot());
        double f = rx * -Math.sin(yaw) + rz * Math.cos(yaw);
        double s = rx * Math.cos(yaw) + rz * Math.sin(yaw);
        mc.options.keyUp.setDown(f > fThr);
        mc.options.keyDown.setDown(f < -fThr);
        mc.options.keyLeft.setDown(s > sThr);
        mc.options.keyRight.setDown(s < -sThr);
        mc.options.keySprint.setDown(allowSprint && f > 2.5 && Math.abs(s) < 1.0);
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

    /** ช่องที่เส้นสายตาปัจจุบันตกลงบนพื้น (ระนาบระดับเท้า) คืน null ถ้าไม่ตกบนพื้นในระยะ */
    private static BlockPos crosshairCell(LocalPlayer p) {
        Vec3 eye = p.getEyePosition();
        double yaw = Math.toRadians(p.getYRot());
        double pitch = Math.toRadians(p.getXRot());
        double dx = -Math.sin(yaw) * Math.cos(pitch);
        double dy = -Math.sin(pitch);
        double dz = Math.cos(yaw) * Math.cos(pitch);
        if (dy > -0.05) return null;
        double t = (p.getY() - eye.y) / dy;
        if (t <= 0 || t > 5.0) return null;
        double hx = eye.x + dx * t;
        double hz = eye.z + dz * t;
        return new BlockPos(Mth.floor(hx), Mth.floor(p.getY()), Mth.floor(hz));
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
