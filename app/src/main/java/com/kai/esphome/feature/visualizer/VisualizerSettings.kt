package com.kai.esphome.feature.visualizer

/**
 * Global visualizer settings exposed as ESPHome Number entities.
 * HA controls these at runtime; defaults are sensible for most music.
 */
data class VisualizerSettings(
    /** Audio reactivity sensitivity [0..2] — 1.0 = default. */
    val sensitivity: Float = 1.0f,
    /** Animation speed multiplier [0..2] — 1.0 = default. */
    val speed: Float = 1.0f,
    /** Global hue rotation [0..360] — 0 = no shift. */
    val hueShift: Float = 0f,
    /** Render scale [0.5..2.0] — 1.0 = default. */
    val scale: Float = 1.0f,
)
