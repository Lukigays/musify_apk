package com.music.bitchord.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.CharGrowth
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.replay.Fonts
import com.music.bitchord.ui.replay.drawArtwork
import com.music.bitchord.ui.replay.drawLogo
import com.music.bitchord.ui.replay.ellipsised
import com.music.bitchord.ui.replay.loadBitmap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Visual template for the shared lyric card / video.
 *
 * - [GLASS]: iOS-style translucent frosted glass player card centered over blurred
 *   album cover art (or Canvas video), featuring large square cover art, animated
 *   equalizer waveform, live scrubber bar with elapsed/remaining timestamps, and
 *   smoothly scrolling moving lyrics.
 * - [CLASSIC]: Clean Spotify-style lyric share card with cover + song title/artist
 *   at the top, rich album-tinted solid surface, bold moving lyrics, and bottom mark.
 * - [QUOTE]: Musify's original quote card layout.
 */
internal enum class LyricsCardStyle(@param:StringRes val label: Int) {
    GLASS(R.string.lyrics_share_style_glass),
    CLASSIC(R.string.lyrics_share_style_classic),
    QUOTE(R.string.lyrics_share_style_quote),
}

internal suspend fun renderLyricsShareCard(
    context: Context,
    card: LyricsShareRequest,
    story: Boolean = false,
    showLogo: Boolean = true,
    transparent: Boolean = false,
    style: LyricsCardStyle = LyricsCardStyle.GLASS,
    blurredCoverBackdrop: Boolean = true,
): Bitmap = lyricsCardPainter(
    context = context,
    card = card,
    story = story,
    showLogo = showLogo,
    transparent = transparent,
    style = style,
    blurredCoverBackdrop = blurredCoverBackdrop,
).render(positionMs = null)

/**
 * The card laid out once, ready to be drawn at any moment of the song.
 *
 * Static chrome (backdrop, card container, cover art, title/artist, brand badge)
 * is baked into `layout.base`; moving elements (scrolling synced lyrics, word
 * sweeps, live scrubber bar + timestamps, and animated waveform bars) are drawn
 * per frame by [LyricsCardPainter].
 */
internal suspend fun lyricsCardPainter(
    context: Context,
    card: LyricsShareRequest,
    story: Boolean = false,
    showLogo: Boolean = true,
    transparent: Boolean = false,
    style: LyricsCardStyle = LyricsCardStyle.GLASS,
    blurredCoverBackdrop: Boolean = true,
): LyricsCardPainter = withContext(Dispatchers.Default) {
    val type = Fonts(context)
    val cover = card.artworkUrl?.let { loadBitmap(context, it) }
    val layout = when (style) {
        LyricsCardStyle.GLASS -> layoutGlass(context, type, card, cover, story, showLogo, transparent, blurredCoverBackdrop)
        LyricsCardStyle.CLASSIC -> layoutClassic(context, type, card, cover, story, showLogo, transparent, blurredCoverBackdrop)
        LyricsCardStyle.QUOTE -> if (story) {
            layoutStory(context, type, card, cover, showLogo, transparent, blurredCoverBackdrop)
        } else {
            layoutCard(context, type, card, cover, showLogo, transparent, blurredCoverBackdrop)
        }
    }
    LyricsCardPainter(
        layout = layout,
        lines = card.lines,
        trackDurationMs = card.durationMs,
    )
}

internal class PlacedRow internal constructor(
    val row: Row,
    val x: Float,
    val baseline: Float,
    val top: Float,
    val bottom: Float,
)

internal class GlassVisualSpec(
    val eqLeft: Float,
    val eqCenterY: Float,
    val barLeft: Float,
    val barRight: Float,
    val barTop: Float,
    val timeBaselineY: Float,
    val timePaint: Paint,
    val timeRightPaint: Paint,
)

internal class CardLayout internal constructor(
    val width: Int,
    val height: Int,
    val base: Bitmap,
    val rows: List<PlacedRow>,
    val lyricViewport: RectF? = null,
    val glassVisuals: GlassVisualSpec? = null,
)

private fun place(plan: Plan, x: Float, top: Float): List<PlacedRow> {
    var y = top
    return plan.rows.map { row ->
        val rowTop = y + row.gapBefore
        val baseline = rowTop - row.paint.ascent() +
            if (row.isGap) row.paint.textSize * GAP_MARKER_OFFSET else 0f
        val rowBottom = rowTop + row.height
        y += row.gapBefore + row.height
        PlacedRow(row, x, baseline, rowTop, rowBottom)
    }
}

// ── Style 1: Frosted Glass Player (iOS / Reference 2 aesthetic) ─────────────

