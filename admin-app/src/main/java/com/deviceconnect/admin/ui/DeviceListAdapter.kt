package com.deviceconnect.admin.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.deviceconnect.admin.R
import com.deviceconnect.localserver.model.RegisteredDevice
import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.R as SharedR
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceListAdapter(
    private val onOpenDevice: (RegisteredDevice) -> Unit,
    private val onRenameDevice: (RegisteredDevice) -> Unit,
    private val onUnpairDevice: (RegisteredDevice) -> Unit
) : RecyclerView.Adapter<DeviceListAdapter.Holder>() {

    private val items = mutableListOf<RegisteredDevice>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun submitList(newItems: List<RegisteredDevice>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_registered_device, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val dev = items[position]
        val ctx = holder.itemView.context

        holder.nameText.text = dev.name
        val dotColor = if (dev.isOnline) SharedR.color.dc_success else SharedR.color.dc_text_muted
        holder.statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, dotColor))

        val subtitle = if (dev.isOnline) {
            val bat = if (dev.batteryLevel >= 0) " · ${dev.batteryLevel}%" else ""
            val net = dev.networkType.ifBlank { "Wi-Fi" }
            "Online · $net$bat"
        } else {
            val seen = if (dev.lastSeenAt > 0) timeFmt.format(Date(dev.lastSeenAt)) else "Never"
            "Offline · Last seen $seen"
        }
        holder.subtitleText.text = subtitle

        val activeTags = mutableListOf<String>()
        if (dev.cameraState == FeatureState.SHARING) activeTags.add("Cam")
        if (dev.microphoneState == FeatureState.SHARING) activeTags.add("Mic")
        if (dev.locationState == FeatureState.SHARING) activeTags.add("GPS")

        when {
            activeTags.isNotEmpty() -> {
                holder.sharingPill.visibility = View.VISIBLE
                holder.sharingPill.text = activeTags.joinToString("+")
                holder.sharingPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, SharedR.color.dc_error_bg))
                holder.sharingPill.setTextColor(ContextCompat.getColor(ctx, SharedR.color.dc_error_text))
            }
            dev.isAuthorized -> {
                holder.sharingPill.visibility = View.VISIBLE
                holder.sharingPill.text = "Ready"
                holder.sharingPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, SharedR.color.dc_info_bg))
                holder.sharingPill.setTextColor(ContextCompat.getColor(ctx, SharedR.color.dc_info))
            }
            else -> {
                holder.sharingPill.visibility = View.GONE
            }
        }

        holder.itemView.setOnClickListener { onOpenDevice(dev) }
        holder.overflowBtn.setOnClickListener { anchor ->
            val menu = PopupMenu(ctx, anchor)
            menu.menu.add(0, 1, 0, "Open Controls")
            menu.menu.add(0, 2, 1, "Rename Device")
            menu.menu.add(0, 3, 2, "Remove / Unpair")
            menu.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> onOpenDevice(dev)
                    2 -> onRenameDevice(dev)
                    3 -> onUnpairDevice(dev)
                }
                true
            }
            menu.show()
        }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val statusDot: View = view.findViewById(R.id.itemStatusDot)
        val nameText: TextView = view.findViewById(R.id.itemDeviceName)
        val subtitleText: TextView = view.findViewById(R.id.itemDeviceSubtitle)
        val sharingPill: TextView = view.findViewById(R.id.itemSharingPill)
        val overflowBtn: ImageButton = view.findViewById(R.id.itemOverflowBtn)
    }
}
