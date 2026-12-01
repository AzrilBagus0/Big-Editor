package com.example.bigeditor

import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

private class HexH(val t: TextView) : RecyclerView.ViewHolder(t)

object HexDialog {
    fun show(act: AppCompatActivity, s: FileSession, startRow: Int = 0) {
        val rows = ((s.size + 15) / 16).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val rv = RecyclerView(act)
        rv.layoutManager = LinearLayoutManager(act)
        rv.adapter = object : RecyclerView.Adapter<HexH>() {
            override fun getItemCount() = rows
            override fun onCreateViewHolder(p: ViewGroup, v: Int) = HexH(TextView(act).apply {
                typeface = Typeface.MONOSPACE; textSize = 10.5f; setPadding(8, 1, 8, 1)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            override fun onBindViewHolder(h: HexH, pos: Int) {
                val off = pos.toLong() * 16
                val b = s.readBytes(off, 16)
                val sb = StringBuilder(String.format("%08X  ", off))
                for (i in 0 until 16) sb.append(if (i < b.size) String.format("%02X ", b[i]) else "   ")
                sb.append(' ')
                for (x in b) sb.append(if (x.toInt() in 32..126) x.toInt().toChar() else '.')
                h.t.text = sb
            }
        }
        (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(startRow.coerceIn(0, (rows - 1).coerceAtLeast(0)), 0)
        AlertDialog.Builder(act).setTitle("Hex: ${s.name}").setView(rv)
            .setPositiveButton("Close", null)
            .setNeutralButton("Go to offset") { _, _ ->
                val et = EditText(act).apply { hint = "hex offset, e.g. 1F400" }
                AlertDialog.Builder(act).setTitle("Go to offset").setView(et)
                    .setPositiveButton("Go") { _, _ ->
                        val off = et.text.toString().trim().toLongOrNull(16) ?: 0L
                        show(act, s, (off / 16).toInt())
                    }.setNegativeButton("Cancel", null).show()
            }.show()
    }
}
