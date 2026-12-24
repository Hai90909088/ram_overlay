package com.ramdaemon.overlay

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

private const val PAYLOAD_LIVE_VALUE = "live_value"

private fun sameRowIdentity(oldList: List<MemEntry>, newList: List<MemEntry>): Boolean {
    if (oldList.size != newList.size) return false
    for (i in oldList.indices) {
        if (oldList[i].addrHex != newList[i].addrHex ||
            oldList[i].typeName != newList[i].typeName
        ) {
            return false
        }
    }
    return true
}

class ResultAdapter(
    private val onItemClick: (MemEntry) -> Unit
) : RecyclerView.Adapter<ResultAdapter.VH>() {

    private var items: List<MemEntry> = emptyList()
    private var changedPositions: Set<Int> = emptySet()

    fun submit(newItems: List<MemEntry>, highlightChanges: Boolean = false) {
        if (sameRowIdentity(items, newItems)) {
            val prevItems = items
            val prevChanged = changedPositions
            val nextChanged = if (highlightChanges) {
                buildSet {
                    for (i in newItems.indices) {
                        if (prevItems[i].valueStr != newItems[i].valueStr) {
                            add(i)
                        }
                    }
                }
            } else {
                emptySet()
            }
            items = newItems
            changedPositions = nextChanged
            for (i in newItems.indices) {
                val valChanged = prevItems[i].valueStr != newItems[i].valueStr
                val hlChanged = (i in prevChanged) != (i in nextChanged)
                if (valChanged || hlChanged) {
                    notifyItemChanged(i, PAYLOAD_LIVE_VALUE)
                }
            }
            return
        }
        items = newItems
        changedPositions = emptySet()
        notifyDataSetChanged()
    }

    fun getItems(): List<MemEntry> = items

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvAddr: TextView = view.findViewById(R.id.tvResultAddr)
        val tvType: TextView = view.findViewById(R.id.tvResultType)
        val tvVal: TextView = view.findViewById(R.id.tvResultValue)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_scan_result, parent, false)
        return VH(v)
    }

    private fun bindValue(holder: VH, position: Int) {
        val item = items[position]
        holder.tvVal.text = item.valueStr
        val colorRes = if (position in changedPositions) {
            R.color.rd_accent_amber
        } else {
            R.color.rd_accent_emerald
        }
        holder.tvVal.setTextColor(ContextCompat.getColor(holder.itemView.context, colorRes))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvAddr.text = item.addrHex
        holder.tvType.text = item.typeName.ifBlank { "INT" }
        bindValue(holder, position)
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos < items.size) {
                onItemClick(items[pos])
            }
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_LIVE_VALUE)) {
            bindValue(holder, position)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun getItemCount(): Int = items.size
}

class FreezeAdapter(
    private val onDeleteClick: (MemEntry) -> Unit,
    private val onItemClick: (MemEntry) -> Unit,
    private val onFreezeToggle: (MemEntry, Boolean) -> Unit
) : RecyclerView.Adapter<FreezeAdapter.VH>() {

    private var items: List<MemEntry> = emptyList()
    private var changedPositions: Set<Int> = emptySet()

    fun submit(newItems: List<MemEntry>, highlightChanges: Boolean = false) {
        if (sameRowIdentity(items, newItems)) {
            val prevItems = items
            val prevChanged = changedPositions
            val nextChanged = if (highlightChanges) {
                buildSet {
                    for (i in newItems.indices) {
                        if (prevItems[i].valueStr != newItems[i].valueStr) {
                            add(i)
                        }
                    }
                }
            } else {
                emptySet()
            }
            items = newItems
            changedPositions = nextChanged
            for (i in newItems.indices) {
                val valChanged = prevItems[i].valueStr != newItems[i].valueStr
                val hlChanged = (i in prevChanged) != (i in nextChanged)
                if (valChanged || hlChanged) {
                    notifyItemChanged(i, PAYLOAD_LIVE_VALUE)
                }
            }
            return
        }
        items = newItems
        changedPositions = emptySet()
        notifyDataSetChanged()
    }

    fun getItems(): List<MemEntry> = items

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvAddr: TextView = view.findViewById(R.id.tvFreezeAddr)
        val tvType: TextView = view.findViewById(R.id.tvFreezeType)
        val tvVal: TextView = view.findViewById(R.id.tvFreezeValue)
        val cbFreeze: CheckBox = view.findViewById(R.id.cbFreezeActive)
        val btnDelete: Button = view.findViewById(R.id.btnFreezeDelete)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_freeze_entry, parent, false)
        return VH(v)
    }

    private fun bindValue(holder: VH, position: Int) {
        val item = items[position]
        holder.tvVal.text = item.valueStr
        val colorRes = if (position in changedPositions) {
            R.color.rd_accent_amber
        } else {
            R.color.rd_accent_emerald
        }
        holder.tvVal.setTextColor(ContextCompat.getColor(holder.itemView.context, colorRes))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvAddr.text = item.addrHex
        holder.tvType.text = item.typeName.ifBlank { "i32" }
        bindValue(holder, position)
        holder.cbFreeze.setOnCheckedChangeListener(null)
        holder.cbFreeze.isChecked = true
        holder.cbFreeze.setOnCheckedChangeListener { _, isChecked ->
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos < items.size) {
                onFreezeToggle(items[pos], isChecked)
            }
        }
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos < items.size) {
                onItemClick(items[pos])
            }
        }
        holder.btnDelete.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos < items.size) {
                onDeleteClick(items[pos])
            }
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_LIVE_VALUE)) {
            bindValue(holder, position)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun getItemCount(): Int = items.size
}
