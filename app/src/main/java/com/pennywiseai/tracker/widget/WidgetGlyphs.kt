package com.pennywiseai.tracker.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.createBitmap
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.isValidCategoryOverride
import kotlin.math.roundToInt

/**
 * What a widget snapshot keeps to draw a category's glyph later, as the app's
 * IconProvider.getCategoryIcon resolves it: the category's stored icon (an emoji or
 * a picked `icon:` key, blank for none) and the built-in whose icon it falls back to.
 * Decided from the rows the worker loaded, not CategoryMapping.userStyles, which a
 * background process may not have mirrored yet.
 */
internal data class CategoryGlyphRef(val icon: String, val builtinKey: String)

internal fun categoryGlyphRef(category: String, merchantName: String, rows: Map<String, CategoryEntity>): CategoryGlyphRef {
    val effective = if (category.isValidCategoryOverride()) category else CategoryMapping.getCategory(merchantName)
    val row = rows[effective]
    // A renamed built-in keeps its own icon; any other name is looked up as a built-in, else Others'.
    return CategoryGlyphRef(icon = row?.icon.orEmpty(), builtinKey = row?.builtinKey ?: effective)
}

/** A category glyph a widget draws: an emoji as text, or a vector as a bitmap. */
internal sealed interface WidgetGlyph {
    data class Emoji(val emoji: String) : WidgetGlyph
    data class Vector(val vector: ImageVector) : WidgetGlyph
}

/** The glyph a [CategoryGlyphRef] stored as [icon] and [builtinKey] stands for; null for a snapshot from before both. */
internal fun widgetGlyph(icon: String, builtinKey: String): WidgetGlyph? {
    if (icon.isEmpty() && builtinKey.isEmpty()) return null
    CategoryIconLibrary.emojiFor(icon)?.let { return WidgetGlyph.Emoji(it) }
    return WidgetGlyph.Vector(
        CategoryIconLibrary.vectorFor(icon)
            ?: CategoryMapping.builtinIcon(builtinKey)
            ?: CategoryMapping.builtinIcon("Others")!!
    )
}

/**
 * What [GlyphBitmaps] can't draw in [vector]: gradient fills and trimmed paths. Empty for
 * every icon the app offers (WidgetGlyphsTest), which is what lets the widgets
 * draw them without a Compose renderer.
 */
internal fun glyphRendererGaps(vector: ImageVector): List<String> {
    val gaps = mutableListOf<String>()
    fun walk(group: VectorGroup) {
        for (node in group) {
            when (node) {
                is VectorGroup -> walk(node)
                is VectorPath -> {
                    if (listOfNotNull(node.fill, node.stroke).any { it !is SolidColor }) gaps += "${node.name}: a non-solid brush"
                    if (node.trimPathStart != 0f || node.trimPathEnd != 1f || node.trimPathOffset != 0f) gaps += "${node.name}: a trimmed path"
                }
            }
        }
    }
    walk(vector.root)
    return gaps
}

/**
 * Category and status glyphs drawn white at the size a widget shows them, for
 * Glance to tint: a RemoteViews can't draw an ImageVector. Bounded and kept
 * across redraws, so each row reuses its bitmap rather than drawing anew.
 */
internal object GlyphBitmaps {
    // A glyph is at most 24dp, ~4 KB-30 KB; this holds every row of every widget size many times over.
    private const val CACHE_BYTES = 2 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** [vector] at [size], mirrored when it is auto-mirrored and the app reads right to left. */
    fun get(context: Context, vector: ImageVector, size: Dp): Bitmap {
        val px = (size.value * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        val mirrored = vector.autoMirror && context.isRtlLayout
        val key = "${vector.name}@${System.identityHashCode(vector)}:$px:$mirrored"
        return cache.get(key) ?: render(vector, px, mirrored).also { cache.put(key, it) }
    }

    private fun render(vector: ImageVector, px: Int, mirrored: Boolean): Bitmap {
        val bitmap = createBitmap(px, px)
        val canvas = Canvas(bitmap)
        canvas.scale(px / vector.viewportWidth, px / vector.viewportHeight)
        if (mirrored) canvas.scale(-1f, 1f, vector.viewportWidth / 2f, vector.viewportHeight / 2f)
        drawGroup(canvas, vector.root, Paint(Paint.ANTI_ALIAS_FLAG))
        return bitmap
    }

    // The group transform as VectorDrawable applies it: about the pivot, then translated.
    private fun drawGroup(canvas: Canvas, group: VectorGroup, paint: Paint) {
        canvas.save()
        canvas.translate(group.translationX + group.pivotX, group.translationY + group.pivotY)
        canvas.rotate(group.rotation)
        canvas.scale(group.scaleX, group.scaleY)
        canvas.translate(-group.pivotX, -group.pivotY)
        if (group.clipPathData.isNotEmpty()) canvas.clipPath(group.clipPathData.toPath().asAndroidPath())
        for (node in group) {
            when (node) {
                is VectorGroup -> drawGroup(canvas, node, paint)
                is VectorPath -> drawPath(canvas, node, paint)
            }
        }
        canvas.restore()
    }

    private fun drawPath(canvas: Canvas, node: VectorPath, paint: Paint) {
        val path = node.pathData.toPath().asAndroidPath().apply {
            fillType = if (node.pathFillType == PathFillType.EvenOdd) android.graphics.Path.FillType.EVEN_ODD
            else android.graphics.Path.FillType.WINDING
        }
        paint.color = android.graphics.Color.WHITE
        (node.fill as? SolidColor)?.let { fill ->
            paint.style = Paint.Style.FILL
            paint.alpha = (fill.value.alpha * node.fillAlpha * 255).roundToInt()
            canvas.drawPath(path, paint)
        }
        (node.stroke as? SolidColor)?.takeIf { node.strokeLineWidth > 0f }?.let { stroke ->
            paint.style = Paint.Style.STROKE
            paint.alpha = (stroke.value.alpha * node.strokeAlpha * 255).roundToInt()
            paint.strokeWidth = node.strokeLineWidth
            paint.strokeMiter = node.strokeLineMiter
            paint.strokeCap = when (node.strokeLineCap) {
                StrokeCap.Round -> Paint.Cap.ROUND
                StrokeCap.Square -> Paint.Cap.SQUARE
                else -> Paint.Cap.BUTT
            }
            paint.strokeJoin = when (node.strokeLineJoin) {
                StrokeJoin.Round -> Paint.Join.ROUND
                StrokeJoin.Bevel -> Paint.Join.BEVEL
                else -> Paint.Join.MITER
            }
            canvas.drawPath(path, paint)
        }
    }
}
