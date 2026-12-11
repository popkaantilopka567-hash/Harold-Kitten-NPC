package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Работа Гарольда (навыки "Добытчик" и "Копатель"): ищет нужные блоки рядом, подходит,
 * ломает их с трещинами и звуком (с инструментом из сумки, если он есть), складывает добычу
 * и потом приносит всё тебе.
 */
public class WorkJob {
    public enum Kind {
        WOOD("брёвен"), DIRT("земли"), SAND("песка"), GRAVEL("гравия"), CLAY("глины"), STONE("камня"),
        ORE("руды"), FLOWERS("цветов"), ITEMS("вещей");

        public final String gen;

        Kind(String gen) {
            this.gen = gen;
        }

        public boolean needsPickaxe() {
            return this == STONE || this == ORE;
        }
    }

    private static final Random RNG = new Random();

    public final Kind kind;
    public final String oreFilter;   // "iron", "diamond"... или null — любая руда
    public final boolean auto;       // сам решил покопать (Копатель в шахте)
    public final int want;
    public int got;
    public final List<ItemStack> haul = new ArrayList<>();
    private final Set<BlockPos> blacklist = new HashSet<>();
    private final BlockPos origin;

    private BlockPos target;
    private ItemEntity itemTarget;
    private int approachTicks, breakTicks, breakNeeded, emptyScans, totalTicks, repathCd;
    private ItemStack tool = ItemStack.EMPTY;
    private boolean toolFromBag;
    public boolean toolBroke;
    public int rejectedByTool;

    public WorkJob(Kind kind, String oreFilter, int want, boolean auto, BlockPos origin) {
        this.kind = kind;
        this.oreFilter = oreFilter;
        this.want = want;
        this.auto = auto;
        this.origin = origin;
    }

    // =====================================================================
    /** Взять подходящий инструмент в лапу. false — нужна кирка, а её нет. */
    public boolean equipTool(HaroldEntity h) {
        HaroldBrain b = h.brain;
        Class<?> want = switch (kind) {
            case WOOD -> AxeItem.class;
            case DIRT, SAND, GRAVEL, CLAY -> ShovelItem.class;
            case STONE, ORE -> PickaxeItem.class;
            default -> null;
        };
        if (want == null) return true;
        if (want.isInstance(b.weapon.getItem())) {
            tool = b.weapon;
            toolFromBag = false;
        } else {
            int best = -1;
            float bestSpeed = -1;
            for (int i = 0; i < b.bag.size(); i++) {
                ItemStack st = b.bag.get(i);
                if (want.isInstance(st.getItem())) {
                    float sp = st.getItem() instanceof TieredItem t ? t.getTier().getSpeed() : 1;
                    if (sp > bestSpeed) {
                        bestSpeed = sp;
                        best = i;
                    }
                }
            }
            if (best >= 0) {
                tool = b.bag.remove(best);
                toolFromBag = true;
            }
        }
        if (tool.isEmpty() && kind.needsPickaxe()) return false;
        h.setItemSlot(EquipmentSlot.MAINHAND, tool.isEmpty() ? ItemStack.EMPTY : tool);
        return true;
    }

    public ItemStack bagTool() {
        return toolFromBag ? tool : ItemStack.EMPTY;
    }

    public void releaseTool(HaroldEntity h) {
        if (toolFromBag && !tool.isEmpty()) h.brain.bagAdd(tool);
        tool = ItemStack.EMPTY;
        toolFromBag = false;
        h.brain.restoreHand();
        if (target != null && h.level() instanceof ServerLevel sl) sl.destroyBlockProgress(h.getId(), target, -1);
    }

    // =====================================================================
    /** true — работа закончена. */
    public boolean tick(HaroldEntity h, ServerPlayer owner) {
        if (!(h.level() instanceof ServerLevel level)) return true;
        totalTicks++;
        if (got >= want || totalTicks > 4800 || haul.size() >= 27) return true;
        if (owner == null || owner.level() != level || owner.distanceTo(h) > 36) return true;
        if (auto && owner.distanceTo(h) > 14) return true;

        if (kind == Kind.ITEMS) return tickItems(h, level);

        if (target == null || !matches(level, target, h)) {
            if (target != null) level.destroyBlockProgress(h.getId(), target, -1);
            target = findTarget(level, h, owner);
            approachTicks = 0;
            breakTicks = 0;
            breakNeeded = 0;
            if (target == null) {
                if (++emptyScans >= 3) return true;
                return false;
            }
            emptyScans = 0;
        }

        Vec3 c = Vec3.atCenterOf(target);
        h.getLookControl().setLookAt(c.x, c.y, c.z, 30f, 40f);
        boolean inReach = h.getEyePosition().distanceTo(c) < 3.6 && canSee(level, h, target);
        if (!inReach) {
            breakTicks = 0;
            if (--repathCd <= 0) {
                repathCd = 10;
                h.getNavigation().moveTo(c.x, c.y - 0.5, c.z, 1.1);
            }
            if (++approachTicks > 120) {
                blacklist.add(target);
                target = null;
            }
            return false;
        }

        h.getNavigation().stop();
        BlockState state = level.getBlockState(target);
        if (breakNeeded == 0) breakNeeded = breakTime(level, target, state);
        breakTicks++;
        if (breakTicks % 7 == 1) {
            h.setAnim(HaroldEntity.ANIM_WORK, 12);
            level.playSound(null, target, state.getSoundType().getHitSound(), net.minecraft.sounds.SoundSource.BLOCKS, 0.5f, 0.8f);
        }
        level.destroyBlockProgress(h.getId(), target, (int) (breakTicks * 10f / breakNeeded));
        if (breakTicks >= breakNeeded) {
            breakBlock(level, h, target, state);
            target = null;
        }
        return toolBroke && kind.needsPickaxe();
    }