private fun layoutGlass(
    context: Context,
    type: Fonts,
    card: LyricsShareRequest,
    cover: Bitmap?,
    story: Boolean,
    showLogo: Boolean,
    transparent: Boolean,
    blurredCoverBackdrop: Boolean,
): CardLayout {
    val frameH = if (story) MAX_CARD_H else GLASS_COMPACT_H
    val bitmap = Bitmap.createBitmap(CARD_W, frameH.roundToInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val blurredBg = if (!transparent) {
        drawShareBackdrop(canvas, card, cover, frameH, blurredCoverBackdrop)
    } else {
        null
    }

    val panelW = GLASS_PANEL_W
    val panelPad = GLASS_PAD
    val contentW = panelW - panelPad * 2f
    val artSize = if (story) GLASS_ART_STORY else GLASS_ART_COMPACT
    val lyricViewportH = if (story) GLASS_LYRIC_VIEWPORT_STORY else GLASS_LYRIC_VIEWPORT_COMPACT

    val headerH = 88f
    val scrubberBlockH = 62f
    val dividerBlockH = 38f
    val panelH = panelPad + artSize + 30f + headerH + 20f + scrubberBlockH + dividerBlockH + lyricViewportH + panelPad * 0.85f
    val panelLeft = (CARD_W - panelW) / 2f
    val bottomPillReserve = if (showLogo) 76f else 0f
    val panelTop = ((frameH - panelH - bottomPillReserve) / 2f).coerceAtLeast(if (story) 80f else 48f)
    val panel = RectF(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH)

    // Soft floating drop shadow underneath the frosted card.
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x70000000
        maskFilter = BlurMaskFilter(44f, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(panel.left + 4f, panel.top + 18f, panel.right + 4f, panel.bottom + 24f),
        GLASS_RADIUS,
        GLASS_RADIUS,
        shadowPaint,
    )

    // Frosted card body: samples blurred backdrop for glass depth + specular sheen.
    val panelPath = Path().apply { addRoundRect(panel, GLASS_RADIUS, GLASS_RADIUS, Path.Direction.CW) }
    canvas.save()
    canvas.clipPath(panelPath)
    if (blurredBg != null) {
        val sampleRect = RectF(panel)
        val srcRect = android.graphics.Rect(
            sampleRect.left.roundToInt().coerceIn(0, blurredBg.width - 1),
            sampleRect.top.roundToInt().coerceIn(0, blurredBg.height - 1),
            sampleRect.right.roundToInt().coerceIn(1, blurredBg.width),
            sampleRect.bottom.roundToInt().coerceIn(1, blurredBg.height),
        )
        val liftPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(blurredBg, srcRect, panel, liftPaint)
    }
    // Translucent frosted glass wash so white UI stays high-contrast even on bright covers.
    val glassWash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            panel.left,
            panel.top,
            panel.right,
            panel.bottom,
            intArrayOf(
                if (transparent) 0x561B1C22 else 0x42FFFFFF,
                if (transparent) 0x4414151A else 0x22FFFFFF,
                if (transparent) 0x52121318 else 0x38000000,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(panel, glassWash)
    val dimInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3A101116 }
    canvas.drawRect(panel, dimInner)
    canvas.restore()

    // Specular iOS glass border rim.
    val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        shader = LinearGradient(
            panel.left,
            panel.top,
            panel.right,
            panel.bottom,
            intArrayOf(0x88FFFFFF.toInt(), 0x2CFFFFFF, 0x52FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRoundRect(panel, GLASS_RADIUS, GLASS_RADIUS, rimPaint)

    // Large rounded-square album cover centered cleanly at top of the glass card.
    val contentLeft = panel.left + panelPad
    val artLeft = panel.left + (panelW - artSize) / 2f
    val artTop = panel.top + panelPad
    val artShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x48000000
        maskFilter = BlurMaskFilter(26f, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(artLeft, artTop + 10f, artLeft + artSize, artTop + artSize + 14f),
        GLASS_ART_RADIUS,
        GLASS_ART_RADIUS,
        artShadow,
    )
    drawRoundedCover(canvas, cover, card.song.title, artLeft, artTop, artSize, GLASS_ART_RADIUS)

    // Title + Artist (left) and animated equalizer zone (right).
    val creditTop = artTop + artSize + 30f
    val eqZoneW = 92f
    val textRoom = contentW - eqZoneW - 18f
    val titlePaint = type.heading(38f, Color.WHITE).apply { letterSpacing = -0.015f }
    val artistPaint = type.body(32f, 0xB8FFFFFF.toInt())
    canvas.drawText(ellipsised(card.song.title, titlePaint, textRoom), contentLeft, creditTop + 36f, titlePaint)
    canvas.drawText(ellipsised(card.song.artist, artistPaint, textRoom), contentLeft, creditTop + 78f, artistPaint)

    // Thin subtle hairline separator above moving lyrics.
    val barTop = creditTop + headerH + 20f
    val timeBaselineY = barTop + 44f
    val dividerY = barTop + scrubberBlockH + 16f
    val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x26FFFFFF
        strokeWidth = 1.6f
    }
    canvas.drawLine(contentLeft, dividerY, contentLeft + contentW, dividerY, dividerPaint)

    // Optional floating pill at bottom (reminiscent of iOS output badge).
    if (showLogo) {
        val pillY = (panel.bottom + 36f).coerceAtMost(frameH - 38f)
        drawGlassBrandPill(canvas, context, type, CARD_W / 2f, pillY)
    }

    // Moving lyrics viewport inside the lower portion of the frosted card.
    val viewportTop = dividerY + 20f
    val viewport = RectF(contentLeft, viewportTop, contentLeft + contentW, viewportTop + lyricViewportH)
    val plan = scrollingPlan(
        type = type,
        lines = card.lines,
        room = lyricViewportH * 1.15f,
        width = contentW,
        ladder = GLASS_LADDER,
        sampleLines = 4,
    )
    val placed = place(plan, contentLeft, viewportTop)

    val timePaint = type.body(24f, 0x9EFFFFFF.toInt(), bold = true)
    val timeRightPaint = type.body(24f, 0x9EFFFFFF.toInt(), bold = true).apply {
        textAlign = Paint.Align.RIGHT
    }

    return CardLayout(
        width = bitmap.width,
        height = bitmap.height,
        base = bitmap,
        rows = placed,
        lyricViewport = viewport,
        glassVisuals = GlassVisualSpec(
            eqLeft = contentLeft + contentW - eqZoneW + 14f,
            eqCenterY = creditTop + 44f,
            barLeft = contentLeft,
            barRight = contentLeft + contentW,
            barTop = barTop,
            timeBaselineY = timeBaselineY,
            timePaint = timePaint,
            timeRightPaint = timeRightPaint,
        ),
    )
}

// ── Style 2: Classic Card (Spotify / Reference 1 aesthetic) ──────────────────

private fun layoutClassic(
    context: Context,
    type: Fonts,
    card: LyricsShareRequest,
    cover: Bitmap?,
    story: Boolean,
    showLogo: Boolean,
    transparent: Boolean,
    blurredCoverBackdrop: Boolean,
): CardLayout {
    val surfaceColor = extractCardSurfaceColor(cover)
    val cardW = if (story) CLASSIC_STORY_W else CARD_W.toFloat()
    val margin = if (story) 58f else 72f
    val contentW = cardW - margin * 2f
    val thumbSize = if (story) 108f else 124f
    val headerGap = 44f
    val footerH = if (showLogo) 72f else 24f

    val maxLyricRoom = if (story) 960f else (MAX_CARD_H - margin * 2f - thumbSize - headerGap - footerH)
    val plan = scrollingPlan(
        type = type,
        lines = card.lines,
        room = maxLyricRoom,
        width = contentW,
        ladder = if (story) STORY_LADDER else CLASSIC_LADDER,
        sampleLines = 6,
    )

    val viewportMaxH = if (story) 1040f else 1280f
    val naturalContentH = plan.content
    val lyricViewportH = naturalContentH.coerceAtMost(viewportMaxH)

    val innerCardH = margin + thumbSize + headerGap + lyricViewportH + 46f + footerH + margin * 0.65f
    val frameH = if (story) MAX_CARD_H else innerCardH.coerceAtLeast(520f)
    val bitmap = Bitmap.createBitmap(CARD_W, frameH.roundToInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    if (story && !transparent) {
        drawShareBackdrop(canvas, card, cover, frameH, blurredCoverBackdrop)
    }

    val cardLeft = (CARD_W - cardW) / 2f
    val cardTop = if (story) ((frameH - innerCardH) / 2f).coerceAtLeast(100f) else 0f
    val cardRect = RectF(cardLeft, cardTop, cardLeft + cardW, cardTop + innerCardH)
    val cornerRadius = if (story) 38f else 42f

    if (story) {
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x6A000000
            maskFilter = BlurMaskFilter(38f, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRoundRect(
            RectF(cardRect.left, cardRect.top + 16f, cardRect.right, cardRect.bottom + 20f),
            cornerRadius,
            cornerRadius,
            shadow,
        )
    }

    val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceColor }
    if (story) {
        canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, surfacePaint)
        val subtleBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            color = 0x20FFFFFF
        }
        canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, subtleBorder)
    } else {
        canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, surfacePaint)
    }

    // Top Header: Album Art (left) + Song Title & Artist (right), matching Ref 1.
    val x = cardLeft + margin
    val thumbY = cardTop + margin
    drawRoundedCover(canvas, cover, card.song.title, x, thumbY, thumbSize, 14f)
    val textX = x + thumbSize + 28f
    val textRoom = cardLeft + cardW - margin - textX
    val titlePaint = type.heading(if (story) 38f else 42f, Color.WHITE)
    val artistPaint = type.body(if (story) 31f else 34f, 0xCCFFFFFF.toInt())
    canvas.drawText(ellipsised(card.song.title, titlePaint, textRoom), textX, thumbY + thumbSize * 0.44f, titlePaint)
    canvas.drawText(ellipsised(card.song.artist, artistPaint, textRoom), textX, thumbY + thumbSize * 0.80f, artistPaint)

    // Bottom-left Brand Mark, matching Ref 1.
    if (showLogo) {
        val brandY = cardRect.bottom - margin * 0.72f
        val mark = runCatching { ResourcesCompat.getDrawable(context.resources, R.drawable.ic_logo, null) }.getOrNull()
        var brandX = x
        val brandPaint = type.heading(36f, 0xF0FFFFFF.toInt())
        if (mark != null) {
            val mh = 30f
            val mw = mh * mark.intrinsicWidth / mark.intrinsicHeight.coerceAtLeast(1)
            mark.setTint(0xF0FFFFFF.toInt())
            mark.setBounds(brandX.roundToInt(), (brandY - mh + 2f).roundToInt(), (brandX + mw).roundToInt(), (brandY + 2f).roundToInt())
            mark.draw(canvas)
            brandX += mw + 14f
        }
        canvas.drawText(BRAND, brandX, brandY, brandPaint)
    }

    val bodyTop = thumbY + thumbSize + headerGap
    val viewport = RectF(x, bodyTop, x + contentW, bodyTop + lyricViewportH)
    return CardLayout(
        width = bitmap.width,
        height = bitmap.height,
        base = bitmap,
        rows = place(plan, x, bodyTop),
        lyricViewport = if (naturalContentH > viewportMaxH) viewport else null,
    )
}

