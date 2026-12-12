package com.example.bamboofarm;

import java.util.ArrayList;
import java.util.List;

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
 * เดินจริงทีละช่องแบบงูเลื้อย (serpentine) พอถึงช่องไหนก็ "หันหน้า/ก้มหัว" ไปมองช่องที่อยู่ข้างหลัง
 * แล้วกดปุ่มใช้ไอเทม (คลิกขวา) ด้วยเกมเองตามปกติ เหมือนผู้เล่นปลูกด้วยมือ
 * (ไม่ส่งแพ็กเก็ตวางบล็อกเอง จึงมีท่าแกว่งแขนและเล็งตรงตำแหน่งจริง)
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    private enum Phase { WALK, AIM, COOLDOWN }
    private static Phase phase = Phase.WALK;

    private static final double ARRIVE_DIST = 0.35;
    private static final int STUCK_TICKS = 40;
    private static final float WALK_TURN = 60.0f;   // องศา/tick ตอนเดิน
    private static final float AIM_TURN = 25.0f;    // องศา/tick ตอนหันไปปลูก (เห็นการหันชัด)
    private static final float AIM_TOLERANCE = 2.0f;

    private static final List<BlockPos> path = new ArrayList<>(); // ช่องที่จะปลูก (y ไม่ใช้)
    private static BlockPos exitCell;                             // ช่องนอกพื้นที่ ไว้ก้าวออกไปปลูกช่องสุดท้าย
    private static int idx;                                       // waypoint ปัจจุบัน
    private static int stuck;
    private static double lastDist;

    private static Vec3 aimVec;
    private static int aimTicks;
    private static int alignedTicks;
    private static int cooldown;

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

        BlockPos last = path.get(path.size() - 1);
        int dx = 1, dz = 0;
        if (path.size() > 1) {
            BlockPos prev = path.get(path.size() - 2);
            dx = Integer.signum(last.getX() - prev.getX());
            dz = Integer.signum(last.getZ() - prev.getZ());
        }
        exitCell = new BlockPos(last.getX() + dx, 0, last.getZ() + dz);

        idx = 0;
        resetWalk();
        phase = Phase.WALK;
        active = true;
        SurveyWand.msg(p, "เริ่มเดินปลูก " + path.size() + " ช่อง (/plant stop เพื่อหยุด) ถือไผ่ไว้ใน hotbar");
    }

    public static void stop(LocalPlayer p, boolean announce) {
        active = false;
        releaseKeys(Minecraft.getInstance());
        if (announce && p != null) SurveyWand.msg(p, "ปลูกครบแล้ว");
    }

    private static void releaseKeys(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyUse.setDown(false);
    }

    private static void resetWalk() {
        stuck = 0;
        lastDist = Double.MAX_VALUE;
    }

    private static BlockPos waypoint(int i) {
        return i < path.size() ? path.get(i) : exitCell;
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
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดเดินปลูก");
            stop(p, false);
            return;
        }

        if (idx > path.size()) {
            stop(p, true);
            return;
        }

        switch (phase) {
            case WALK -> walk(mc, p, level);
            case AIM -> aim(mc, p);
            case COOLDOWN -> {
                mc.options.keyUse.setDown(false);
                if (--cooldown <= 0) {
                    idx++;
                    resetWalk();
                    phase = Phase.WALK;
                }
            }
        }
    }

    private static void walk(Minecraft mc, LocalPlayer p, ClientLevel level) {
        BlockPos wp = waypoint(idx);
        double dx = wp.getX() + 0.5 - p.getX();
        double dz = wp.getZ() + 0.5 - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist < ARRIVE_DIST) {
            arrive(mc, p, level);
            return;
        }

        float yaw = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float err = error(p, yaw, 20.0f);
        turn(p, yaw, 20.0f, WALK_TURN);
        // หันเกือบตรงทางแล้วค่อยเดินหน้า
        mc.options.keyUp.setDown(err < 45.0f);
        mc.options.keyJump.setDown(p.horizontalCollision && p.onGround());

        if (dist > lastDist - 0.01) stuck++; else stuck = 0;
        lastDist = Math.min(lastDist, dist);
        if (stuck > STUCK_TICKS) {
            arrive(mc, p, level); // ติด: ข้าม waypoint นี้ (ยังพยายามปลูกช่องก่อนหน้า)
        }
    }

    /** ถึง waypoint แล้ว: หยุดเดิน แล้วเริ่มหันไปมองช่องก่อนหน้าเพื่อปลูก */
    private static void arrive(Minecraft mc, LocalPlayer p, ClientLevel level) {
        releaseKeys(mc);
        resetWalk();
        if (idx >= 1) {
            BlockPos cell = path.get(idx - 1);
            BlockPos target = findPlantPos(level, cell.getX(), cell.getZ(), p.blockPosition().getY());
            if (target != null) {
                aimVec = aimPoint(level, target);
                aimTicks = 0;
                alignedTicks = 0;
                phase = Phase.AIM;
                return;
            }
        }
        idx++;
    }

    private static void aim(Minecraft mc, LocalPlayer p) {
        Vec3 eye = p.getEyePosition();
        double dx = aimVec.x - eye.x;
        double dy = aimVec.y - eye.y;
        double dz = aimVec.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Mth.atan2(dy, horiz) * 180.0 / Math.PI));

        turn(p, yaw, pitch, AIM_TURN);
        aimTicks++;

        if (error(p, yaw, pitch) < AIM_TOLERANCE) alignedTicks++; else alignedTicks = 0;

        if (alignedTicks >= 3) {
            // กดปุ่มใช้ไอเทม 1 tick ให้เกมวางไผ่เอง (มีท่าแกว่งแขน)
            mc.options.keyUse.setDown(true);
            cooldown = 4;
            phase = Phase.COOLDOWN;
        } else if (aimTicks > 60) {
            idx++;
            resetWalk();
            phase = Phase.WALK;
        }
    }

    /** หมุนมุมมองเข้าหาเป้าหมายทีละ step องศา */
    private static void turn(LocalPlayer p, float yaw, float pitch, float step) {
        float dy = Mth.wrapDegrees(yaw - p.getYRot());
        float dp = pitch - p.getXRot();
        p.setYRot(p.getYRot() + Mth.clamp(dy, -step, step));
        p.setXRot(Mth.clamp(p.getXRot() + Mth.clamp(dp, -step, step), -90.0f, 90.0f));
    }

    private static float error(LocalPlayer p, float yaw, float pitch) {
        return Math.max(Math.abs(Mth.wrapDegrees(yaw - p.getYRot())), Math.abs(pitch - p.getXRot()));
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
