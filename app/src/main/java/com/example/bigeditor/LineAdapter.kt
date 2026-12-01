package com.example.bigeditor

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class LineAdapter(private val onTap: (Int) -> Unit) : RecyclerView.Adapter<LineAdapter.VH>() {
    class VH(v: android.view.View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.num)
        val txt: TextView = v.findViewById(R.id.txt)
    }
    private var session: FileSession? = null
    private var shown = 0

    fun setSession(s: FileSession?) { session = s; shown = s?.readyLines ?: 0; notifyDataSetChanged() }
    fun refresh() {
        val c = session?.readyLines ?: return
        if (c > shown) { val old = shown; shown = c; notifyItemRangeInserted(old, c - old) }
    }
    fun invalidate(i: Int) { notifyItemChanged(i) }

    override fun getItemCount() = shown
    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_line, p, false))

    override fun onBindViewHolder(h: VH, pos: Int) {
        val s = session ?: return
        val l = s.line(pos)
        h.num.text = (pos + 1).toString()
        h.txt.text = when {
            l.deleted -> "[line deleted]"
            l.truncated -> l.text + " …[very long line: read-only]"
            else -> Highlighter.apply(l.text, s.lang)
        }
        h.itemView.setBackgroundColor(if (s.edits.containsKey(pos)) 0x33FFC107 else Color.TRANSPARENT)
        h.itemView.setOnClickListener { if (!l.truncated) onTap(pos) }
    }
}
