/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.aperture.utils

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/** Converts a single field-of-view zoom range to independent camera zoom requests. */
class PhysicalCameraZoom(lenses: List<Lens>, requestedMaxZoomRatio: Float? = null) {
    data class Lens(
        val cameraId: String,
        val intrinsicZoomRatio: Float,
        val minZoomRatio: Float,
        val maxZoomRatio: Float,
        val extendedMaxZoomRatio: Float = maxZoomRatio,
    )

    data class Target(val cameraId: String, val zoomRatio: Float, val globalZoomRatio: Float)

    private val longestLensId = lenses.maxByOrNull { it.intrinsicZoomRatio }?.cameraId
    private val lenses = lenses.map { lens ->
        if (lens.cameraId == longestLensId && requestedMaxZoomRatio != null &&
            requestedMaxZoomRatio.isFinite() && requestedMaxZoomRatio > 0f &&
            lens.extendedMaxZoomRatio.isFinite() && lens.extendedMaxZoomRatio > lens.maxZoomRatio) {
            lens.copy(maxZoomRatio = maxOf(lens.maxZoomRatio, minOf(
                lens.extendedMaxZoomRatio, requestedMaxZoomRatio / lens.intrinsicZoomRatio
            )))
        } else lens
    }.sortedBy { it.intrinsicZoomRatio * it.minZoomRatio }

    init {
        require(this.lenses.isNotEmpty())
        require(this.lenses.all {
            it.intrinsicZoomRatio.isFinite() && it.intrinsicZoomRatio > 0f &&
                    it.minZoomRatio.isFinite() && it.minZoomRatio > 0f &&
                    it.maxZoomRatio.isFinite() && it.maxZoomRatio >= it.minZoomRatio
        })
        require(this.lenses.map { it.cameraId }.distinct().size == this.lenses.size)
    }

    val minZoomRatio = this.lenses.minOf { it.intrinsicZoomRatio * it.minZoomRatio }
    val maxZoomRatio = this.lenses.maxOf { it.intrinsicZoomRatio * it.maxZoomRatio }

    // 长焦镜头起点后分配一半滑轨，并压缩 2.9× 到约 20× 的前段。
    private val telephotoStartZoomRatio = this.lenses.maxBy { it.intrinsicZoomRatio }.let {
        maxOf(minZoomRatio, it.intrinsicZoomRatio * it.minZoomRatio)
    }
    private val telephotoTrackFraction = 0.5f
    private val telephotoLogProgressExponent = 1.5f
    private val hasTelephotoSplit =
        telephotoStartZoomRatio > minZoomRatio && telephotoStartZoomRatio < maxZoomRatio

    fun maxZoomRatioForCamera(cameraId: String): Float? =
        lenses.firstOrNull { it.cameraId == cameraId }?.maxZoomRatio

    fun target(zoomRatio: Float): Target {
        require(zoomRatio.isFinite())
        val globalZoomRatio = zoomRatio.coerceIn(minZoomRatio, maxZoomRatio)
        val lens = lenses.lastOrNull {
            globalZoomRatio >= it.intrinsicZoomRatio * it.minZoomRatio &&
                    globalZoomRatio <= it.intrinsicZoomRatio * it.maxZoomRatio
        } ?: lenses.minBy {
            kotlin.math.abs(globalZoomRatio - globalZoomRatio.coerceIn(
                it.intrinsicZoomRatio * it.minZoomRatio,
                it.intrinsicZoomRatio * it.maxZoomRatio,
            ))
        }
        val nativeZoomRatio = (globalZoomRatio / lens.intrinsicZoomRatio)
            .coerceIn(lens.minZoomRatio, lens.maxZoomRatio)
        return Target(lens.cameraId, nativeZoomRatio, nativeZoomRatio * lens.intrinsicZoomRatio)
    }

    fun ratioFromLinearZoom(linearZoom: Float): Float {
        require(linearZoom.isFinite())
        val progress = linearZoom.coerceIn(0f, 1f)

        if (!hasTelephotoSplit) {
            return ratioFromProgress(progress, minZoomRatio, maxZoomRatio)
        }

        return if (progress <= telephotoTrackFraction) {
            ratioFromProgress(
                progress / telephotoTrackFraction,
                minZoomRatio,
                telephotoStartZoomRatio,
            )
        } else {
            ratioFromLogProgress(
                (progress - telephotoTrackFraction) / (1f - telephotoTrackFraction),
                telephotoStartZoomRatio,
                maxZoomRatio,
            )
        }
    }

    fun linearZoomFromRatio(zoomRatio: Float): Float {
        if (minZoomRatio == maxZoomRatio) return 0f

        val ratio = zoomRatio.coerceIn(minZoomRatio, maxZoomRatio)
        if (!hasTelephotoSplit) {
            return progressFromRatio(ratio, minZoomRatio, maxZoomRatio)
        }

        return if (ratio <= telephotoStartZoomRatio) {
            telephotoTrackFraction * progressFromRatio(
                ratio,
                minZoomRatio,
                telephotoStartZoomRatio,
            )
        } else {
            telephotoTrackFraction + (1f - telephotoTrackFraction) * progressFromLogRatio(
                ratio,
                telephotoStartZoomRatio,
                maxZoomRatio,
            )
        }
    }

    private fun ratioFromProgress(progress: Float, minRatio: Float, maxRatio: Float): Float =
        1f / ((1f - progress) / minRatio + progress / maxRatio)

    private fun progressFromRatio(ratio: Float, minRatio: Float, maxRatio: Float): Float =
        ((1f / minRatio - 1f / ratio) / (1f / minRatio - 1f / maxRatio)).coerceIn(0f, 1f)

    private fun ratioFromLogProgress(progress: Float, minRatio: Float, maxRatio: Float): Float {
        val logProgress = progress.toDouble().pow(1.0 / telephotoLogProgressExponent.toDouble())
        return (minRatio.toDouble() * exp(
            logProgress * ln(maxRatio.toDouble() / minRatio.toDouble())
        )).toFloat()
    }

    private fun progressFromLogRatio(ratio: Float, minRatio: Float, maxRatio: Float): Float {
        val logProgress = ln(ratio.toDouble() / minRatio.toDouble()) /
                ln(maxRatio.toDouble() / minRatio.toDouble())
        return logProgress.pow(telephotoLogProgressExponent.toDouble())
            .toFloat()
            .coerceIn(0f, 1f)
    }
}