    private boolean tickItems(HaroldEntity h, ServerLevel level) {
        if (itemTarget == null || !itemTarget.isAlive()) {
            List<ItemEntity> list = level.getEntitiesOfClass(ItemEntity.class, h.getBoundingBox().inflate(12, 4, 12),
                    ie -> ie.isAlive() && !ie.hasPickUpDelay());
            itemTarget = null;
            double bd = Double.MAX_VALUE;
            for (ItemEntity ie : list) {
                double d = ie.distanceToSqr(h);
                if (d < bd) {
                    bd = d;
                    itemTarget = ie;
                }
            }
            approachTicks = 0;
            if (itemTarget == null) return true;
        }
        h.getLookControl().setLookAt(itemTarget, 30f, 40f);
        if (h.distanceTo(itemTarget) > 1.5) {
            if (--repathCd <= 0) {
                repathCd = 6;
                h.getNavigation().moveTo(itemTarget, 1.2);
            }
            if (++approachTicks > 120) {
                itemTarget.setPickUpDelay(200); // не достать — оставить
                itemTarget = null;
            }
            return false;
        }
        h.swing(InteractionHand.MAIN_HAND);
        ItemStack st = itemTarget.getItem().copy();
        haul.add(st);
        got += st.getCount();
        itemTarget.discard();
        itemTarget = null;
        level.playSound(null, h.blockPosition(), net.minecraft.sounds.SoundEvents.ITEM_PICKUP, net.minecraft.sounds.SoundSource.NEUTRAL, 0.3f, 1.4f);
        return false;
    }

    private void breakBlock(ServerLevel level, HaroldEntity h, BlockPos pos, BlockState state) {
        level.destroyBlockProgress(h.getId(), pos, -1);
        BlockEntity be = level.getBlockEntity(pos);
        ItemStack t = tool.isEmpty() ? ItemStack.EMPTY : tool;
        List<ItemStack> drops = Block.getDrops(state, level, pos, be, h, t);
        state.spawnAfterBreak(level, pos, t, true); // опыт с руды
        level.destroyBlock(pos, false, h);
        for (ItemStack d : drops) {
            if (d.isEmpty()) continue;
            haul.add(d.copy());
        }
        got += kind == Kind.ORE || kind == Kind.STONE ? 1 : Math.max(1, drops.stream().mapToInt(ItemStack::getCount).sum());
        if (!tool.isEmpty()) {
            tool.hurtAndBreak(1, level, null, item -> toolBroke = true);
            if (toolBroke || tool.isEmpty()) {
                toolBroke = true;
                tool = ItemStack.EMPTY;
                h.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                Talk.say(h, "work.toolbroke", Talk.P.URGENT);
            }
        }
        HaroldMemory.Profile pr = h.brain.profile();
        if (pr != null && RNG.nextInt(4) == 0) pr.pendingXp += 1;
    }

    private int breakTime(ServerLevel level, BlockPos pos, BlockState state) {
        float hardness = state.getDestroySpeed(level, pos);
        float speed = tool.isEmpty() ? 1f : Math.max(1f, tool.getDestroySpeed(state));
        boolean correct = !state.requiresCorrectToolForDrops() || (!tool.isEmpty() && tool.isCorrectToolForDrops(state));
        int ticks = (int) Math.ceil(hardness * (correct ? 30f : 100f) / speed);
        return Math.max(4, Math.min(200, ticks));
    }