// ── Style 3: Original Quote / Story layouts (Enhanced) ───────────────────────

private fun layoutCard(
    context: Context,
    type: Fonts,
    card: LyricsShareRequest,
    cover: Bitmap?,
    showLogo: Boolean,
    transparent: Boolean,
    blurredCoverBackdrop: Boolean,
): CardLayout {
    val headTop = if (showLogo) HEADER_BOTTOM + GAP_ABOVE_BODY else FOOTER_PAD
    val frameRoom = MAX_CARD_H - FOOTER_THUMB - FOOTER_PAD - GAP_BELOW_BODY - headTop
    val plan = scrollingPlan(type, card.lines, frameRoom, CARD_CONTENT_W, FIT_LADDER, sampleLines = 6)
    val bodyTop = headTop
    val visibleH = plan.content.coerceAtMost(frameRoom)
    val bodyBottom = bodyTop + visibleH
    val cardH = bodyBottom + GAP_BELOW_BODY + FOOTER_THUMB + FOOTER_PAD

    val bitmap = Bitmap.createBitmap(CARD_W, cardH.roundToInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (!transparent) drawShareBackdrop(canvas, card, cover, cardH, blurredCoverBackdrop)

    if (showLogo) {
        val brand = type.heading(46f, 0xE6FFFFFF.toInt()).apply {
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(BRAND, CARD_W - CARD_MARGIN, HEADER_BASELINE, brand)
        drawLogo(
            canvas,
            context,
            CARD_W - CARD_MARGIN - brand.measureText(BRAND) - LOGO_GAP,
            HEADER_BASELINE,
        )
    }

    val thumbY = cardH - FOOTER_PAD - FOOTER_THUMB
    drawArtwork(canvas, cover, card.song.title, CARD_MARGIN, thumbY, FOOTER_THUMB, false)
    val textX = CARD_MARGIN + FOOTER_THUMB + 34f
    val room = CARD_W - CARD_MARGIN - textX
    val title = type.body(50f, Color.WHITE, bold = true)
    canvas.drawText(ellipsised(card.song.title, title, room), textX, thumbY + 74f, title)
    val artist = type.body(42f, 0x99FFFFFF.toInt())
    canvas.drawText(ellipsised(card.song.artist, artist, room), textX, thumbY + 132f, artist)

    val viewport = RectF(CARD_MARGIN, bodyTop, CARD_MARGIN + CARD_CONTENT_W, bodyBottom)
    return CardLayout(
        width = bitmap.width,
        height = bitmap.height,
        base = bitmap,
        rows = place(plan, CARD_MARGIN, bodyTop),
        lyricViewport = if (plan.content > frameRoom) viewport else null,
    )
}

private fun layoutStory(
    context: Context,
    type: Fonts,
    card: LyricsShareRequest,
    cover: Bitmap?,
    showLogo: Boolean,
    transparent: Boolean,
    blurredCoverBackdrop: Boolean,
): CardLayout {
    val height = MAX_CARD_H
    val bitmap = Bitmap.createBitmap(CARD_W, height.roundToInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (!transparent) drawShareBackdrop(canvas, card, cover, height, blurredCoverBackdrop)

    val left = (CARD_W - STORY_PANEL_W) / 2f
    val contentW = STORY_PANEL_W - STORY_PAD * 2
    val bandH = STORY_BAND_PAD * 2 + STORY_THUMB
    val lyricRoom = STORY_PANEL_MAX_H - STORY_PAD * 2 - bandH
    val plan = scrollingPlan(type, card.lines, lyricRoom, contentW, STORY_LADDER, sampleLines = 6)
    val visibleH = plan.content.coerceAtMost(lyricRoom)
    val panelH = STORY_PAD + visibleH + STORY_PAD + bandH
    val top = (height - panelH) / 2f
    val panel = RectF(left, top, left + STORY_PANEL_W, top + panelH)

    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    fill.color = 0x26000000
    canvas.drawRoundRect(panel, STORY_RADIUS, STORY_RADIUS, fill)
    fill.color = 0x22FFFFFF
    canvas.drawRoundRect(panel, STORY_RADIUS, STORY_RADIUS, fill)
    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x33FFFFFF
    }
    val bandTop = panel.bottom - bandH
    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(panel, STORY_RADIUS, STORY_RADIUS, Path.Direction.CW) })
    fill.color = 0x1AFFFFFF
    canvas.drawRect(panel.left, bandTop, panel.right, panel.bottom, fill)
    canvas.restore()
    canvas.drawRoundRect(panel, STORY_RADIUS, STORY_RADIUS, rim)

    val x = left + STORY_PAD
    val thumbY = bandTop + STORY_BAND_PAD
    drawArtwork(canvas, cover, card.song.title, x, thumbY, STORY_THUMB, false)
    val textX = x + STORY_THUMB + 28f
    val room = left + STORY_PANEL_W - STORY_PAD - textX
    val title = type.body(36f, Color.WHITE, bold = true)
    val artist = type.body(36f, 0xE6FFFFFF.toInt())
    val lines = if (showLogo) 3 else 2
    val lineH = 44f
    var baseline = thumbY + (STORY_THUMB - lineH * lines) / 2f + lineH - 10f
    canvas.drawText(ellipsised(card.song.title, title, room), textX, baseline, title)
    baseline += lineH
    canvas.drawText(ellipsised(card.song.artist, artist, room), textX, baseline, artist)
    if (showLogo) {
        baseline += lineH
        val brand = type.body(30f, 0x99FFFFFF.toInt(), bold = true)
        val mark = runCatching { ResourcesCompat.getDrawable(context.resources, R.drawable.ic_logo, null) }.getOrNull()
        var brandX = textX
        if (mark != null) {
            val markH = 22f
            val markW = markH * mark.intrinsicWidth / mark.intrinsicHeight.coerceAtLeast(1)
            mark.setTint(0x99FFFFFF.toInt())
            mark.setBounds(
                brandX.toInt(), (baseline - markH).toInt(),
                (brandX + markW).toInt(), baseline.toInt(),
            )
            mark.draw(canvas)
            brandX += markW + 8f
        }
        canvas.drawText(BRAND, brandX, baseline, brand)
    }
    val bodyTop = top + STORY_PAD
    val viewport = RectF(x, bodyTop, x + contentW, bodyTop + visibleH)
    return CardLayout(
        width = bitmap.width,
        height = bitmap.height,
        base = bitmap,
        rows = place(plan, x, bodyTop),
        lyricViewport = if (plan.content > lyricRoom) viewport else null,
    )
}

// ── Per-frame Painter (Scrolling Lyrics + Word Sweep + Live Glass HUD) ───────

