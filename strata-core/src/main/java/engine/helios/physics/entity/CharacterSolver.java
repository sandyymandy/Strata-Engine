package engine.helios.physics.entity;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.material.PhysicsMaterialType;
import engine.helios.physics.math.SweepResult;
import engine.helios.physics.voxel.BlockShapeCache;
import engine.helios.physics.voxel.SurfaceMaterialProbe;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.World;

import java.util.List;

// ===============================================================
// CharacterSolver
// ===============================================================

/**
 * Resolves one living entity's movement against the static voxel world each
 * physics tick.
 *
 * <p><b>Algorithm — three-pass swept AABB.</b>
 * Each tick, the intended motion (velocity × dt) is decomposed into three
 * independent axis passes — X, then Z, then Y — in that order. For each pass,
 * the solver computes which block AABBs overlap the swept region, finds the
 * earliest blocking contact using the Minkowski-difference ray-vs-AABB test,
 * and moves the entity to just before the contact surface. Processing axes
 * independently eliminates the corner-wedging artefact that combined-axis sweeps
 * produce and gives clean slide response: residual velocity on the non-blocked
 * axes is preserved.
 *
 * <p><b>Step-up.</b> Before each horizontal pass, if a wall is detected within
 * {@link PhysicsConfig#STEP_HEIGHT} of the entity's feet, the solver lifts the
 * entity to the top of the obstacle and retries the horizontal sweep from the
 * new height. This produces the smooth step-up used when walking up block edges.
 *
 * <p><b>Surface material.</b> After the Y pass, a short downward probe
 * determines whether the entity is grounded and reads the underlying block's
 * {@link PhysicsMaterialType}. Friction derived from that material is then
 * applied to the horizontal velocity intent for the next tick.
 *
 * <p><b>Gravity.</b> The solver adds one gravity increment to the Y velocity
 * before the Y pass; landing zeroes Y velocity; the terminal fall speed clamps
 * it from below.
 */
public final class CharacterSolver {

    private CharacterSolver() {}

