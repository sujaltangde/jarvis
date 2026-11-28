package com.jarvis.assistant.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.TextView
import com.jarvis.assistant.R
import com.jarvis.assistant.assistant.ChatLog

class ChatAdapter(private val log: ChatLog) : BaseAdapter() {
    override fun getCount(): Int = log.all().size
    override fun getItem(position: Int): ChatLog.Message = log.all()[position]
    override fun getItemId(position: Int): Long = getItem(position).id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_chat, parent, false)
        val bubble = view.findViewById<TextView>(R.id.bubble)
        val msg = getItem(position)
        bubble.text = msg.text
        val lp = bubble.layoutParams as FrameLayout.LayoutParams
        when (msg.role) {
            ChatLog.Role.USER -> {
                lp.gravity = Gravity.END
                bubble.setBackgroundResource(R.drawable.bubble_user)
                bubble.textSize = 15f
            }
            ChatLog.Role.JARVIS -> {
                lp.gravity = Gravity.START
                bubble.setBackgroundResource(R.drawable.bubble_jarvis)
                bubble.textSize = 15f
            }
            ChatLog.Role.INFO -> {
                lp.gravity = Gravity.CENTER_HORIZONTAL
                bubble.setBackgroundResource(R.drawable.bubble_info)
                bubble.textSize = 12f
            }
        }
        bubble.layoutParams = lp
        return view
    }
}
