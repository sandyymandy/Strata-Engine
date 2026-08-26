package engine.strata.common.item;

// ===============================================================
// ItemStack
// ===============================================================

/**
 * A count of a specific {@link Item} — the fundamental unit of item storage.
 *
 * <p>An {@code ItemStack} is mutable for in-place inventory operations
 * ({@link #grow}, {@link #shrink}) but provides {@link #copy()} for cases
 * where immutability is required (e.g. passing to a renderer or comparing
 * against a recipe).
 *
 * <p>{@link #EMPTY} is the canonical empty-slot sentinel. All code that
 * receives an {@code ItemStack} should test {@link #isEmpty()} before
 * accessing the item.
 */
public final class ItemStack {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /** Canonical empty slot. {@link #isEmpty()} is always {@code true} here. */
    public static final ItemStack EMPTY = new ItemStack(null, 0);

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    private final Item item;
    private int count;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Creates a stack of {@code count} of the given item.
     *
     * @param item  the item definition; may be {@code null} only for the
     *              {@link #EMPTY} sentinel.
     * @param count item count; clamped to [0, item.maxStackSize].
     */
    public ItemStack(Item item, int count) {
        this.item  = item;
        this.count = (item == null) ? 0 : Math.max(0, Math.min(count, item.getMaxStackSize()));
    }

    /** Creates a single-item stack ({@code count = 1}). */
    public ItemStack(Item item) {
        this(item, 1);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // State queries
    // ═══════════════════════════════════════════════════════════════════════

    /** @return {@code true} if this stack holds no items. */
    public boolean isEmpty() {
        return item == null || count <= 0;
    }

    /** @return the item definition, or {@code null} for an empty stack. */
    public Item getItem() {
        return item;
    }

    /** @return the current count of items in this stack. */
    public int getCount() {
        return count;
    }

    /** @return {@code true} if this stack cannot accept more items. */
    public boolean isFull() {
        return !isEmpty() && count >= item.getMaxStackSize();
    }

    /** @return how many more items this stack can accept. */
    public int getRemainingSpace() {
        return isEmpty() ? 0 : item.getMaxStackSize() - count;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Mutation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Increases the count by {@code amount}. Clamped to max stack size.
     *
     * @param amount items to add; must be ≥ 0.
     */
    public void grow(int amount) {
        if (!isEmpty() && amount > 0) {
            count = Math.min(count + amount, item.getMaxStackSize());
        }
    }

    /**
     * Decreases the count by {@code amount}. Count will not go below 0.
     *
     * @param amount items to remove; must be ≥ 0.
     */
    public void shrink(int amount) {
        if (amount > 0) {
            count = Math.max(0, count - amount);
        }
    }

    /**
     * Splits this stack, removing up to {@code amount} items and returning them
     * as a new stack. The original stack's count is reduced accordingly.
     *
     * @param amount items to split off.
     * @return a new stack containing up to {@code amount} items.
     */
    public ItemStack split(int amount) {
        if (isEmpty() || amount <= 0) return EMPTY;
        int taken = Math.min(amount, count);
        shrink(taken);
        return new ItemStack(item, taken);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Copying & equality
    // ═══════════════════════════════════════════════════════════════════════

    /** @return an independent copy of this stack. */
    public ItemStack copy() {
        return isEmpty() ? EMPTY : new ItemStack(item, count);
    }

    /**
     * Tests whether this stack and another hold the same item type (ignores
     * count). Useful for recipe matching and merging slots.
     */
    public boolean isSameItem(ItemStack other) {
        if (isEmpty() || other.isEmpty()) return false;
        return item == other.item;
    }

    @Override
    public String toString() {
        return isEmpty() ? "ItemStack{EMPTY}"
                         : "ItemStack{" + item.getId() + " x" + count + "}";
    }
}
