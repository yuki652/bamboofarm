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
 * วิ่งปลูกไผ่ทีละต้นตามลำดับแบบงูเลื้อย (การเคลื่อนไหวเหมือน jar e106ab):
 *  - วิ่งตามช่องถัดไปที่จะปลูกอย่างต่อเนื่อง หัวหมุนนุ่มๆ ไปมองช่องนั้นจริง
 *  - เข้าใกล้ช่องจนลำแสงเล็งไม่เฉี่ยวต้นอื่น แล้วกดคลิกขวาของเกมเอง (มีท่าแกว่งแขน)
 *  - กดปลูกเฉพาะตอน crosshair ชี้ช่องเป้าหมายจริง ถ้าถูกบังนานเกินไปจะวางตรงๆ แทน (กันค้าง)
 *
 * ระบบรอบๆ เหมือนเวอร์ชันล่าสุด:
 *  - นับ % ความคืบหน้า (progress / areaA / areaB) ให้หลอดใน HUD อ่าน
 *  - ย่อหน้าต่างได้: ปิด pauseOnLostFocus ระหว่างปลูก และวางตรงๆ เมื่อหน้าต่างไม่ active
 *  - ปลูกครบแล้วล้างมาร์ค A/B
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    /** ความคืบหน้าการปลูก 0..1 (ให้หลอด % ใน HUD อ่าน) */
    public static float progress;
    /** พื้นที่ (มาร์ค A/B) ที่ progress นี้เป็นของ */
    public static BlockPos areaA;
    public static BlockPos areaB;

    // ---- การหมุนหัวแบบนุ่ม (ค่าเดียวกับ jar e106ab) ----
    private static final float YAW_GAIN = 0.28f;
    private static final float YAW_MAX = 12.0f;        // องศา/tick สูงสุดซ้าย-ขวา
    private static final float YAW_ACCEL = 2.5f;
    private static final float PITCH_GAIN = 0.22f;
    private static final float PITCH_MAX = 6.0f;
    private static final float PITCH_ACCEL = 1.2f;

    // ---- การวิ่งและการปลูก (ระยะวาง/ความไว ปรับตามระดับความเร็วใน PlantSpeed) ----
    private static final double WALK_STOP_DIST = 0.9;  // เข้าใกล้ช่องเท่านี้แล้วปล่อยปุ่มเดิน
    private static final int STUCK_TICKS = 40;         // ไม่ขยับกี่ tick ถือว่าติด
    private static final int TARGET_TIMEOUT = 160;     // ช่องเดียวไม่คืบหน้าเกินนี้ให้ข้าม
    private static final int MAX_PASSES = 2;           // วนตรวจรอบสุดท้ายเพื่อซ่อมช่องที่พลาด

    // ---- ส่วนเสริมของระบบล่าสุด ----
    private static final double BLIND_HORIZ = 2.4;     // หน้าต่างไม่ active: วางตรงๆ ที่ระยะนี้
    private static final double REACH = 4.4;           // ระยะตาถึงผิวพื้นสูงสุดตอนวางตรงๆ
    private static final int MAX_ATTEMPTS = 3;

    private static final List<BlockPos> path = new ArrayList<>(); // ลำดับช่องแบบงูเลื้อย (y ไม่ใช้)
    private static final Map<Long, Integer> attempts = new HashMap<>();

    private static int cursor;
    private static int pass;
    private static int t;
    private static int stuck;
    private static int cursorTicks;
    private static int lastCursor;
    private static int missTicks;
    private static int directCooldown;
    private static Vec3 lastPos;
    private static float yawVel;
    private static float pitchVel;
    private static boolean savedPauseOnLostFocus;
    private static boolean pauseOverridden;
    private static int areaY;            // ความสูงของพื้นที่ (จากมาร์ค A)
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
        attempts.clear();

        // นับช่องเป้าหมายทั้งหมด (ช่องที่ปลูกได้ หรือปลูกไว้แล้ว) เพื่อคิดเป็น %
        areaA = a;
        areaB = b;
        areaY = a.getY();
        progress = 0f;
        eligible = new boolean[path.size()];
        eligibleCount = 0;
        ClientLevel lvl = mc.level;
        int startY = levelY(p);
        for (int i = 0; i < path.size(); i++) {
            BlockPos c = path.get(i);
            boolean ok = lvl == null || !lvl.hasChunkAt(c)
                    || isPlanted(lvl, c.getX(), c.getZ(), startY)
                    || findPlantPos(lvl, c.getX(), c.getZ(), startY) != null;
            eligible[i] = ok;
            if (ok) eligibleCount++;
        }

        cursor = 0;
        pass = 0;
        lastCursor = -1;
        cursorTicks = 0;
        missTicks = 0;
        directCooldown = 0;
        t = 0;
        yawVel = 0;
        pitchVel = 0;
        resetMotion();

        // กันเกมเปิดเมนูพัก (pause) อัตโนมัติเวลาหน้าต่างไม่ได้โฟกัส/ถูกย่อ
        if (!pauseOverridden) {
            savedPauseOnLostFocus = mc.options.pauseOnLostFocus;
            pauseOverridden = true;
        }
        mc.options.pauseOnLostFocus = false;

        active = true;
        SurveyWand.msg(p, "เริ่มวิ่งปลูก " + path.size() + " ช่อง (/plant stop เพื่อหยุด) ถือไผ่ไว้ใน hotbar");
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
            // ไผ่หมดพอดีตอนปลูกเสร็จ (ต้องอยู่ที่พื้นที่จริงๆ ถึงจะนับว่าเสร็จและล้างมาร์ค)
            if (nearArea(p) && !anyLeft(level, levelY(p))) {
                stop(p, true);
                return;
            }
            if (AutoStock.enabled) { // เปิด auto stock -> ไปเติมไผ่แล้วกลับมาปลูกต่อ (เก็บมาร์คไว้)
                stop(p, false);
                AutoStock.begin(p);
                return;
            }
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดปลูก (/auto stock หรือกด N เพื่อเติมไผ่อัตโนมัติ)");
            stop(p, false);
            return;
        }

        t++;
        int refY = levelY(p);
        if (t == 1 || t % 10 == 0) updateProgress(level, refY);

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
        }

        if (spot == null) { // จบเส้นทาง -> ตรวจซ่อมช่องที่พลาด
            if (pass < MAX_PASSES && anyLeft(level, refY)) {
                pass++;
                cursor = 0;
                resetMotion();
                return;
            }
            if (!nearArea(p)) { // ไม่ได้อยู่ที่พื้นที่ปลูก (เช่น ยังวาร์ปกลับไม่เสร็จ) -> ห้ามนับว่าเสร็จ ห้ามล้างมาร์ค
                SurveyWand.msg(p, "ตอนนี้คุณไม่ได้อยู่ใกล้พื้นที่ปลูก หยุดไว้ก่อน (มาร์คยังอยู่)");
                stop(p, false);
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
            attempts.merge(spot.asLong(), 1, Integer::sum);
            cursor++;
            resetMotion();
            releaseKeys(mc);
            return;
        }

        // 2) เล็ง: ค่อยๆ หันไปที่ช่องเป้าหมาย
        Vec3 aim = aimPoint(level, spot);
        Vec3 eye = p.getEyePosition();
        double dx = aim.x - eye.x;
        double dy = aim.y - eye.y;
        double dz = aim.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);

        // ใกล้จนมุม yaw ไม่นิ่ง -> คง yaw เดิมไว้ ไม่ให้หัวสะบัด
        float yaw = horiz < 0.4 ? p.getYRot()
                : (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Mth.atan2(dy, horiz) * 180.0 / Math.PI));
        turn(p, yaw, pitch);

        float yawErr = Math.abs(Mth.wrapDegrees(yaw - p.getYRot()));
        float pitchErr = Math.abs(pitch - p.getXRot());

        // 3) วิ่ง: เข้าหาช่องเป้าหมายจนถึงระยะที่วางได้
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

        // 4) ปลูก: ระดับ 1-3 กดคลิกขวาของเกมเอง (ตอน crosshair ชี้ช่องจริง) / ระดับ 4-5 วางตรงๆ เลยเพื่อความไว
        Vec3 hit = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        boolean windowActive = mc.isWindowActive();
        double placeDist = PlantSpeed.placeDist();
        float tol = PlantSpeed.alignTol();
        boolean aligned = yawErr < tol && pitchErr < tol;
        boolean inPosition = horiz <= placeDist && aligned;
        boolean direct = !windowActive || PlantSpeed.preferDirect();
        boolean canPlace = !direct && inPosition && hitMatches(mc, spot);
        mc.options.keyUse.setDown(canPlace);

        if (directCooldown > 0) directCooldown--;
        if (direct) {
            // หน้าต่างถูกย่อ (crosshair ไม่อัปเดต) หรือเปิดโหมดเร็ว -> วางตรงๆ
            double range = windowActive ? placeDist : BLIND_HORIZ;
            if (horiz <= range && eye.distanceTo(hit) <= REACH && (!windowActive || aligned)) {
                directPlace(mc, p, spot, hit);
            }
        } else if (canPlace) {
            missTicks = 0;
        } else if (inPosition && ++missTicks >= PlantSpeed.missTicks()) {
            // crosshair โดนอย่างอื่นบังนานเกินไป -> วางตรงๆ กันค้าง
            directPlace(mc, p, spot, hit);
            missTicks = 0;
        }
    }

    /** วางตรงๆ ที่ผิวบนของพื้นใต้ช่องเป้าหมาย (ตัวสำรอง) */
    private static void directPlace(Minecraft mc, LocalPlayer p, BlockPos spot, Vec3 hit) {
        if (directCooldown > 0) return;
        BlockHitResult result = new BlockHitResult(hit, Direction.UP, spot.below(), false);
        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, result);
        attempts.merge(spot.asLong(), 1, Integer::sum);
        directCooldown = PlantSpeed.directDelay();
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

    // ------------------------------------------------------------ ตำแหน่งอ้างอิง

    /**
     * ความสูงที่ใช้หาช่อง: ถ้าผู้เล่นอยู่ใกล้ระดับของพื้นที่ใช้ความสูงผู้เล่น (ตามเนิน)
     * แต่ถ้าอยู่คนละระดับ (เช่น ยืนอยู่ที่ stock) ใช้ความสูงของมาร์คแทน
     * เพื่อไม่ให้คิดว่า "ไม่มีช่องให้ปลูก" แล้วล้างมาร์ค
     */
    private static int levelY(LocalPlayer p) {
        int py = p.blockPosition().getY();
        return Math.abs(py - areaY) <= 3 ? py : areaY;
    }

    /** ผู้เล่นอยู่ใกล้พื้นที่ที่มาร์คไว้หรือไม่ (ขอบเขตพื้นที่ขยายออก 20 บล็อก) */
    private static boolean nearArea(LocalPlayer p) {
        BlockPos a = areaA, b = areaB;
        if (a == null || b == null) return true;
        double minX = Math.min(a.getX(), b.getX()) - 20, maxX = Math.max(a.getX(), b.getX()) + 21;
        double minZ = Math.min(a.getZ(), b.getZ()) - 20, maxZ = Math.max(a.getZ(), b.getZ()) + 21;
        return p.getX() >= minX && p.getX() <= maxX
                && p.getZ() >= minZ && p.getZ() <= maxZ
                && Math.abs(p.getY() - areaY) <= 12;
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

    // ------------------------------------------------------------ เครื่องมือ

    /**
     * หมุนมุมมองเข้าหาเป้าหมายแบบนุ่ม: ความเร็วหมุนแปรตามระยะที่เหลือ
     * และเปลี่ยนความเร็วได้ทีละนิดเท่านั้น จึงไม่สะบัด
     */
    private static void turn(LocalPlayer p, float yaw, float pitch) {
        float dyaw = Mth.wrapDegrees(yaw - p.getYRot());
        float dpitch = pitch - p.getXRot();

        // ยิ่งระดับความเร็วสูง หัวยิ่งหมุนไว (คุมแรงเร่งให้เบรกทัน ไม่เลยเป้า)
        float m = PlantSpeed.turnMul();
        float yg = Math.min(0.6f, YAW_GAIN * m);
        float yMax = YAW_MAX * m;
        float yAcc = Math.max(YAW_ACCEL * m, yMax * yg * 0.6f);
        float pg = Math.min(0.6f, PITCH_GAIN * m);
        float pMax = PITCH_MAX * m;
        float pAcc = Math.max(PITCH_ACCEL * m, pMax * pg * 0.6f);
        yawVel = approach(yawVel, Mth.clamp(dyaw * yg, -yMax, yMax), yAcc);
        pitchVel = approach(pitchVel, Mth.clamp(dpitch * pg, -pMax, pMax), pAcc);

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