    private boolean canSee(ServerLevel level, HaroldEntity h, BlockPos pos) {
        Vec3 eye = h.getEyePosition();
        BlockHitResult hit = level.clip(new ClipContext(eye, Vec3.atCenterOf(pos), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, h));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos);
    }

    // =====================================================================
    private BlockPos findTarget(ServerLevel level, HaroldEntity h, ServerPlayer owner) {
        BlockPos center = auto ? owner.blockPosition() : h.blockPosition();
        int r = auto ? 8 : 12;
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        rejectedByTool = 0;
        for (BlockPos q : BlockPos.betweenClosed(center.offset(-r, -5, -r), center.offset(r, 6, r))) {
            if (blacklist.contains(q)) continue;
            if (!matches(level, q, h)) continue;
            double d = q.distSqr(h.blockPosition());
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        return best;
    }

    private boolean matches(ServerLevel level, BlockPos pos, HaroldEntity h) {
        BlockState s = level.getBlockState(pos);
        if (s.isAir()) return false;
        if (pos.equals(h.blockPosition().below())) return false;
        ServerPlayer owner = h.getOwnerPlayer();
        if (owner != null && (pos.equals(owner.blockPosition().below()) || pos.equals(owner.blockPosition()))) return false;
        if (nearLiquid(level, pos)) return false;
        String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        boolean ok = switch (kind) {
            case WOOD -> s.is(BlockTags.LOGS) && nearNaturalLeaves(level, pos);
            case DIRT -> (s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL)
                    || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.MUD)) && exposed(level, pos) && notDeep(pos, h);
            case SAND -> (s.is(Blocks.SAND) || s.is(Blocks.RED_SAND)) && exposed(level, pos) && notDeep(pos, h);
            case GRAVEL -> s.is(Blocks.GRAVEL) && exposed(level, pos) && notDeep(pos, h);
            case CLAY -> s.is(Blocks.CLAY) && exposed(level, pos);
            case STONE -> (s.is(Blocks.STONE) || s.is(Blocks.COBBLESTONE) || s.is(Blocks.DEEPSLATE) || s.is(Blocks.COBBLED_DEEPSLATE)
                    || s.is(Blocks.ANDESITE) || s.is(Blocks.DIORITE) || s.is(Blocks.GRANITE) || s.is(Blocks.TUFF))
                    && exposed(level, pos) && notDeep(pos, h);
            case ORE -> (path.endsWith("_ore") || path.equals("ancient_debris"))
                    && (oreFilter == null || path.contains(oreFilter)) && exposed(level, pos);
            case FLOWERS -> s.is(BlockTags.SMALL_FLOWERS);
            default -> false;
        };
        if (!ok) return false;
        if (s.getDestroySpeed(level, pos) < 0) return false;
        if (kind.needsPickaxe() && (tool.isEmpty() || !tool.isCorrectToolForDrops(s))) {
            rejectedByTool++;
            return false;
        }
        return true;
    }

    private boolean notDeep(BlockPos pos, HaroldEntity h) {
        return pos.getY() >= h.getBlockY() - 1;
    }

    private static boolean exposed(ServerLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockState n = level.getBlockState(pos.relative(d));
            if (n.isAir() || n.canBeReplaced()) return true;
        }
        return false;
    }

    private static boolean nearLiquid(ServerLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            if (level.getFluidState(pos.relative(d)).is(FluidTags.LAVA)) return true;
            if (level.getFluidState(pos.relative(d)).is(FluidTags.WATER) && d != Direction.UP) return true;
        }
        return false;
    }

    private static boolean nearNaturalLeaves(ServerLevel level, BlockPos pos) {
        for (BlockPos q : BlockPos.betweenClosed(pos.offset(-3, -1, -3), pos.offset(3, 8, 3))) {
            BlockState s = level.getBlockState(q);
            if (s.getBlock() instanceof LeavesBlock && !s.getValue(LeavesBlock.PERSISTENT)) return true;
        }
        return false;
    }

    /** Есть ли рядом вообще что-то, что можно добыть (для автокопания). */
    public static BlockPos scanOre(ServerLevel level, BlockPos center, ItemStack pick, int r) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(center.offset(-r, -4, -r), center.offset(r, 4, r))) {
            BlockState s = level.getBlockState(q);
            String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
            if (!(path.endsWith("_ore") || path.equals("ancient_debris"))) continue;
            if (!pick.isCorrectToolForDrops(s) || !exposed(level, q) || nearLiquid(level, q)) continue;
            double d = q.distSqr(center);
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        return best;
    }

    public static String oreName(String path) {
        if (path.contains("diamond")) return "алмазы";
        if (path.contains("emerald")) return "изумруд";
        if (path.contains("gold")) return "золото";
        if (path.contains("iron")) return "железо";
        if (path.contains("copper")) return "медь";
        if (path.contains("coal")) return "уголь";
        if (path.contains("redstone")) return "редстоун";
        if (path.contains("lapis")) return "лазурит";
        if (path.contains("quartz")) return "кварц";
        if (path.contains("debris")) return "древние обломки";
        return "руду";
    }
}
