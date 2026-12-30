package com.workbuddy.wordbook

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/** 流式布局：胶囊标签放不下自动换行 */
class FlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    private val hGap = 12
    private val vGap = 10

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
        var lineWidth = 0
        var lineHeight = 0
        var totalHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            if (lineWidth + child.measuredWidth > maxWidth - paddingLeft - paddingRight &&
                lineWidth > 0) {
                totalHeight += lineHeight + vGap
                lineWidth = 0
                lineHeight = 0
            }
            lineWidth += child.measuredWidth + hGap
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
        totalHeight += lineHeight
        setMeasuredDimension(
            resolveSize(maxWidth, widthMeasureSpec),
            resolveSize(totalHeight + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (x + child.measuredWidth > width - paddingRight && x > paddingLeft) {
                x = paddingLeft
                y += rowHeight + vGap
                rowHeight = 0
            }
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth + hGap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }
}
