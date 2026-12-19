package com.musictime.player

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

class DirectionalSwipeHost(context: Context) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val detectSlop = (touchSlop * 0.45f).coerceAtLeast(6f)
    private var startX = 0f
    private var startY = 0f
    private var gestureLocked = false

    var activeScrollableProvider: (() -> View?)? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                gestureLocked = false
                // Do NOT block ViewPager2 on ACTION_DOWN so horizontal swipes receive every pixel from start!
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureLocked) {
                    val dx = ev.x - startX
                    val dy = ev.y - startY
                    val adx = abs(dx)
                    val ady = abs(dy)
                    if (adx > detectSlop || ady > detectSlop) {
                        gestureLocked = true
                        val child = activeScrollableProvider?.invoke()
                        val canScrollVert = if (child != null) {
                            val dir = if (dy > 0f) -1 else 1
                            child.canScrollVertically(dir) || child.canScrollVertically(-dir)
                        } else {
                            true
                        }
                        if (ady > adx * 1.15f && canScrollVert) {
                            // Clear vertical gesture -> lock ViewPager2 out so list never drifts sideways
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            // Horizontal (or non-scrollable list) -> let ViewPager2 switch pages effortlessly
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureLocked = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onInterceptTouchEvent(ev)
    }
}
