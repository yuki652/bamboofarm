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
import net.minecraft.world.phys.Vec3;

/**
 * เดินจริงทีละช่องแบบงูเลื้อย (serpentine) แล้วคลิกขวาปลูกไผ่ "ช่องที่เพิ่งเดินผ่าน"
 * (ปลูกช่องที่อยู่ข้างหลัง เพื่อไม่ให้ไผ่ชนตัวผู้เล่น)
 */
public final class BambooPlanter {
    private BambooPlanter() {}

    public static boolean active;

    private static final double ARRIVE_DIST = 0.35;
    private static final int STUCK_TICKS = 40;

    private static final List<BlockPos> path = new ArrayList<>(); // ช่องที่จะปลูก (y ไม่ใช้)
    private static BlockPos exitCell;                             // ช่องนอกพื้นที่ ไว้ก้าวออกไปปลูกช่องสุดท้าย
    private static int idx;                                       // waypoint ปัจจุบัน
    private static int stuck;
    private static double lastDist;

    public static int areaOf(BlockPos a, BlockPos b) {
        return (Math.abs(a.getX() - b.getX()) + 1) * (Math.abs(a.getZ() - b.getZ()) + 1);
    }

    public static void start(LocalPlayer p) {
        BlockPos a = SurveyWand.a, b = SurveyWand.b;
        int minX = Math.min(a.getX(), b.getX()), maxX = Math.max(a.getX(), b.getX());
        int minZ = Math.min(a.getZ(), b.getZ()), maxZ = Math.max(a.getZ(), b.getZ());

        // เริ่มจากมุมที่ใกล้ผู้เล่น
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

        // ช่องทางออก: ต่อจากทิศที่เดินล่าสุด (อยู่นอกพื้นที่)
        BlockPos last = path.get(path.size() - 1);
        int dx = 1, dz = 0;
        if (path.size() > 1) {
            BlockPos prev = path.get(path.size() - 2);
            dx = Integer.signum(last.getX() - prev.getX());
            dz = Integer.signum(last.getZ() - prev.getZ());
        }
        exitCell = new BlockPos(last.getX() + dx, 0, last.getZ() + dz);

        idx = 0;
        stuck = 0;
        lastDist = Double.MAX_VALUE;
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
    }

    /** จำนวน waypoint = ช่องที่ปลูก + ช่องทางออก 1 ช่อง */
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
        // เปิดเมนูอยู่ -> พักการเดิน
        if (mc.screen != null) {
            releaseKeys(mc);
            return;
        }

        if (!selectBamboo(p)) {
            SurveyWand.msg(p, "ไม่มีไผ่ใน hotbar แล้ว หยุดเดินปลูก");
            stop(p, false);
            return;
        }

        // เดินครบทุก waypoint แล้ว
        if (idx > path.size()) {
            plant(mc, path.get(path.size() - 1)); // เผื่อช่องสุดท้ายยังไม่ได้ปลูก
            stop(p, true);
            return;
        }

        BlockPos wp = waypoint(idx);
        double tx = wp.getX() + 0.5, tz = wp.getZ() + 0.5;
        double dx = tx - p.getX(), dz = tz - p.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist < ARRIVE_DIST) {
            // ถึงแล้ว: ปลูกช่องก่อนหน้า (ที่อยู่ข้างหลัง)
            if (idx >= 1) plant(mc, path.get(idx - 1));
            idx++;
            stuck = 0;
            lastDist = Double.MAX_VALUE;
            return;
        }

        // หันไปทางเป้าหมายแล้วเดินหน้า
        float yaw = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        p.setYRot(yaw);
        p.setXRot(30.0f);
        mc.options.keyUp.setDown(true);
        // ชนขอบ 1 บล็อกให้กระโดดข้าม
        mc.options.keyJump.setDown(p.horizontalCollision && p.onGround());

        // ตรวจว่าติด
        if (dist > lastDist - 0.01) stuck++; else stuck = 0;
        lastDist = Math.min(lastDist, dist);
        if (stuck > STUCK_TICKS) {
            if (idx >= 1) plant(mc, path.get(idx - 1));
            idx++; // ข้าม waypoint นี้
            stuck = 0;
            lastDist = Double.MAX_VALUE;
        }
    }

    /** เลือกช่อง hotbar ที่มีไผ่ คืน false ถ้าไม่มี */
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

    /** คลิกขวาที่ผิวบนของพื้นในช่อง cell เพื่อปลูกไผ่ */
    private static void plant(Minecraft mc, BlockPos cell) {
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null || mc.gameMode == null) return;

        int refY = p.blockPosition().getY();
        BlockPos target = findPlantPos(level, cell.getX(), cell.getZ(), refY);
        if (target == null) return;

        BlockPos ground = target.below();
        Vec3 hitPos = new Vec3(ground.getX() + 0.5, ground.getY() + 1.0, ground.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitPos, Direction.UP, ground, false);

        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
        p.swing(InteractionHand.MAIN_HAND);
    }

    /** หาตำแหน่งที่ปลูกได้ในคอลัมน์ (x,z) ใกล้ความสูงของผู้เล่น คืน null ถ้าปลูกแล้ว/ปลูกไม่ได้ */
    private static BlockPos findPlantPos(ClientLevel level, int x, int z, int refY) {
        int[] offsets = {0, 1, -1, 2, -2};
        for (int dy : offsets) {
            BlockPos pos = new BlockPos(x, refY + dy, z);
            BlockState st = level.getBlockState(pos);
            if (st.is(Blocks.BAMBOO) || st.is(Blocks.BAMBOO_SAPLING)) return null; // ปลูกแล้ว
            if (st.canBeReplaced()
                    && level.getBlockState(pos.below()).is(BlockTags.BAMBOO_PLANTABLE_ON)) {
                return pos;
            }
        }
        return null;
    }
}
