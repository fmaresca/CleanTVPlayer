package com.frank.cleantvplayer.ui

import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.frank.cleantvplayer.R

/**
 * Draws a sticky section header pinned to the top of a RecyclerView for adapters
 * that expose [StickyHeaderAdapter].
 */
class StickyHeaderItemDecoration(
    private val adapter: StickyHeaderAdapter
) : RecyclerView.ItemDecoration() {

    interface StickyHeaderAdapter {
        fun isHeader(position: Int): Boolean
        fun getHeaderPositionForItem(itemPosition: Int): Int
        fun bindHeaderData(headerView: View, headerPosition: Int)
    }

    private var currentHeaderView: View? = null

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        super.onDrawOver(c, parent, state)
        val topChild = parent.getChildAt(0) ?: return
        val topChildPosition = parent.getChildAdapterPosition(topChild)
        if (topChildPosition == RecyclerView.NO_POSITION) return

        val headerPos = adapter.getHeaderPositionForItem(topChildPosition)
        if (headerPos == RecyclerView.NO_POSITION) return

        val headerView = getHeaderView(parent, headerPos)
        fixLayoutSize(parent, headerView)

        val contactPoint = headerView.bottom
        val childInContact = getChildInContact(parent, contactPoint)
        if (childInContact != null) {
            val contactPos = parent.getChildAdapterPosition(childInContact)
            if (contactPos != RecyclerView.NO_POSITION && adapter.isHeader(contactPos)) {
                moveHeader(c, headerView, childInContact)
                return
            }
        }
        drawHeader(c, headerView)
    }

    private fun getHeaderView(parent: RecyclerView, headerPosition: Int): View {
        val view = currentHeaderView ?: LayoutInflater.from(parent.context)
            .inflate(R.layout.item_epg_header, parent, false)
            .also { currentHeaderView = it }
        adapter.bindHeaderData(view, headerPosition)
        return view
    }

    private fun drawHeader(c: Canvas, header: View) {
        c.save()
        c.translate(0f, 0f)
        header.draw(c)
        c.restore()
    }

    private fun moveHeader(c: Canvas, currentHeader: View, nextHeader: View) {
        c.save()
        c.translate(0f, (nextHeader.top - currentHeader.height).toFloat())
        currentHeader.draw(c)
        c.restore()
    }

    private fun getChildInContact(parent: RecyclerView, contactPoint: Int): View? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.bottom > contactPoint && child.top <= contactPoint) {
                return child
            }
        }
        return null
    }

    private fun fixLayoutSize(parent: ViewGroup, view: View) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(parent.height, View.MeasureSpec.UNSPECIFIED)
        val childWidthSpec = ViewGroup.getChildMeasureSpec(widthSpec, parent.paddingLeft + parent.paddingRight, view.layoutParams.width)
        val childHeightSpec = ViewGroup.getChildMeasureSpec(heightSpec, parent.paddingTop + parent.paddingBottom, view.layoutParams.height)
        view.measure(childWidthSpec, childHeightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