    // ═══════════════════════════════════════════════════════════════════════
    // Step entry point
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances {@code body} by one fixed timestep.
     *
     * <p>The method reads horizontal intent from the entity layer, applies
     * gravity to the physics-owned Y velocity, runs the three-pass sweep,
     * applies surface friction, and updates {@code body.posX/Y/Z} and
     * {@code body.velY} in place. {@link EntityBody#syncOut()} is called by
     * the manager after all bodies have been stepped.
     *
     * @param body  the entity physics body to step.
     * @param cache the block shape cache (read-only during this call).
     * @param world the world, used only by the surface material probe.
     */
    public static void step(EntityBody body, BlockShapeCache cache, World world) {
        float dt = PhysicsConfig.FIXED_DT;

        // ── Handle noclip (entity-layer position is authoritative) ───────────
        if (body.isNoClip()) {
            body.syncIn();
            body.groundContact = GroundContact.NONE;
            body.velX = 0.0;
            body.velY = 0.0;
            body.velZ = 0.0;
            return;
        }

        boolean grounded = body.isOnGround();
        PhysicsMaterialType groundMat = body.getGroundMaterial();

        // ── Apply gravity ────────────────────────────────────────────────────
        if (!grounded) {
            body.velY -= PhysicsConfig.GRAVITY * dt;
            if (body.velY < -PhysicsConfig.MAX_FALL_SPEED) {
                body.velY = -PhysicsConfig.MAX_FALL_SPEED;
            }
        }

        /*
         * Horizontal momentum integration.
         *
         * <p>Velocity is real state carried across ticks, not a value assigned
         * from input. First the resistive force decays existing momentum —
         * Coulomb friction ({@code μ·g}, speed- and mass-independent) while
         * grounded, or linear aerodynamic drag while airborne. Then the entity
         * accelerates that momentum toward its input "wish" velocity, capped so
         * input can never push it past the wish speed. Releasing all input
         * leaves only friction/drag acting, so the entity coasts to a stop at a
         * rate the surface material dictates instead of halting instantly.
         */
        if (grounded) {
            applyGroundFriction(body, groundMat, dt);
        } else {
            applyAirDrag(body, dt);
        }
        accelerateToWish(body, grounded, groundMat, dt);

        // ── Handle jump request ──────────────────────────────────────────────
        if (body.consumeJumpRequest() && grounded) {
            body.velY = body.jumpSpeed();
        }

        // ── Collect motion from integrated velocity ──────────────────────────
        double dx = body.velX * dt;
        double dz = body.velZ * dt;
        double dy = body.velY * dt;

        double px = body.posX;
        double py = body.posY;
        double pz = body.posZ;
        double hw = body.halfW;
        double hd = body.halfD;
        double h  = body.height;

        // ── Pass 1: X axis ───────────────────────────────────────────────────
        if (dx != 0.0) {
            // Try step-up first for horizontal X motion
            double stepPy = tryStepUp(px, py, pz, dx, 0.0, hw, hd, h, cache);
            if (stepPy > py) {
                // Verify clearance at the new height before accepting
                if (canFitAt(px, stepPy, pz, hw, hd, h, cache)) {
                    py = stepPy;
                }
            }

            SweepResult rx = sweepX(px, py, pz, dx, hw, hd, h, cache);
            if (rx.hit) {
                double safeDx = dx * rx.t - Math.signum(dx) * PhysicsConfig.SKIN_WIDTH;
                px += (Math.abs(safeDx) < Math.abs(dx)) ? safeDx : dx * rx.t;
                dx = 0.0;
                body.velX = 0.0; // momentum killed against the wall
            } else {
                px += dx;
            }
        }

        // ── Pass 2: Z axis ───────────────────────────────────────────────────
        if (dz != 0.0) {
            double stepPy = tryStepUp(px, py, pz, 0.0, dz, hw, hd, h, cache);
            if (stepPy > py) {
                if (canFitAt(px, stepPy, pz, hw, hd, h, cache)) {
                    py = stepPy;
                }
            }

            SweepResult rz = sweepZ(px, py, pz, dz, hw, hd, h, cache);
            if (rz.hit) {
                double safeDz = dz * rz.t - Math.signum(dz) * PhysicsConfig.SKIN_WIDTH;
                pz += (Math.abs(safeDz) < Math.abs(dz)) ? safeDz : dz * rz.t;
                body.velZ = 0.0; // momentum killed against the wall
            } else {
                pz += dz;
            }
        }

        // ── Pass 3: Y axis ───────────────────────────────────────────────────
        // Preserve the pre-impact vertical speed so a bounce can reflect it.
        double impactVelY = body.velY;
        boolean floorHit = false;
        SweepResult ry = sweepY(px, py, pz, dy, hw, hd, h, cache);
        if (ry.hit) {
            double safeDy = dy * ry.t - Math.signum(dy) * PhysicsConfig.SKIN_WIDTH;
            py += safeDy;
            floorHit = (ry.normalY == 1);
            // Zero vertical velocity on any Y contact (floor or ceiling); a
            // bounce, if the surface is elastic, is re-applied just below.
            body.velY = 0.0;
        } else {
            py += dy;
        }

        body.posX = px;
        body.posY = py;
        body.posZ = pz;

        // ── Ground probe ─────────────────────────────────────────────────────
        body.groundContact = probeGround(px, py, pz, hw, hd, h, cache, world);

        // ── Restitution (bounce) ─────────────────────────────────────────────
        /*
         * On a downward impact into a floor, reflect the pre-impact vertical
         * speed scaled by the surface restitution. Only fires above a minimum
         * impact speed so a body settling on a bouncy block does not jitter
         * with ever-smaller bounces. A successful bounce leaves the entity
         * airborne (ground contact cleared) so it actually launches.
         */
        PhysicsMaterialType landMat = body.groundContact.grounded
                ? body.groundContact.material
                : groundMat;
        if (floorHit && impactVelY < -PhysicsConfig.BOUNCE_MIN_SPEED
                && landMat.isBouncy()) {
            body.velY = -impactVelY * landMat.restitution();
            body.groundContact = GroundContact.NONE;
        } else if (body.groundContact.grounded && body.velY < 0.0) {
            body.velY = 0.0;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Swept AABB helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Sweeps the entity along the X axis by {@code dx} and returns the earliest
     * blocking contact.
     */
    private static SweepResult sweepX(double px, double py, double pz,
                                      double dx,
                                      double hw, double hd, double h,
                                      BlockShapeCache cache) {
        if (dx == 0.0) return SweepResult.NO_HIT;

        // Swept AABB: union of start and end entity AABBs along X
        double swMinX = Math.min(px - hw, px - hw + dx);
        double swMaxX = Math.max(px + hw, px + hw + dx);

        List<AABB> candidates = cache.getInRegion(swMinX, py, pz - hd,
                                                   swMaxX, py + h, pz + hd);
        double bestT = 1.0;
        int bestNormal = 0;

        for (AABB b : candidates) {
            double bMinX = b.getMin().getX(), bMaxX = b.getMax().getX();
            double bMinY = b.getMin().getY(), bMaxY = b.getMax().getY();
            double bMinZ = b.getMin().getZ(), bMaxZ = b.getMax().getZ();

            // Static Y and Z overlap check
            if (py + h <= bMinY || py >= bMaxY) continue;
            if (pz + hd <= bMinZ || pz - hd >= bMaxZ) continue;

            double t;
            int norm;
            if (dx > 0.0) {
                t    = (bMinX - (px + hw)) / dx;
                norm = -1;
            } else {
                t    = (bMaxX - (px - hw)) / dx;
                norm = +1;
            }

            if (t >= -PhysicsConfig.SKIN_WIDTH && t < bestT) {
                // Confirm exit time > 0 to rule out moving away from an overlap
                double tExit = (dx > 0.0)
                    ? (bMaxX - (px - hw)) / dx
                    : (bMinX - (px + hw)) / dx;
                if (tExit > 0.0) {
                    bestT      = Math.max(0.0, t);
                    bestNormal = norm;
                }
            }
        }

        return bestT < 1.0 ? SweepResult.hitX(bestT, bestNormal) : SweepResult.NO_HIT;
    }

    /** Sweeps along Z. Mirrors {@link #sweepX}. */
    private static SweepResult sweepZ(double px, double py, double pz,
                                      double dz,
                                      double hw, double hd, double h,
                                      BlockShapeCache cache) {
        if (dz == 0.0) return SweepResult.NO_HIT;

        double swMinZ = Math.min(pz - hd, pz - hd + dz);
        double swMaxZ = Math.max(pz + hd, pz + hd + dz);

        List<AABB> candidates = cache.getInRegion(px - hw, py, swMinZ,
                                                   px + hw, py + h, swMaxZ);
        double bestT = 1.0;
        int bestNormal = 0;

        for (AABB b : candidates) {
            double bMinX = b.getMin().getX(), bMaxX = b.getMax().getX();
            double bMinY = b.getMin().getY(), bMaxY = b.getMax().getY();
            double bMinZ = b.getMin().getZ(), bMaxZ = b.getMax().getZ();

            if (py + h <= bMinY || py >= bMaxY) continue;
            if (px + hw <= bMinX || px - hw >= bMaxX) continue;

            double t;
            int norm;
            if (dz > 0.0) {
                t    = (bMinZ - (pz + hd)) / dz;
                norm = -1;
            } else {
                t    = (bMaxZ - (pz - hd)) / dz;
                norm = +1;
            }

            if (t >= -PhysicsConfig.SKIN_WIDTH && t < bestT) {
                double tExit = (dz > 0.0)
                    ? (bMaxZ - (pz - hd)) / dz
                    : (bMinZ - (pz + hd)) / dz;
                if (tExit > 0.0) {
                    bestT      = Math.max(0.0, t);
                    bestNormal = norm;
                }
            }
        }

        return bestT < 1.0 ? SweepResult.hitZ(bestT, bestNormal) : SweepResult.NO_HIT;
    }

    /** Sweeps along Y. Mirrors {@link #sweepX}. */
    private static SweepResult sweepY(double px, double py, double pz,
                                      double dy,
                                      double hw, double hd, double h,
                                      BlockShapeCache cache) {
        if (dy == 0.0) return SweepResult.NO_HIT;

        double swMinY = Math.min(py, py + dy);
        double swMaxY = Math.max(py + h, py + h + dy);

        List<AABB> candidates = cache.getInRegion(px - hw, swMinY, pz - hd,
                                                   px + hw, swMaxY, pz + hd);
        double bestT = 1.0;
        int bestNormal = 0;

        for (AABB b : candidates) {
            double bMinX = b.getMin().getX(), bMaxX = b.getMax().getX();
            double bMinY = b.getMin().getY(), bMaxY = b.getMax().getY();
            double bMinZ = b.getMin().getZ(), bMaxZ = b.getMax().getZ();

            if (px + hw <= bMinX || px - hw >= bMaxX) continue;
            if (pz + hd <= bMinZ || pz - hd >= bMaxZ) continue;

            double t;
            int norm;
            if (dy < 0.0) {
                t    = (bMaxY - py) / dy;
                norm = +1; // floor normal points up
            } else {
                t    = (bMinY - (py + h)) / dy;
                norm = -1; // ceiling normal points down
            }

            if (t >= -PhysicsConfig.SKIN_WIDTH && t < bestT) {
                double tExit = (dy < 0.0)
                    ? (bMinY - (py + h)) / dy
                    : (bMaxY - py) / dy;
                if (tExit > 0.0) {
                    bestT      = Math.max(0.0, t);
                    bestNormal = norm;
                }
            }
        }

        return bestT < 1.0 ? SweepResult.hitY(bestT, bestNormal) : SweepResult.NO_HIT;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Step-up
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Checks whether a ledge obstacle is short enough to step up. If it is,
     * returns the Y coordinate of the top of the obstacle; otherwise returns
     * {@code py} (unchanged = no step-up).
     */
    private static double tryStepUp(double px, double py, double pz,
                                    double dx, double dz,
                                    double hw, double hd, double h,
                                    BlockShapeCache cache) {
        if (dx == 0.0 && dz == 0.0) return py;

        // Cast a probe slightly forward in the direction of horizontal motion
        double probeX = px + Math.signum(dx) * (hw + PhysicsConfig.SKIN_WIDTH * 2);
        double probeZ = pz + Math.signum(dz) * (hd + PhysicsConfig.SKIN_WIDTH * 2);

        // Find the highest block top in front of the entity within step height
        List<AABB> candidates = cache.getInRegion(
                probeX - hw, py, probeZ - hd,
                probeX + hw, py + PhysicsConfig.STEP_HEIGHT + h, probeZ + hd);

        double highestTop = py;
        for (AABB b : candidates) {
            double top = b.getMax().getY();
            if (top > py && top <= py + PhysicsConfig.STEP_HEIGHT) {
                highestTop = Math.max(highestTop, top);
            }
        }

        return highestTop;
    }

    /**
     * Returns {@code true} if the entity's AABB at the given position does not
     * overlap any block shape (clearance check used after a step-up lift).
     */
    private static boolean canFitAt(double px, double py, double pz,
                                    double hw, double hd, double h,
                                    BlockShapeCache cache) {
        List<AABB> overlapping = cache.getInRegion(px - hw, py, pz - hd,
                                                    px + hw, py + h, pz + hd);
        return overlapping.isEmpty();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Ground probe & friction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Probes {@link PhysicsConfig#GROUND_PROBE_DIST} below the entity's feet.
     * If a block surface is found there the entity is grounded and the surface
     * material is read.
     */
    private static GroundContact probeGround(double px, double py, double pz,
                                             double hw, double hd, double h,
                                             BlockShapeCache cache, World world) {
        double probe = PhysicsConfig.GROUND_PROBE_DIST;
        List<AABB> below = cache.getInRegion(px - hw + PhysicsConfig.SKIN_WIDTH,
                                              py - probe,
                                              pz - hd + PhysicsConfig.SKIN_WIDTH,
                                              px + hw - PhysicsConfig.SKIN_WIDTH,
                                              py,
                                              pz + hd - PhysicsConfig.SKIN_WIDTH);

        if (below.isEmpty()) {
            return GroundContact.NONE;
        }

        // Find highest surface directly below feet to report accurate surfaceY
        double surfaceY = Double.NEGATIVE_INFINITY;
        for (AABB b : below) {
            surfaceY = Math.max(surfaceY, b.getMax().getY());
        }

        // Footprint-aware so standing on the edge/corner of a block still
        // reads that block's material instead of the air past the edge.
        PhysicsMaterialType mat = SurfaceMaterialProbe.probe(px, py, pz, hw, hd, world);
        return new GroundContact(true, mat, surfaceY);
    }

    /**
     * Applies Coulomb kinetic friction to the entity's horizontal momentum.
     *
     * <p>Friction decelerates the body at {@code μ · g} blocks/s² — a constant
     * rate that is independent of both speed and mass, exactly as real dry
     * friction. The velocity vector is shortened by {@code decel · dt} without
     * changing direction, and never reverses (it clamps at zero). Ice's tiny
     * {@code μ} lets momentum coast for a long time; rough ground stops the
     * body almost immediately.
     *
     * @param body the entity body whose velocity is decayed in place.
     * @param mat  the material of the surface underfoot.
     * @param dt   the fixed timestep in seconds.
     */
    private static void applyGroundFriction(EntityBody body, PhysicsMaterialType mat, float dt) {
        double speed = Math.sqrt(body.velX * body.velX + body.velZ * body.velZ);
        if (speed < 1e-6) {
            body.velX = 0.0;
            body.velZ = 0.0;
            return;
        }
        double decel = mat.friction() * PhysicsConfig.GRAVITY * PhysicsConfig.FRICTION_SCALE;
        double newSpeed = Math.max(0.0, speed - decel * dt);
        double scale = newSpeed / speed;
        body.velX *= scale;
        body.velZ *= scale;
    }

    /**
     * Applies linear aerodynamic drag to an airborne entity's horizontal
     * momentum: {@code v *= 1 − ENTITY_AIR_DRAG · dt}. This is the resistive
     * force that replaces ground friction while the entity is in the air, so
     * horizontal air momentum bleeds off gradually rather than persisting.
     *
     * @param body the entity body whose velocity is decayed in place.
     * @param dt   the fixed timestep in seconds.
     */
    private static void applyAirDrag(EntityBody body, float dt) {
        double factor = Math.max(0.0, 1.0 - PhysicsConfig.ENTITY_AIR_DRAG * dt);
        body.velX *= factor;
        body.velZ *= factor;
    }

    /**
     * Accelerates the entity's momentum toward its input "wish" velocity.
     *
     * <p>Modelled on the classic source-engine accelerate step: the component
     * of current velocity already along the wish direction is subtracted from
     * the wish speed, and the remainder is added at up to {@code accel · dt}
     * per tick. Because the add is capped by the shortfall, input can bring the
     * entity <em>up to</em> its wish speed but never beyond it — momentum above
     * that (e.g. from a bounce or a shove) is preserved and only bled off by
     * friction/drag. While grounded, the wish speed is scaled by the surface
     * {@link PhysicsMaterialType#speedMultiplier()} so honey throttles input.
     *
     * @param body     the entity body to accelerate in place.
     * @param grounded whether the entity is on the ground this tick.
     * @param mat      the surface material (for the honey speed cap).
     * @param dt       the fixed timestep in seconds.
     */
    private static void accelerateToWish(EntityBody body, boolean grounded,
                                         PhysicsMaterialType mat, float dt) {
        double wishX = body.intentVelX();
        double wishZ = body.intentVelZ();
        double wishSpeed = Math.sqrt(wishX * wishX + wishZ * wishZ);
        if (wishSpeed < 1e-4) {
            return;
        }
        double wishDirX = wishX / wishSpeed;
        double wishDirZ = wishZ / wishSpeed;

        if (grounded) {
            wishSpeed *= mat.speedMultiplier();
        }

        double accel = grounded ? PhysicsConfig.PLAYER_GROUND_ACCEL
                                : PhysicsConfig.PLAYER_AIR_ACCEL;
        double current = body.velX * wishDirX + body.velZ * wishDirZ;
        double addSpeed = wishSpeed - current;
        if (addSpeed <= 0.0) {
            return;
        }
        double accelSpeed = Math.min(addSpeed, accel * dt);
        body.velX += wishDirX * accelSpeed;
        body.velZ += wishDirZ * accelSpeed;
    }
}