internal class LyricsCardPainter internal constructor(
    private val layout: CardLayout,
    private val lines: List<LyricsShareLine>,
    private val trackDurationMs: Long = 0L,
) {
    val width: Int get() = layout.width
    val height: Int get() = layout.height

    private val basePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val scratch = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fade = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val growth = CharGrowth()

    private val rank = IntArray(lines.size).also { ranks ->
        var next = 0
        lines.forEachIndexed { index, line -> ranks[index] = if (line.isGap) -1 else next++ }
    }

    private val lineYBounds: Array<Pair<Float, Float>?> = Array(lines.size) { index ->
        val matching = layout.rows.filter { it.row.line == index && !it.row.isGap }
        if (matching.isEmpty()) null else matching.minOf { it.top } to matching.maxOf { it.bottom }
    }

    /** Renders the card at [positionMs] (track ms, or null for still PNG). */
    fun render(
        positionMs: Long?,
        into: Bitmap? = null,
        outputMs: Long? = null,
        clipDurationMs: Long = 0L,
        syntheticWindows: List<LineWindow>? = null,
        timelineMs: Long? = outputMs,
    ): Bitmap {
        val bitmap = into ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.TRANSPARENT)
        drawOn(Canvas(bitmap), positionMs, outputMs, clipDurationMs, syntheticWindows, timelineMs)
        return bitmap
    }

    /** Draws the card onto [canvas] at the card's pixel dimensions. */
    fun drawOn(
        canvas: Canvas,
        positionMs: Long?,
        outputMs: Long? = null,
        clipDurationMs: Long = 0L,
        syntheticWindows: List<LineWindow>? = null,
        timelineMs: Long? = outputMs,
    ) {
        canvas.drawBitmap(layout.base, 0f, 0f, basePaint)

        layout.glassVisuals?.let { hud ->
            drawGlassHud(canvas, hud, positionMs, outputMs, timelineMs, clipDurationMs)
        }

        val active = when {
            syntheticWindows != null && timelineMs != null -> activeWindowLine(timelineMs * 1000L, syntheticWindows)
            positionMs != null -> activeLine(positionMs)
            else -> -1
        }

        val viewport = layout.lyricViewport
        if (viewport == null) {
            for (placed in layout.rows) {
                drawRow(canvas, placed, positionMs, active, timelineMs, syntheticWindows)
            }
            return
        }

        // Compute smooth teleprompter scroll offset ("lyric berjalan") inside viewport.
        val rows = layout.rows
        val firstRow = rows.firstOrNull()
        val lastRow = rows.lastOrNull()
        val contentH = if (firstRow != null && lastRow != null) (lastRow.bottom - firstRow.top) else 0f
        val scrollOffset = if (contentH <= viewport.height() || active < 0) {
            (viewport.height() - contentH) / 2f
        } else {
            val targetCenterY = smoothTargetCenterY(active, positionMs, timelineMs, syntheticWindows)
            val viewCenterY = viewport.top + viewport.height() * 0.46f
            val rawOffset = viewCenterY - targetCenterY
            val minOffset = viewport.bottom - (lastRow?.bottom ?: viewport.bottom)
            val maxOffset = 0f
            rawOffset.coerceIn(minOf(minOffset, maxOffset), maxOffset)
        }

        val layerSave = canvas.saveLayer(viewport.left - 8f, viewport.top, viewport.right + 8f, viewport.bottom, null)
        canvas.clipRect(viewport.left - 8f, viewport.top, viewport.right + 8f, viewport.bottom)
        canvas.translate(0f, scrollOffset)
        for (placed in rows) {
            val shiftedTop = placed.top + scrollOffset
            val shiftedBottom = placed.bottom + scrollOffset
            if (shiftedBottom >= viewport.top - 40f && shiftedTop <= viewport.bottom + 40f) {
                drawRow(canvas, placed, positionMs, active, timelineMs, syntheticWindows)
            }
        }
        canvas.translate(0f, -scrollOffset)

        // Feather top & bottom viewport edges so incoming/outgoing lines dissolve smoothly.
        if (contentH > viewport.height()) {
            val edgeFade = minOf(44f, viewport.height() * 0.16f)
            if (scrollOffset < -4f) {
                fade.shader = LinearGradient(
                    0f, viewport.top, 0f, viewport.top + edgeFade,
                    Color.TRANSPARENT, Color.WHITE, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(viewport.left - 8f, viewport.top, viewport.right + 8f, viewport.top + edgeFade, fade)
            }
            val bottomOverflow = (lastRow?.bottom ?: 0f) + scrollOffset - viewport.bottom
            if (bottomOverflow > 4f) {
                fade.shader = LinearGradient(
                    0f, viewport.bottom - edgeFade, 0f, viewport.bottom,
                    Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(viewport.left - 8f, viewport.bottom - edgeFade, viewport.right + 8f, viewport.bottom, fade)
            }
        }
        canvas.restoreToCount(layerSave)
    }

    private fun drawGlassHud(
        canvas: Canvas,
        hud: GlassVisualSpec,
        positionMs: Long?,
        outputMs: Long?,
        timelineMs: Long?,
        clipDurationMs: Long,
    ) {
        // 1. Live animated 6-bar equalizer waveform matching Reference 2.
        val barCount = 6
        val barW = 5.5f
        val barGap = 6.5f
        val maxH = 34f
        val minH = 10f
        val staticHeights = floatArrayOf(0.45f, 0.85f, 0.62f, 0.96f, 0.54f, 0.72f)
        val tSec = ((outputMs ?: positionMs ?: 0L) / 1000f)
        barPaint.color = 0xCCFFFFFF.toInt()
        for (i in 0 until barCount) {
            val amp = if (positionMs == null && outputMs == null) {
                staticHeights[i]
            } else {
                val wave = 0.5f + 0.5f * sin((tSec * (5.2f + i * 1.15f) + i * 1.1f).toDouble()).toFloat()
                0.24f + 0.76f * wave
            }
            val h = minH + (maxH - minH) * amp
            val bx = hud.eqLeft + i * (barW + barGap)
            val by = hud.eqCenterY - h / 2f
            canvas.drawRoundRect(RectF(bx, by, bx + barW, by + h), barW / 2f, barW / 2f, barPaint)
        }

        // 2. Live animated progress scrubber bar + elapsed/remaining timestamps.
        val barWTotal = hud.barRight - hud.barLeft
        val barH = 10f
        val barRadius = barH / 2f
        val displayElapsedMs: Long
        val displayTotalMs: Long
        val progress: Float

        val fallbackMs = timelineMs ?: outputMs
        if (trackDurationMs > 0L && positionMs != null) {
            displayElapsedMs = positionMs.coerceIn(0L, trackDurationMs)
            displayTotalMs = trackDurationMs
            progress = (displayElapsedMs.toFloat() / trackDurationMs).coerceIn(0.02f, 1f)
        } else if (clipDurationMs > 0L && fallbackMs != null) {
            displayElapsedMs = fallbackMs.coerceIn(0L, clipDurationMs)
            displayTotalMs = clipDurationMs
            progress = (displayElapsedMs.toFloat() / clipDurationMs).coerceIn(0.02f, 1f)
        } else {
            displayElapsedMs = 0L
            displayTotalMs = trackDurationMs.coerceAtLeast(0L)
            progress = 0.36f
        }

        // Track background.
        barPaint.color = 0x3DFFFFFF
        canvas.drawRoundRect(
            RectF(hud.barLeft, hud.barTop, hud.barRight, hud.barTop + barH),
            barRadius,
            barRadius,
            barPaint,
        )
        // Active fill.
        val fillRight = (hud.barLeft + barWTotal * progress).coerceIn(hud.barLeft + barH, hud.barRight)
        barPaint.color = 0xF0FFFFFF.toInt()
        canvas.drawRoundRect(
            RectF(hud.barLeft, hud.barTop, fillRight, hud.barTop + barH),
            barRadius,
            barRadius,
            barPaint,
        )

        val elapsedStr = formatGlassClock(displayElapsedMs)
        val rightStr = if (displayTotalMs > 0L) {
            "-${formatGlassClock((displayTotalMs - displayElapsedMs).coerceAtLeast(0L))}"
        } else {
            ""
        }
        canvas.drawText(elapsedStr, hud.barLeft, hud.timeBaselineY, hud.timePaint)
        if (rightStr.isNotEmpty()) {
            canvas.drawText(rightStr, hud.barRight, hud.timeBaselineY, hud.timeRightPaint)
        }
    }

    private fun smoothTargetCenterY(
        active: Int,
        positionMs: Long?,
        outputMs: Long?,
        syntheticWindows: List<LineWindow>?,
    ): Float {
        val currentBounds = lineYBounds.getOrNull(active) ?: return 0f
        val currentCenter = (currentBounds.first + currentBounds.second) / 2f

        // Find previous non-gap line for smooth transition glide.
        val prevIndex = (active - 1 downTo 0).firstOrNull { lineYBounds.getOrNull(it) != null } ?: return currentCenter
        val prevBounds = lineYBounds[prevIndex] ?: return currentCenter
        val prevCenter = (prevBounds.first + prevBounds.second) / 2f

        val elapsedIntoActiveMs = when {
            syntheticWindows != null && outputMs != null -> {
                val w = syntheticWindows.firstOrNull { it.line == active }
                if (w != null) outputMs - (w.fromUs / 1000L) else SCROLL_GLIDE_MS
            }
            positionMs != null -> {
                val start = lines[active].startMs ?: lines[active].timing?.timeMs ?: positionMs
                positionMs - start
            }
            else -> SCROLL_GLIDE_MS
        }
        val t = (elapsedIntoActiveMs.toFloat() / SCROLL_GLIDE_MS).coerceIn(0f, 1f)
        // Smooth cubic ease-out so each new line glides gently into center focus.
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        return prevCenter + (currentCenter - prevCenter) * eased
    }

    private fun activeLine(positionMs: Long): Int {
        var first = -1
        var last = -1
        lines.forEachIndexed { index, line ->
            if (line.isGap) return@forEachIndexed
            val start = line.startMs ?: line.timing?.timeMs ?: return@forEachIndexed
            if (first < 0) first = index
            if (positionMs >= start) last = index
        }
        return if (last >= 0) last else first
    }

    private fun activeWindowLine(outputUs: Long, windows: List<LineWindow>): Int {
        var first = -1
        var last = -1
        for (w in windows) {
            if (first < 0) first = w.line
            if (outputUs >= w.fromUs) last = w.line
        }
        return if (last >= 0) last else first
    }

    private fun drawRow(
        canvas: Canvas,
        placed: PlacedRow,
        positionMs: Long?,
        active: Int,
        outputMs: Long?,
        syntheticWindows: List<LineWindow>?,
    ) {
        val row = placed.row
        val line = lines.getOrNull(row.line)
        if ((positionMs == null && syntheticWindows == null) || row.isGap || line == null || active < 0) {
            canvas.drawText(row.text, placed.x, placed.baseline, row.paint)
            return
        }
        val distance = abs(rank[row.line] - rank[active]).coerceAtMost(LINE_FALLOFF.lastIndex)
        val alpha = row.paint.alpha * LINE_FALLOFF[distance]

        // Synthetic teleprompter progress for unsynced lyrics ("lyric berjalan").
        if (syntheticWindows != null && outputMs != null) {
            val w = syntheticWindows.firstOrNull { it.line == row.line }
            val outputUs = outputMs * 1000L
            if (w == null) {
                scratch.set(row.paint)
                scratch.alpha = (alpha * UNSUNG_ALPHA).roundToInt()
                canvas.drawText(row.text, placed.x, placed.baseline, scratch)
                return
            }
            val sung = outputUs >= w.toUs
            val dim = if (sung) 0.92f else UNSUNG_ALPHA
            scratch.set(row.paint)
            scratch.alpha = (alpha * dim).roundToInt()
            canvas.drawText(row.text, placed.x, placed.baseline, scratch)

            if (outputUs < w.fromUs || sung) return
            val lineFrac = ((outputUs - w.fromUs).toFloat() / (w.toUs - w.fromUs).coerceAtLeast(1L)).coerceIn(0f, 1f)
            val lineTotalChars = line.text.length.coerceAtLeast(1)
            val charTarget = if (row.isSub) {
                lineFrac * (line.subText?.length ?: 0)
            } else {
                lineFrac * lineTotalChars
            }
            val revealed = (charTarget - row.start).coerceIn(0f, row.text.length.toFloat())
            if (revealed <= 0f) return
            scratch.alpha = alpha.roundToInt()
            if (revealed >= row.text.length || row.rtl) {
                canvas.drawText(row.text, placed.x, placed.baseline, scratch)
                return
            }
            val size = row.paint.textSize
            val edge = placed.x + sweepX(row, revealed, emptyList())
            val feather = minOf(size * FEATHER_RATIO, edge - placed.x)
            val top = placed.baseline + row.paint.ascent() - size * HEADROOM_RATIO
            val bottom = placed.baseline + row.paint.descent() + size * 0.1f
            val save = canvas.saveLayer(0f, top, layout.width.toFloat(), bottom, null)
            canvas.clipRect(0f, top, edge + feather, bottom)
            canvas.drawText(row.text, placed.x, placed.baseline, scratch)
            if (feather > 0.5f) {
                fade.shader = LinearGradient(
                    edge, 0f, edge + feather, 0f,
                    Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, top, layout.width.toFloat(), bottom, fade)
            }
            canvas.restoreToCount(save)
            return
        }

        val posMs = positionMs ?: return
        val timing = line.timing
        val start = line.startMs ?: timing?.timeMs ?: 0L
        val swept = timing != null && timing.isWordSynced && !row.rtl

        if (!swept) {
            val lit = if (posMs >= start) 1f else UNSUNG_ALPHA
            scratch.set(row.paint)
            scratch.alpha = (alpha * lit).roundToInt()
            canvas.drawText(row.text, placed.x, placed.baseline, scratch)
            return
        }
        timing!!
        val revealedInLine = if (row.isSub) {
            val lead = timing.text.length.coerceAtLeast(1)
            (timing.revealedChars(posMs) / lead).coerceIn(0f, 1f) * (line.subText?.length ?: 0)
        } else {
            timing.revealedChars(posMs)
        }
        val revealed = (revealedInLine - row.start).coerceIn(0f, row.text.length.toFloat())
        val sung = posMs >= timing.endMs
        val dim = if (sung) 1f else UNSUNG_ALPHA
        val lifts = !row.isSub

        scratch.set(row.paint)
        scratch.alpha = (alpha * dim).roundToInt()
        drawPieces(canvas, placed, scratch, posMs, timing, lifts, bloom = false)
        if (revealed <= 0f || (sung && revealed >= row.text.length)) return

        scratch.alpha = alpha.roundToInt()
        if (revealed >= row.text.length) {
            drawPieces(canvas, placed, scratch, posMs, timing, lifts, bloom = true)
            return
        }
        val size = row.paint.textSize
        val edge = placed.x + sweepX(row, revealed, if (row.isSub) emptyList() else timing.sweepSpans)
        val feather = minOf(size * FEATHER_RATIO, edge - placed.x)
        val top = placed.baseline + row.paint.ascent() - size * HEADROOM_RATIO
        val bottom = placed.baseline + row.paint.descent() + size * 0.1f
        val save = canvas.saveLayer(0f, top, layout.width.toFloat(), bottom, null)
        canvas.clipRect(0f, top, edge + feather, bottom)
        drawPieces(canvas, placed, scratch, posMs, timing, lifts, bloom = true)
        if (feather > 0.5f) {
            fade.shader = LinearGradient(
                edge, 0f, edge + feather, 0f,
                Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, top, layout.width.toFloat(), bottom, fade)
        }
        canvas.restoreToCount(save)
    }

    private fun drawPieces(
        canvas: Canvas,
        placed: PlacedRow,
        paint: Paint,
        positionMs: Long,
        timing: LyricLine,
        lifts: Boolean,
        bloom: Boolean,
    ) {
        val row = placed.row
        val text = row.text
        if (!lifts) {
            canvas.drawText(text, placed.x, placed.baseline, paint)
            return
        }
        val size = paint.textSize
        val rise = size * RISE_RATIO
        val rowStart = row.start
        val rowEnd = rowStart + text.length
        fun run(from: Int, to: Int, dy: Float) {
            if (to <= from) return
            canvas.drawText(text, from, to, placed.x + paint.measureText(text, 0, from), placed.baseline + dy, paint)
        }
        var cursor = 0
        timing.wordSpans.forEachIndexed { index, span ->
            val from = maxOf(span.first, rowStart) - rowStart
            val to = minOf(span.last + 1, rowEnd) - rowStart
            if (to <= from) return@forEachIndexed
            run(cursor, from, 0f)
            val grow = timing.growingAt(index)
            if (grow != null && positionMs >= grow.startMs && positionMs <= grow.restsAtMs) {
                for (k in from until to) {
                    val letter = rowStart + k - span.first
                    grow.sampleInto(letter, positionMs, growth)
                    val left = placed.x + paint.measureText(text, 0, k)
                    val w = paint.measureText(text, k, k + 1)
                    val cx = left + w / 2f + growth.shift * size
                    val y = placed.baseline - growth.rise * rise
                    canvas.save()
                    canvas.scale(growth.scale, growth.scale, cx, y)
                    if (bloom && growth.bloom > 0.01f) {
                        glow.set(paint)
                        glow.alpha = (paint.alpha * growth.bloom.coerceAtMost(1f)).roundToInt()
                        glow.maskFilter = BlurMaskFilter(size * GLOW_RATIO, BlurMaskFilter.Blur.NORMAL)
                        canvas.drawText(text, k, k + 1, cx - w / 2f, y, glow)
                    }
                    canvas.drawText(text, k, k + 1, cx - w / 2f, y, paint)
                    canvas.restore()
                }
            } else {
                run(from, to, -timing.wordLift(index, positionMs) * rise)
            }
            cursor = to
        }
        run(cursor, text.length, 0f)
    }

    private fun sweepX(row: Row, chars: Float, spans: List<IntRange>): Float {
        val text = row.text
        val paint = row.paint
        val at = row.start + chars
        val piece = spans.firstOrNull { at >= it.first && at < it.last + 1 }
        if (piece != null && piece.first >= row.start && piece.last + 1 <= row.start + text.length) {
            val from = paint.measureText(text, 0, piece.first - row.start)
            val to = paint.measureText(text, 0, piece.last + 1 - row.start)
            return from + (to - from) * (at - piece.first) / (piece.last + 1 - piece.first)
        }
        val k = chars.toInt().coerceIn(0, text.length)
        val here = paint.measureText(text, 0, k)
        val next = paint.measureText(text, 0, (k + 1).coerceAtMost(text.length))
        return here + (next - here) * (chars - k)
    }
}

// ── Backdrop Rendering & Color Extraction ────────────────────────────────────

/**
 * Renders the still backdrop for [LyricsShareVideo] when no looping Canvas clip is used.
 */
internal suspend fun renderLyricsShareBackdrop(
    context: Context,
    card: LyricsShareRequest,
    height: Int,
    blurredCoverBackdrop: Boolean = true,
): Bitmap = withContext(Dispatchers.Default) {
    val cover = if (blurredCoverBackdrop) card.artworkUrl?.let { loadBitmap(context, it) } else null
    val bitmap = Bitmap.createBitmap(CARD_W, height, Bitmap.Config.ARGB_8888)
    drawShareBackdrop(Canvas(bitmap), card, cover, height.toFloat(), blurredCoverBackdrop)
    bitmap
}

private fun drawShareBackdrop(
    canvas: Canvas,
    card: LyricsShareRequest,
    cover: Bitmap?,
    height: Float,
    blurredCoverBackdrop: Boolean,
): Bitmap? {
    if (blurredCoverBackdrop && cover != null) {
        return drawBlurredCoverBackdrop(canvas, cover, height)
    }
    drawPlayerBackdrop(canvas, card.backdrop, height)
    return null
}

/**
 * High-radius software Gaussian-look blur of [cover] across `CARD_W × height`,
 * matching the soft translucent depth of Reference 2.
 */
private fun drawBlurredCoverBackdrop(canvas: Canvas, cover: Bitmap, height: Float): Bitmap {
    val smallW = 160
    val smallH = (smallW * height / CARD_W).roundToInt().coerceIn(120, 320)
    val work = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
    val workCanvas = Canvas(work)
    val src = if (cover.config == Bitmap.Config.HARDWARE) {
        cover.copy(Bitmap.Config.ARGB_8888, false) ?: cover
    } else {
        cover
    }
    val scale = maxOf(smallW / src.width.toFloat(), smallH / src.height.toFloat())
    val sw = src.width * scale
    val sh = src.height * scale
    val dstSmall = RectF((smallW - sw) / 2f, (smallH - sh) / 2f, (smallW + sw) / 2f, (smallH + sh) / 2f)
    workCanvas.drawBitmap(src, null, dstSmall, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

    stackBlur(work, radius = 22)

    val full = Bitmap.createBitmap(CARD_W, height.roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val fullCanvas = Canvas(full)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    fullCanvas.drawBitmap(work, null, RectF(0f, 0f, CARD_W.toFloat(), height), paint)
    // Atmospheric dark veil + soft vignette so frosted cards & white type read crisply.
    val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            CARD_W / 2f,
            height * 0.44f,
            maxOf(CARD_W.toFloat(), height) * 0.72f,
            intArrayOf(0x30000000, 0x6A000000),
            floatArrayOf(0.15f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    fullCanvas.drawRect(0f, 0f, CARD_W.toFloat(), height, scrim)
    canvas.drawBitmap(full, 0f, 0f, paint)
    return full
}

/** Fast in-place StackBlur on a small ARGB_8888 bitmap (API 26+ safe, zero dependencies). */
private fun stackBlur(bitmap: Bitmap, radius: Int) {
    val r = radius.coerceIn(1, 40)
    val w = bitmap.width
    val h = bitmap.height
    val pix = IntArray(w * h)
    bitmap.getPixels(pix, 0, w, 0, 0, w, h)

    val wm = w - 1
    val hm = h - 1
    val wh = w * h
    val div = r + r + 1
    val rArr = IntArray(wh)
    val gArr = IntArray(wh)
    val bArr = IntArray(wh)
    val vmin = IntArray(maxOf(w, h))
    var divsum = (div + 1) shr 1
    divsum *= divsum
    val dv = IntArray(256 * divsum)
    for (i in 0 until 256 * divsum) dv[i] = i / divsum

    var yw = 0
    var yi = 0
    val stack = Array(div) { IntArray(3) }
    val r1 = r + 1

    for (y in 0 until h) {
        var rinsum = 0
        var ginsum = 0
        var binsum = 0
        var routsum = 0
        var goutsum = 0
        var boutsum = 0
        var rsum = 0
        var gsum = 0
        var bsum = 0
        for (i in -r..r) {
            val p = pix[yi + minOf(wm, maxOf(i, 0))]
            val sir = stack[i + r]
            sir[0] = (p and 0xff0000) shr 16
            sir[1] = (p and 0x00ff00) shr 8
            sir[2] = p and 0x0000ff
            val rbs = r1 - abs(i)
            rsum += sir[0] * rbs
            gsum += sir[1] * rbs
            bsum += sir[2] * rbs
            if (i > 0) {
                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]
            } else {
                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]
            }
        }
        var stackpointer = r
        for (x in 0 until w) {
            rArr[yi] = dv[rsum]
            gArr[yi] = dv[gsum]
            bArr[yi] = dv[bsum]
            rsum -= routsum
            gsum -= goutsum
            bsum -= boutsum
            val stackstart = stackpointer - r + div
            var sir = stack[stackstart % div]
            routsum -= sir[0]
            goutsum -= sir[1]
            boutsum -= sir[2]
            if (y == 0) vmin[x] = minOf(x + r + 1, wm)
            val p = pix[yw + vmin[x]]
            sir[0] = (p and 0xff0000) shr 16
            sir[1] = (p and 0x00ff00) shr 8
            sir[2] = p and 0x0000ff
            rinsum += sir[0]
            ginsum += sir[1]
            binsum += sir[2]
            rsum += rinsum
            gsum += ginsum
            bsum += binsum
            stackpointer = (stackpointer + 1) % div
            sir = stack[stackpointer % div]
            routsum += sir[0]
            goutsum += sir[1]
            boutsum += sir[2]
            rinsum -= sir[0]
            ginsum -= sir[1]
            binsum -= sir[2]
            yi++
        }
        yw += w
    }

    for (x in 0 until w) {
        var rinsum = 0
        var ginsum = 0
        var binsum = 0
        var routsum = 0
        var goutsum = 0
        var boutsum = 0
        var rsum = 0
        var gsum = 0
        var bsum = 0
        var yp = -r * w
        for (i in -r..r) {
            yi = maxOf(0, yp) + x
            val sir = stack[i + r]
            sir[0] = rArr[yi]
            sir[1] = gArr[yi]
            sir[2] = bArr[yi]
            val rbs = r1 - abs(i)
            rsum += rArr[yi] * rbs
            gsum += gArr[yi] * rbs
            bsum += bArr[yi] * rbs
            if (i > 0) {
                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]
            } else {
                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]
            }
            if (i < hm) yp += w
        }
        yi = x
        var stackpointer = r
        for (y in 0 until h) {
            pix[yi] = 0xFF000000.toInt() or (dv[rsum] shl 16) or (dv[gsum] shl 8) or dv[bsum]
            rsum -= routsum
            gsum -= goutsum
            bsum -= boutsum
            val stackstart = stackpointer - r + div
            var sir = stack[stackstart % div]
            routsum -= sir[0]
            goutsum -= sir[1]
            boutsum -= sir[2]
            if (x == 0) vmin[y] = minOf(y + r1, hm) * w
            val p = x + vmin[y]
            sir[0] = rArr[p]
            sir[1] = gArr[p]
            sir[2] = bArr[p]
            rinsum += sir[0]
            ginsum += sir[1]
            binsum += sir[2]
            rsum += rinsum
            gsum += ginsum
            bsum += binsum
            stackpointer = (stackpointer + 1) % div
            sir = stack[stackpointer % div]
            routsum += sir[0]
            goutsum += sir[1]
            boutsum += sir[2]
            rinsum -= sir[0]
            ginsum -= sir[1]
            binsum -= sir[2]
            yi += w
        }
    }
    bitmap.setPixels(pix, 0, w, 0, 0, w, h)
}

