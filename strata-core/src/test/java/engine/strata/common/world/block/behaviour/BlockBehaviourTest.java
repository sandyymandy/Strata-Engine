package engine.strata.common.world.block.behaviour;

import engine.strata.api.event.EventResult;
import engine.strata.api.registry.Identifier;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.util.BlockPos;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.Properties;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockBehaviourTest
// ===============================================================

/**
 * Covers behaviour attachment and the {@link BlockContext} lifetime guard.
 *
 * <p>The guard matters more than it looks: contexts are reused cursors, so a
 * behaviour that stashes one would silently read a different block on a later tick.
 * That is the class of bug the generation check converts into an immediate,
 * self-describing failure.
 */
final class BlockBehaviourTest {

    private static Block.Builder block(String path) {
        return Block.builder(Identifier.of(Identifier.ENGINE_NAMESPACE, path));
    }

    // ===============================================================
    // Attachment
    // ===============================================================

    @Test
    void blocksDefaultToTheNoOpBehaviour() {
        Block stone = block("stone").build();

        assertSame(BlockBehaviour.NONE, stone.getBehaviour(),
                "every block must have a behaviour so no dispatch site needs a null check");
        assertFalse(stone.hasBehaviour(),
                "hasBehaviour is the hot-path skip and must stay false for plain blocks");
    }

    @Test
    void attachedBehaviourIsReportedAndReturned() {
        BlockBehaviour custom = new BlockBehaviour() {};
        Block belt = block("belt").behaviour(custom).build();

        assertSame(custom, belt.getBehaviour());
        assertTrue(belt.hasBehaviour());
    }

