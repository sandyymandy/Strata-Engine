package engine.strata.client.render.entity;

import engine.strata.client.render.entity.model.EntityAsset;

// ===============================================================
// EntitySnapshot
// ===============================================================

/**
 * One entity as the renderer sees it for one frame: where to draw it, which way
 * it faces, and what to draw there.
 *
 * <p>A snapshot rather than the entity itself, and that is the whole point of
 * the seam. The position here is already <em>interpolated</em> &mdash; a remote
 * player's is a fraction of the way between the last two authoritative updates,
 * and the local player's is between the last two ticks &mdash; so the renderer
 * never asks an entity where it is and never has to know which kind of answer it
 * would get. It also means the selection logic can be tested by handing it a
 * list of records, with no world, no connection and no device.
 *
 * @param entityId    the entity's own id, for diagnostics and for stable ordering.
 * @param asset       the loaded model, its skin and its material indices.
 * @param x           interpolated world X, in blocks.
 * @param y           interpolated world Y, in blocks; the model's own origin.
 * @param z           interpolated world Z, in blocks.
 * @param yaw         interpolated body yaw, in degrees; which way the model faces.
 * @param headYawLead how far the head leads the body, in degrees. The simulation
 *                    caps this so a neck never exceeds what a neck can do, so the
 *                    renderer applies it without a clamp of its own.
 * @param headPitch   how far up or down the entity is looking, in degrees.
 * @param localPlayer whether this is the player whose camera is being rendered
 *                    from, which is the one entity that may need excluding.
 */
public record EntitySnapshot(
        int entityId,
        EntityAsset asset,
        double x,
        double y,
        double z,
        float yaw,
        float headYawLead,
        float headPitch,
        boolean localPlayer) {
}
