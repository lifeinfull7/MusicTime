package com.musictime.player

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

class DirectionalSwipeHost(context: Context) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    // Decide direction early (~35% of touchSlop) BEFORE ViewPager2 reaches its own touchSlop,
    // while keeping ViewPager2 unblocked on ACTION_DOWN so light horizontal flicks always work!
    private val detectSlop = (touchSlop * 0.35f).coerceAtLeast(6f)
    private var startX = 0f
    private var startY = 0f
    private var lockedAxis = 0 // 0 = undecided, 1 = horizontal, 2 = vertical

    private fun canViewScrollVerticallyRecursive(view: View, dir: Int): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view.canScrollVertically(dir) || view.canScrollVertically(-dir)) return true
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                if (canViewScrollVerticallyRecursive(view.getChildAt(i), dir)) return true
            }
        }
        return false
    }

    private fun canVisibleChildScrollVertically(rawDy: Float): Boolean {
        val dir = if (rawDy > 0f) -1 else 1
        for (i in 0 until childCount) {
            if (canViewScrollVerticallyRecursive(getChildAt(i), dir)) return true
        }
        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                lockedAxis = 0
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_MOVE -> {
                if (lockedAxis == 0) {
                    val rawDx = ev.x - startX
                    val rawDy = ev.y - startY
                    val dx = abs(rawDx)
                    val dy = abs(rawDy)
                    if (dx > detectSlop || dy > detectSlop) {
                        if (dy > dx * 1.2f && canVisibleChildScrollVertically(rawDy)) {
                            // Clear vertical scroll on a scrollable list -> lock out ViewPager2
                            lockedAxis = 2
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            // Horizontal swipe (or non-scrollable short list) -> let ViewPager2 flip effortlessly
                            lockedAxis = 1
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                } else if (lockedAxis == 2) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lockedAxis = 0
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
