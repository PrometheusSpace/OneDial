package org.fossify.phone.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.fossify.phone.R
import org.fossify.phone.helpers.CallRecordingItem
import org.fossify.phone.helpers.CallRecordingsHelper

class CallRecordingsAdapter(
    private var items: List<CallRecordingItem> = emptyList(),
    private val onItemClick: (CallRecordingItem) -> Unit
) : RecyclerView.Adapter<CallRecordingsAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val playBadge: TextView = view.findViewById(R.id.recording_play_badge)
        val title: TextView = view.findViewById(R.id.recording_title)
        val subtitle: TextView = view.findViewById(R.id.recording_subtitle)
        val duration: TextView = view.findViewById(R.id.recording_duration)
    }

    fun updateItems(newItems: List<CallRecordingItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_call_recording, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val isPlaying = CallRecordingsHelper.playingUri == item.uri
        holder.title.text = item.displayName
        holder.subtitle.text = item.formattedDate()
        holder.duration.text = item.formattedDuration()
        holder.playBadge.text = if (isPlaying) "■" else "▶"
        holder.itemView.setOnClickListener { onItemClick(item) }
    }

    override fun getItemCount(): Int = items.size
}