/**
 * Picks a rich, readable dark surface color from [cover] for the Spotify-style
 * Classic card, falling back to Spotify charcoal `#191919` for monochrome covers.
 */
private fun extractCardSurfaceColor(cover: Bitmap?): Int {
    if (cover == null) return DEFAULT_CLASSIC_SURFACE
    val src = if (cover.config == Bitmap.Config.HARDWARE) {
        cover.copy(Bitmap.Config.ARGB_8888, false) ?: return DEFAULT_CLASSIC_SURFACE
    } else {
        cover
    }
    val palette = runCatching { Palette.from(src).generate() }.getOrNull() ?: return DEFAULT_CLASSIC_SURFACE
    val swatch = palette.darkVibrantSwatch
        ?: palette.darkMutedSwatch
        ?: palette.vibrantSwatch
        ?: palette.mutedSwatch
        ?: palette.dominantSwatch
        ?: return DEFAULT_CLASSIC_SURFACE
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(swatch.rgb, hsl)
    if (hsl[1] < 0.14f) return DEFAULT_CLASSIC_SURFACE
    hsl[1] = hsl[1].coerceAtMost(0.58f)
    hsl[2] = hsl[2].coerceIn(0.14f, 0.26f)
    return ColorUtils.HSLToColor(hsl)
}

