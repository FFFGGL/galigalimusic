package com.galigalimusic.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 悬浮歌词视图（单行）。
 *
 * 展开态：半透明圆角底 + 一行当前歌词（超长省略）+ 可选歌名小字；
 * 收起态（点击后）：只留一个半透明小圆点，相当于“隐藏”，再点一次展开。
 * 拖动：由 [onDrag] 回调把位移交给宿主（WindowManager）更新坐标，
 * 位移未超过 touchSlop 视为点击。
 */
class FloatingLyricsView(context: Context) : View(context) {

    /** 当前歌词行（空 = 显示占位符） */
    var line: String = ""
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    /** 歌名（展开态第二行小字；空则不画） */
    var title: String = ""
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    /** 播放状态：暂停时文字降透明度，方便一眼看出没在播 */
    var playing: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** true = 展开（显示歌词）；false = 收起（只留小圆点） */
    var expanded: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    var onTap: (() -> Unit)? = null
    var onDrag: ((dx: Float, dy: Float) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
        textSize = sp(16f)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        textSize = sp(11f)
    }
    private val rect = RectF()
    private val padH = dp(14f)
    private val padV = dp(8f)
    private val gap = dp(2f)
    private val corner = dp(18f)
    private val dotSize = dp(20f)
    private val minWidth = dp(48f)
    private val maxWidth = resources.displayMetrics.widthPixels * 0.9f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var shownLine: String = ""
    private var shownTitle: String = ""
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    fun setData(line: String, title: String, playing: Boolean) {
        this.line = line
        this.title = title
        this.playing = playing
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!expanded) {
            setMeasuredDimension(dotSize.toInt(), dotSize.toInt())
            return
        }
        val avail = max(0f, maxWidth - padH * 2)
        val rawLine = when {
            line.isNotBlank() -> line
            playing -> "♪"
            else -> "已暂停"
        }
        shownLine = TextUtils.ellipsize(rawLine, textPaint, avail, TextUtils.TruncateAt.END).toString()
        shownTitle = if (title.isBlank()) {
            ""
        } else {
            TextUtils.ellipsize(title, titlePaint, avail, TextUtils.TruncateAt.END).toString()
        }
        val textWidth = max(textPaint.measureText(shownLine), titlePaint.measureText(shownTitle))
        val lineHeight = textPaint.fontMetrics.let { it.descent - it.ascent }
        var height = padV * 2 + lineHeight
        if (shownTitle.isNotEmpty()) {
            height += gap + titlePaint.fontMetrics.let { it.descent - it.ascent }
        }
        setMeasuredDimension(min(max(textWidth + padH * 2, minWidth), maxWidth).toInt(), height.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (!expanded) {
            canvas.drawCircle(w / 2f, h / 2f, min(w, h) / 2f, bgPaint)
            return
        }
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, corner, corner, bgPaint)
        textPaint.alpha = if (playing) 255 else 140
        titlePaint.alpha = if (playing) 204 else 120
        val lineMetrics = textPaint.fontMetrics
        val lineHeight = lineMetrics.descent - lineMetrics.ascent
        canvas.drawText(shownLine, padH, padV - lineMetrics.ascent, textPaint)
        if (shownTitle.isNotEmpty()) {
            val titleMetrics = titlePaint.fontMetrics
            canvas.drawText(
                shownTitle,
                padH,
                padV + lineHeight + gap - titleMetrics.ascent,
                titlePaint,
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging &&
                    (abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop)
                ) {
                    dragging = true
                }
                if (dragging) {
                    onDrag?.invoke(event.rawX - lastX, event.rawY - lastY)
                }
                lastX = event.rawX
                lastY = event.rawY
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    onTap?.invoke()
                    performClick()
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
