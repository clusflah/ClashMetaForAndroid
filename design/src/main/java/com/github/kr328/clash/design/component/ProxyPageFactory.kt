package com.github.kr328.clash.design.component

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.view.VerticalScrollableHost

class ProxyPageFactory(private val config: ProxyViewConfig) {
    class Holder(
        val recyclerView: RecyclerView,
        val root: View,
    ) : RecyclerView.ViewHolder(root)

    private val childrenPool = RecyclerView.RecycledViewPool()

    fun newInstance(): Holder {
        val root = VerticalScrollableHost(config.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val recyclerView = ProxyGridRecyclerView(config.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        root.addView(recyclerView)

        recyclerView.apply {
            layoutManager = GridLayoutManager(config.context, 6).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        var grids = 0
                        when (config.proxyLine) {
                            2 -> grids = 3
                            3 -> grids = 2
                        }
                        return if (config.proxyLine == 1) 6 else grids
                    }
                }
            }

            setRecycledViewPool(childrenPool)

            clipToPadding = false
        }

        return Holder(recyclerView, root).apply {
            root.tag = this
        }
    }

    fun fromRoot(root: View): Holder {
        return root.tag!! as Holder
    }

    /**
     * Android TV D-pad boundary-locking RecyclerView for the proxy node grid.
     * Prevents pressing LEFT at column 0 or RIGHT at the last column from escaping
     * out of the grid back to the top toolbar / ViewPager / FAB.
     */
    private class ProxyGridRecyclerView(context: Context) : RecyclerView(context) {
        override fun focusSearch(focused: View?, direction: Int): View? {
            if (focused == null) return super.focusSearch(focused, direction)

            val lm = layoutManager as? GridLayoutManager ?: return super.focusSearch(focused, direction)
            val holder = findContainingViewHolder(focused) ?: return super.focusSearch(focused, direction)
            val pos = holder.bindingAdapterPosition
            val itemCount = adapter?.itemCount ?: 0
            if (pos == NO_POSITION || itemCount <= 0) {
                return super.focusSearch(focused, direction)
            }

            val spanCount = lm.spanCount
            val lookup = lm.spanSizeLookup
            val spanSize = lookup.getSpanSize(pos).coerceAtLeast(1)
            val spanIndex = lookup.getSpanIndex(pos, spanCount)

            return when (direction) {
                View.FOCUS_LEFT -> {
                    if (spanIndex <= 0) {
                        // Lock at left boundary of the grid
                        focused
                    } else {
                        val prevPos = pos - 1
                        lm.findViewByPosition(prevPos) ?: focused
                    }
                }
                View.FOCUS_RIGHT -> {
                    if (spanIndex + spanSize >= spanCount || pos + 1 >= itemCount) {
                        // Lock at right boundary of the grid
                        focused
                    } else {
                        val nextPos = pos + 1
                        lm.findViewByPosition(nextPos) ?: focused
                    }
                }
                View.FOCUS_DOWN -> {
                    val columns = (spanCount / spanSize).coerceAtLeast(1)
                    val targetPos = (pos + columns).coerceAtMost(itemCount - 1)
                    if (pos >= itemCount - 1 || (pos / columns) == ((itemCount - 1) / columns)) {
                        // Lock at bottom row so focus does not jump wildly to FAB or top bar
                        focused
                    } else {
                        val targetView = lm.findViewByPosition(targetPos)
                        if (targetView != null) {
                            targetView
                        } else {
                            scrollToPosition(targetPos)
                            super.focusSearch(focused, direction) ?: focused
                        }
                    }
                }
                else -> super.focusSearch(focused, direction)
            }
        }
    }
}
