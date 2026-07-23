package engine.strata.core.item;

import engine.strata.api.registry.Identifier;

// ===============================================================
// Item
// ===============================================================

/**
 * An item definition — the template for all instances of this item in the game.
 *
 * <p>An {@code Item} describes what an item <em>is</em>: its identity,
 * display name, and stack behaviour. It does not hold count or any
 * per-instance state — that belongs to {@link ItemStack}.
 *
 * <p>Items are registered in {@link engine.strata.core.registries.ItemRegistry},
 * which assigns each a stable {@link #numericId} (compact id used for
 * serialisation) and stores the entry in {@link engine.strata.core.registries.Registries#ITEM}.
 *
 * <p>To define an item that places a block, use the
 * {@link engine.strata.core.item.items.BlockItem} subclass.
 */
public class Item {

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    /** Unique namespaced identifier for this item (e.g. {@code strata:stone}). */
    private final Identifier id;

    /**
     * Stable numeric id assigned by {@link engine.strata.core.registries.ItemRegistry}
     * at registration time. Used for compact serialisation; never hard-coded.
     */
    private short numericId = -1;

    /** Human-readable display name shown in the UI (e.g. {@code "Stone"}). */
    private final String displayName;

    /**
     * Maximum count of this item per {@link ItemStack}.
     * Typical values: 64 for stackable blocks/materials, 1 for unique tools.
     */
    private final int maxStackSize;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Creates an item with the given identifier, display name, and stack size.
     *
     * @param id           namespaced identifier (must be unique in the registry).
     * @param displayName  human-readable display name.
     * @param maxStackSize maximum per-stack count; must be ≥ 1.
     */
    public Item(Identifier id, String displayName, int maxStackSize) {
        if (id == null) throw new IllegalArgumentException("[Item] - Error - id must not be null");
        if (maxStackSize < 1) throw new IllegalArgumentException(
                "[Item] - Error - maxStackSize must be >= 1 for: " + id);
        this.id           = id;
        this.displayName  = displayName;
        this.maxStackSize = maxStackSize;
    }

    /**
     * Creates a standard stackable item (max 64) with a derived display name.
     *
     * @param id namespaced identifier.
     */
    public Item(Identifier id) {
        this(id, deriveName(id.getPath()), 64);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    public Identifier getId() {
        return id;
    }

    public short getNumericId() {
        return numericId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public int getMaxStackSize() {
        return maxStackSize;
    }

    /** @return {@code true} if this item can stack beyond 1 per slot. */
    public boolean isStackable() {
        return maxStackSize > 1;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Registry bridge (package-private — only ItemRegistry calls this)
    // ═══════════════════════════════════════════════════════════════════════

    public void assignNumericId(short id) {
        if (this.numericId != -1) {
            throw new IllegalStateException(
                    "[Item] - Error - Item already has a numeric id: " + this.id);
        }
        this.numericId = id;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Derives a display name from a registry path by replacing underscores with
     * spaces and capitalising each word — e.g. {@code "stone_brick"} →
     * {@code "Stone Brick"}.
     */
    private static String deriveName(String path) {
        String[] parts = path.split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(Character.toUpperCase(part.charAt(0)));
                sb.append(part.substring(1));
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return "Item{" + id + " #" + numericId + "}";
    }
}