    @Test
    void nullBehaviourIsRejectedWithGuidance() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> block("bad").behaviour(null));
        assertTrue(thrown.getMessage().contains("BlockBehaviour.NONE"), thrown.getMessage());
    }

    @Test
    void oneBehaviourInstanceIsSharedByEveryPlacement() {
        BlockBehaviour shared = new BlockBehaviour() {};
        Block a = block("a").behaviour(shared).build();
        Block b = block("b").behaviour(shared).build();

        assertSame(a.getBehaviour(), b.getBehaviour(),
                "behaviour is type-level; nothing may be allocated per placement");
    }

    // ===============================================================
    // Default hooks
    // ===============================================================

    @Test
    void defaultInteractDeclinesSoEngineHandlingContinues() {
        BlockContext ctx = boundContext(block("plain").build());
        assertEquals(EventResult.PASS, BlockBehaviour.NONE.onInteract(ctx, (PlayerEntity) null));
    }

    @Test
    void unimplementedHooksDoNothingRatherThanFail() {
        BlockContext ctx = boundContext(block("plain").build());
        BlockBehaviour none = BlockBehaviour.NONE;

        none.onPlaced(ctx);
        none.onBroken(ctx);
        none.onEntityInside(ctx, (Entity) null);
        none.onEntityStandingOn(ctx, (Entity) null);
        none.onNeighbourChanged(ctx, BlockPos.Direction.UP);
    }

    @Test
    void defaultPlacementIsPermittedAnywhere() {
        BlockContext ctx = boundContext(block("plain").build());
        assertTrue(BlockBehaviour.NONE.canPlaceAt(ctx),
                "a block that expresses no opinion must remain placeable");
    }

    @Test
    void defaultBreakIsNotRefused() {
        BlockContext ctx = boundContext(block("plain").build());
        assertEquals(EventResult.PASS, BlockBehaviour.NONE.onBreak(ctx, null));
        assertFalse(BlockBehaviour.NONE.onBreak(ctx, null).isDenied());
    }

    // ===============================================================
    // Placement and break gating
    // ===============================================================

    @Test
    void canPlaceAtCanRefuseAPosition() {
        BlockBehaviour needsSupport = new BlockBehaviour() {
            @Override
            public boolean canPlaceAt(BlockContext ctx) {
                return ctx.pos().getY() > 0;
            }
        };
        Block torch = block("torch").behaviour(needsSupport).build();

        BlockContext high = new BlockContext();
        high.bind(null, new BlockPos(0, 5, 0), torch.getDefaultState());
        assertTrue(torch.getBehaviour().canPlaceAt(high));

        BlockContext low = new BlockContext();
        low.bind(null, new BlockPos(0, 0, 0), torch.getDefaultState());
        assertFalse(torch.getBehaviour().canPlaceAt(low));
    }

    @Test
    void onBreakCanCancelTheBreakEntirely() {
        BlockBehaviour unbreakable = new BlockBehaviour() {
            @Override
            public EventResult onBreak(BlockContext ctx, PlayerEntity player) {
                return EventResult.DENY;
            }
        };
        Block bedrock = block("bedrock").behaviour(unbreakable).build();
        BlockContext ctx = boundContext(bedrock);

        assertTrue(bedrock.getBehaviour().onBreak(ctx, null).isDenied(),
                "a denied break must leave the block in place and drop nothing");
    }

    @Test
    void breakAndBrokenAreDistinctHooks() {
        AtomicInteger breaks = new AtomicInteger();
        AtomicInteger brokens = new AtomicInteger();
        BlockBehaviour counting = new BlockBehaviour() {
            @Override
            public EventResult onBreak(BlockContext ctx, PlayerEntity player) {
                breaks.incrementAndGet();
                return EventResult.PASS;
            }

            @Override
            public void onBroken(BlockContext ctx) {
                brokens.incrementAndGet();
            }
        };
        Block crate = block("crate").behaviour(counting).build();
        BlockContext ctx = boundContext(crate);

        crate.getBehaviour().onBreak(ctx, null);
        assertEquals(1, breaks.get());
        assertEquals(0, brokens.get(),
                "onBreak is the cancellable player intent; onBroken is the removal itself");

        crate.getBehaviour().onBroken(ctx);
        assertEquals(1, brokens.get());
    }

    // ===============================================================
    // Contact hooks are distinct
    // ===============================================================

    @Test
    void insideAndStandingOnAreDeliveredSeparately() {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger standing = new AtomicInteger();
        BlockBehaviour counting = new BlockBehaviour() {
            @Override
            public void onEntityInside(BlockContext ctx, Entity entity) {
                inside.incrementAndGet();
            }

            @Override
            public void onEntityStandingOn(BlockContext ctx, Entity entity) {
                standing.incrementAndGet();
            }
        };
        Block belt = block("belt").behaviour(counting).build();
        BlockContext ctx = boundContext(belt);

        belt.getBehaviour().onEntityStandingOn(ctx, null);

        assertEquals(1, standing.get());
        assertEquals(0, inside.get(),
                "standing on a belt must not also register as being inside it");
    }

    @Test
    void neighbourChangeReportsTheDirectionItCameFrom() {
        AtomicInteger calls = new AtomicInteger();
        BlockBehaviour recording = new BlockBehaviour() {
            @Override
            public void onNeighbourChanged(BlockContext ctx, BlockPos.Direction from) {
                calls.incrementAndGet();
                assertEquals(BlockPos.Direction.DOWN, from);
            }
        };
        Block sand = block("sand").behaviour(recording).build();

        sand.getBehaviour().onNeighbourChanged(boundContext(sand), BlockPos.Direction.DOWN);
        assertEquals(1, calls.get());
    }

    // ===============================================================
    // Context lifetime
    // ===============================================================

    @Test
    void unboundContextRefusesEveryRead() {
        BlockContext ctx = new BlockContext();

        assertThrows(IllegalStateException.class, ctx::world);
        assertThrows(IllegalStateException.class, ctx::pos);
        assertThrows(IllegalStateException.class, ctx::state);
        assertThrows(IllegalStateException.class, ctx::block);
    }

    @Test
    void contextReadAfterUnbindFailsWithAnActionableMessage() {
        Block belt = block("belt").build();
        BlockContext ctx = boundContext(belt);
        ctx.unbind();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, ctx::pos);
        assertTrue(thrown.getMessage().contains("must not be retained"),
                "the message has to say what the caller did wrong: " + thrown.getMessage());
    }

    @Test
    void boundContextExposesItsTarget() {
        Block belt = block("belt").build();
        BlockPos pos = new BlockPos(4, 5, 6);

        BlockContext ctx = new BlockContext();
        ctx.bind(null, pos, belt.getDefaultState());

        assertSame(pos, ctx.pos());
        assertSame(belt, ctx.block());
        assertSame(belt.getDefaultState(), ctx.state());
    }

    @Test
    void handleDetectsWhenItsCursorHasMovedOn() {
        Block belt = block("belt").build();
        BlockPos first = new BlockPos(1, 1, 1);
        BlockPos second = new BlockPos(2, 2, 2);

        BlockContext ctx = new BlockContext();
        ctx.bind(null, first, belt.getDefaultState());
        BlockContext.Handle handle = ctx.handle();

        assertTrue(handle.isCurrent());
        assertSame(first, handle.pos());

        ctx.bind(null, second, belt.getDefaultState());

        assertFalse(handle.isCurrent(),
                "a handle taken before the cursor moved must report itself stale");
        assertSame(first, handle.pos(),
                "the captured position stays readable — it was copied, not aliased");
    }

    @Test
    void handleIsStaleAfterUnbind() {
        BlockContext ctx = boundContext(block("belt").build());
        BlockContext.Handle handle = ctx.handle();
        ctx.unbind();

        assertFalse(handle.isCurrent());
    }

    @Test
    void settingANullStateIsRejected() {
        BlockContext ctx = boundContext(block("belt").build());
        assertThrows(IllegalArgumentException.class, () -> ctx.setState(null));
    }

    // ===============================================================
    // Hook invocation
    // ===============================================================

    @Test
    void interactResultDecidesWhetherTheInteractionIsConsumed() {
        AtomicInteger calls = new AtomicInteger();
        BlockBehaviour denying = new BlockBehaviour() {
            @Override
            public EventResult onInteract(BlockContext ctx, PlayerEntity player) {
                calls.incrementAndGet();
                return EventResult.DENY;
            }
        };

        Block gate = block("gate").behaviour(denying).build();
        BlockContext ctx = boundContext(gate);

        EventResult result = gate.getBehaviour().onInteract(ctx, null);

        assertEquals(1, calls.get());
        assertTrue(result.isDecisive(), "DENY must consume the interaction");
        assertTrue(result.isDenied());
    }

    @Test
    void behaviourCanReadStateThroughTheContext() {
        Block door = block("door").property(Properties.OPEN).behaviour(new BlockBehaviour() {
            @Override
            public EventResult onInteract(BlockContext ctx, PlayerEntity player) {
                return ctx.state().get(Properties.OPEN) ? EventResult.DENY : EventResult.ALLOW;
            }
        }).build();

        BlockContext closed = new BlockContext();
        closed.bind(null, new BlockPos(0, 0, 0), door.getDefaultState());
        assertEquals(EventResult.ALLOW, door.getBehaviour().onInteract(closed, null));

        BlockContext opened = new BlockContext();
        opened.bind(null, new BlockPos(0, 0, 0), door.getDefaultState().with(Properties.OPEN, true));
        assertEquals(EventResult.DENY, door.getBehaviour().onInteract(opened, null));
    }

    private static BlockContext boundContext(Block block) {
        BlockContext ctx = new BlockContext();
        ctx.bind(null, new BlockPos(0, 0, 0), block.getDefaultState());
        return ctx;
    }
}