private fun drawRoundedCover(
    canvas: Canvas,
    cover: Bitmap?,
    fallback: String,
    x: Float,
    y: Float,
    size: Float,
    radius: Float,
) {
    val bounds = RectF(x, y, x + size, y + size)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (cover != null) {
        val scale = size / minOf(cover.width, cover.height).toFloat()
        val matrix = android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                x - (cover.width * scale - size) / 2f,
                y - (cover.height * scale - size) / 2f,
            )
        }
        paint.shader = android.graphics.BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { setLocalMatrix(matrix) }
        canvas.drawRoundRect(bounds, radius, radius, paint)
        paint.shader = null
    } else {
        val hue = (fallback.hashCode().toFloat() % 360f + 360f) % 360f
        paint.color = ColorUtils.HSLToColor(floatArrayOf(hue, 0.55f, 0.45f))
        canvas.drawRoundRect(bounds, radius, radius, paint)
    }
}

private fun drawGlassBrandPill(
    canvas: Canvas,
    context: Context,
    type: Fonts,
    centerX: Float,
    centerY: Float,
) {
    val labelPaint = type.body(26f, 0xE6FFFFFF.toInt(), bold = true)
    val textW = labelPaint.measureText(BRAND)
    val mark = runCatching { ResourcesCompat.getDrawable(context.resources, R.drawable.ic_logo, null) }.getOrNull()
    val markH = 22f
    val markW = if (mark != null) markH * mark.intrinsicWidth / mark.intrinsicHeight.coerceAtLeast(1) else 0f
    val gap = if (mark != null) 10f else 0f
    val padX = 28f
    val pillW = padX * 2f + markW + gap + textW
    val pillH = 52f
    val pill = RectF(centerX - pillW / 2f, centerY - pillH / 2f, centerX + pillW / 2f, centerY + pillH / 2f)

    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        color = 0x45FFFFFF
    }
    canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, fill)
    canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, rim)

    var drawX = pill.left + padX
    val baseline = centerY - (labelPaint.ascent() + labelPaint.descent()) / 2f
    if (mark != null) {
        val markTop = centerY - markH / 2f
        mark.setTint(0xE6FFFFFF.toInt())
        mark.setBounds(drawX.roundToInt(), markTop.roundToInt(), (drawX + markW).roundToInt(), (markTop + markH).roundToInt())
        mark.draw(canvas)
        drawX += markW + gap
    }
    canvas.drawText(BRAND, drawX, baseline, labelPaint)
}

