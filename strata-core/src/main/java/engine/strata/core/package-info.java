/**
 * Concrete implementation of StrataEngine's core systems, built against the
 * {@code strata-api} contract.
 *
 * <p>Per the master implementation guide: {@code strata-api} defines the
 * public contract (interfaces, events, registries) that the Loader and
 * Plugins compile against. {@code strata-core} is where the actual engine
 * systems — rendering, physics, and similar concrete game logic — are
 * implemented, keeping {@code strata-loader} entirely decoupled from any
 * game logic.
 *
 * <p>This module is currently a scaffold. No concrete systems exist yet;
 * the main game loop, LWJGL window/OpenGL context setup, and similar
 * Base-Plugin-layer code are expected to live here once that work begins.
 */
package engine.strata.core;