private fun drawPlayerBackdrop(canvas: Canvas, backdrop: ImageBitmap?, height: Float) {
    canvas.drawColor(Color.BLACK)
    val source = backdrop?.asAndroidBitmap() ?: return
    val image = if (source.config == Bitmap.Config.HARDWARE) {
        source.copy(Bitmap.Config.ARGB_8888, false) ?: return
    } else {
        source
    }
    val scale = maxOf(CARD_W / image.width.toFloat(), height / image.height)
    val w = image.width * scale
    val h = image.height * scale
    val dst = RectF((CARD_W - w) / 2f, (height - h) / 2f, (CARD_W + w) / 2f, (height + h) / 2f)
    canvas.drawBitmap(image, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
}

private fun formatGlassClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.ROOT, "%d:%02d", mins, secs)
    }
}

// ── Fitting ────────────────────────────────────────────────────────────────

internal class Row internal constructor(
    val text: String,
    val paint: Paint,
    val height: Float,
    val gapBefore: Float,
    val centered: Boolean = false,
    val isGap: Boolean = false,
    val line: Int = -1,
    val start: Int = 0,
    val isSub: Boolean = false,
    val rtl: Boolean = false,
)

private class Plan(val rows: List<Row>, val ascent: Float) {
    val content: Float
        get() = ascent + rows.fold(0f) { total, row -> total + row.gapBefore + row.height }
}

private fun scrollingPlan(
    type: Fonts,
    lines: List<LyricsShareLine>,
    room: Float,
    width: Float,
    ladder: FloatArray,
    sampleLines: Int,
): Plan {
    val nonGap = lines.filterNot { it.isGap }
    if (nonGap.size <= sampleLines) {
        return fittestPlan(type, lines, room, width, ladder)
    }
    val sample = nonGap.take(sampleLines)
    val chosenSize = fittestSize(type, sample, room, width, ladder)
    return planAt(type, lines, chosenSize, width)
}

private fun fittestSize(
    type: Fonts,
    lines: List<LyricsShareLine>,
    room: Float,
    width: Float = CARD_CONTENT_W,
    ladder: FloatArray = FIT_LADDER,
): Float {
    for (size in ladder) {
        if (planAt(type, lines, size, width).content <= room) return size
    }
    return ladder.last()
}

private fun fittestPlan(
    type: Fonts,
    lines: List<LyricsShareLine>,
    room: Float,
    width: Float = CARD_CONTENT_W,
    ladder: FloatArray = FIT_LADDER,
): Plan = planAt(type, lines, fittestSize(type, lines, room, width, ladder), width)

private fun planAt(type: Fonts, lines: List<LyricsShareLine>, size: Float, width: Float): Plan {
    val primary = type.heading(size, Color.WHITE).apply { letterSpacing = TRACKING }
    val subSize = (size * SUB_RATIO).coerceAtLeast(SUB_FLOOR)
    val secondary = type.heading(subSize, SUB_COLOR).apply { letterSpacing = SUB_TRACKING }

    val rows = mutableListOf<Row>()
    lines.forEachIndexed { index, line ->
        if (line.isGap) {
            val marker = type.body(size * 0.65f, 0x66FFFFFF.toInt())
            val markerHeight = marker.descent() - marker.ascent()
            rows += Row("(...)", marker, markerHeight, 0f, isGap = true, line = index)
            return@forEachIndexed
        }
        var firstOfLine = true
        fun add(text: String, paint: Paint, height: Float, start: Int, isSub: Boolean, rtl: Boolean) {
            val gap = when {
                rows.isEmpty() -> 0f
                firstOfLine && index > 0 -> size * 0.55f
                else -> 0f
            }
            rows += Row(text, paint, height, gap, line = index, start = start, isSub = isSub, rtl = rtl)
            firstOfLine = false
        }
        fun rows(source: String, paint: Paint, height: Float, isSub: Boolean) {
            val rtl = isRtl(source)
            var cursor = 0
            wrap(source, paint, width).forEach { piece ->
                val at = source.indexOf(piece, cursor).takeIf { it >= 0 } ?: cursor
                cursor = at + piece.length
                add(piece, paint, height, at, isSub, rtl)
            }
        }
        rows(line.text, primary, size * LEAD, isSub = false)
        val sub = line.subText
        if (!sub.isNullOrBlank() && sub != line.text) {
            rows(sub, secondary, subSize * SUB_LEAD, isSub = true)
        }
    }
    return Plan(rows, -primary.ascent())
}

private fun wrap(text: String, paint: Paint, width: Float): List<String> {
    val source = text.trim()
    if (source.isEmpty()) return listOf("")

    val out = mutableListOf<String>()
    var rest = source
    while (rest.isNotEmpty()) {
        val fit = paint.breakText(rest, true, width, null)
        if (fit <= 0) {
            out += rest
            break
        }
        val space = rest.lastIndexOf(' ', fit - 1)
        val take = if (space > 0 && fit < rest.length) space else fit
        if (take <= 0) {
            out += rest
            break
        }
        out += rest.substring(0, take).trimEnd()
        rest = rest.substring(take).trimStart()
    }
    return out.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
}

// ── Card geometry ──────────────────────────────────────────────────────────

private const val CARD_W = 1080
private const val MAX_CARD_H = 1920f
private const val CARD_MARGIN = 72f
private const val CARD_CONTENT_W = CARD_W - CARD_MARGIN * 2
private const val LOGO_GAP = 20f
private const val BRAND = "Musify"
private const val HEADER_BASELINE = 132f
private const val HEADER_BOTTOM = 170f
private const val GAP_ABOVE_BODY = 20f
private const val GAP_BELOW_BODY = 20f
private const val FOOTER_THUMB = 160f
private const val FOOTER_PAD = 96f
private const val SUB_FLOOR = 24f

// Glass Player constants (Reference 2 proportions)
private const val GLASS_COMPACT_H = 1260f
private const val GLASS_PANEL_W = 824f
private const val GLASS_PAD = 54f
private const val GLASS_RADIUS = 56f
private const val GLASS_ART_STORY = 510f
private const val GLASS_ART_COMPACT = 390f
private const val GLASS_ART_RADIUS = 30f
private const val GLASS_LYRIC_VIEWPORT_STORY = 380f
private const val GLASS_LYRIC_VIEWPORT_COMPACT = 340f
private val GLASS_LADDER = floatArrayOf(50f, 46f, 42f, 38f, 34f)

// Classic Card constants (Reference 1 proportions)
private const val CLASSIC_STORY_W = 870f
private const val DEFAULT_CLASSIC_SURFACE = 0xFF191919.toInt()
private val CLASSIC_LADDER = floatArrayOf(68f, 62f, 56f, 50f, 44f, 38f)

// Animation ratios matching PlayerLyrics
private const val UNSUNG_ALPHA = 0.45f
private val LINE_FALLOFF = floatArrayOf(1f, 0.8f, 0.7f, 0.58f, 0.46f)
private const val FEATHER_RATIO = 30f / 34f
private const val RISE_RATIO = 2f / 34f
private const val HEADROOM_RATIO = 0.35f
private const val GLOW_RATIO = 6f / 34f
private const val SCROLL_GLIDE_MS = 380f

private fun isRtl(text: String): Boolean =
    !java.text.Bidi(text, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight()

private const val GAP_MARKER_OFFSET = 0.18f
private val FIT_LADDER = floatArrayOf(96f, 88f, 80f, 72f, 64f, 56f, 50f, 44f, 38f, 32f)

private const val STORY_PANEL_W = 760f
private const val STORY_PANEL_MAX_H = 1280f
private const val STORY_PAD = 52f
private const val STORY_RADIUS = 44f
private const val STORY_THUMB = 128f
private const val STORY_BAND_PAD = 40f
private val STORY_LADDER = floatArrayOf(60f, 56f, 52f, 48f, 44f, 40f, 36f, 32f)

private const val TRACKING = -0.7f / 34f
private const val SUB_TRACKING = -0.7f / 20f
private const val LEAD = 41f / 34f
private const val SUB_LEAD = 25f / 20f
private const val SUB_RATIO = 20f / 34f
private val SUB_COLOR = 0xD9FFFFFF.toInt()
