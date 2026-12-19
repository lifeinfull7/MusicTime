package com.musictime.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

sealed class LibraryItem {
    open val indexLetter: String = "#"

    data class Header(
        val title: String,
        val actionText: String? = null,
        val onAction: (() -> Unit)? = null
    ) : LibraryItem()

    data class FolderCard(
        val folderName: String,
        val count: Int,
        val preview1: String?,
        val preview2: String?,
        override val indexLetter: String
    ) : LibraryItem()

    data class PlaylistCard(
        val id: String,
        val icon: String,
        val title: String,
        val count: Int,
        val isCustom: Boolean,
        val isCreateAction: Boolean = false
    ) : LibraryItem()

    data class GroupRow(
        val key: String,
        val badge: String,
        val title: String,
        val subtitle: String,
        val sampleUri: String?,
        override val indexLetter: String
    ) : LibraryItem()

    data class TrackRow(
        val track: Track,
        val queueIndex: Int,
        val playCount: Int,
        val hasLyric: Boolean,
        val isCurrent: Boolean,
        override val indexLetter: String
    ) : LibraryItem()

    data class EmptyHint(val message: String) : LibraryItem()
}

class LibraryAdapter(
    private val context: Context,
    private val onFolderClick: (String) -> Unit,
    private val onPlaylistClick: (LibraryItem.PlaylistCard) -> Unit,
    private val onPlaylistMenuClick: (LibraryItem.PlaylistCard) -> Unit,
    private val onGroupClick: (String) -> Unit,
    private val onTrackClick: (Track, Int) -> Unit,
    private val onTrackMenuClick: (Track) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_FOLDER = 1
        const val TYPE_PLAYLIST = 2
        const val TYPE_GROUP = 3
        const val TYPE_TRACK = 4
        const val TYPE_EMPTY = 5
    }

    private var items: List<LibraryItem> = emptyList()
    private var theme: ThemePreset = MusicThemes.PRESETS.first()
    private var scaleMode: Int = 1

    fun submit(newItems: List<LibraryItem>, newTheme: ThemePreset, newScaleMode: Int) {
        items = newItems
        theme = newTheme
        scaleMode = newScaleMode
        notifyDataSetChanged()
    }

    fun getItem(position: Int): LibraryItem? = items.getOrNull(position)

    fun findPositionForLetter(letter: String): Int {
        for (i in items.indices) {
            val item = items[i]
            if (item is LibraryItem.Header || item is LibraryItem.EmptyHint) continue
            if (item.indexLetter == letter) return i
        }
        // Fallback: find nearest letter after target
        val targetIdx = PinyinIndexer.LETTERS.indexOf(letter)
        if (targetIdx >= 0) {
            for (i in items.indices) {
                val item = items[i]
                if (item is LibraryItem.Header || item is LibraryItem.EmptyHint) continue
                val curIdx = PinyinIndexer.LETTERS.indexOf(item.indexLetter)
                if (curIdx >= targetIdx) return i
            }
        }
        return -1
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is LibraryItem.Header -> TYPE_HEADER
        is LibraryItem.FolderCard -> TYPE_FOLDER
        is LibraryItem.PlaylistCard -> TYPE_PLAYLIST
        is LibraryItem.GroupRow -> TYPE_GROUP
        is LibraryItem.TrackRow -> TYPE_TRACK
        is LibraryItem.EmptyHint -> TYPE_EMPTY
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
    ).toInt()

    private fun sp(base: Float): Float = when (scaleMode) {
        0 -> base * 0.90f
        2 -> base * 1.15f
        else -> base
    }

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_HEADER -> HeaderVH(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(6), dp(4), dp(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            TYPE_FOLDER -> FolderVH(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                }
            })
            TYPE_PLAYLIST -> PlaylistVH(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(14), dp(16))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                }
            })
            TYPE_GROUP -> GroupVH(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(2), dp(4), dp(2), dp(4))
                }
            })
            TYPE_TRACK -> TrackVH(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(6), dp(9))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(2), dp(4), dp(2), dp(4))
                }
            })
            else -> EmptyVH(TextView(context).apply {
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(48), dp(24), dp(48))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val t = theme
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        when (val item = items[position]) {
            is LibraryItem.Header -> (holder as HeaderVH).bind(item, t)
            is LibraryItem.FolderCard -> (holder as FolderVH).bind(item, t, cardBg)
            is LibraryItem.PlaylistCard -> (holder as PlaylistVH).bind(item, t, cardBg)
            is LibraryItem.GroupRow -> (holder as GroupVH).bind(item, t, cardBg)
            is LibraryItem.TrackRow -> (holder as TrackVH).bind(item, t, cardBg)
            is LibraryItem.EmptyHint -> (holder as EmptyVH).bind(item, t)
        }
    }

    inner class HeaderVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        private val actionTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        init {
            root.addView(titleTv)
            root.addView(actionTv)
        }
        fun bind(item: LibraryItem.Header, t: ThemePreset) {
            titleTv.text = item.title
            titleTv.setTextColor(t.textSecondary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            if (item.actionText != null && item.onAction != null) {
                actionTv.visibility = View.VISIBLE
                actionTv.text = item.actionText
                actionTv.setTextColor(t.accent)
                actionTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
                actionTv.background = roundedBg(if (t.isDark) 0x22FFFFFF else 0xFFFFFFFF.toInt(), 16)
                actionTv.setOnClickListener { item.onAction.invoke() }
            } else {
                actionTv.visibility = View.GONE
            }
        }
    }

    inner class FolderVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_folder_solid)
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(62)).apply { bottomMargin = dp(8) }
        }
        private val nameTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            }
        }
        private val prev1 = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val prev2 = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        init {
            root.addView(icon)
            root.addView(nameTv)
            root.addView(prev1)
            root.addView(prev2)
        }
        fun bind(item: LibraryItem.FolderCard, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(cardBg, 18)
            root.elevation = dp(1).toFloat()
            icon.setColorFilter(t.accent)
            nameTv.text = item.folderName
            nameTv.setTextColor(t.textPrimary)
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            if (item.preview1 != null) {
                prev1.visibility = View.VISIBLE
                prev1.text = "♪ ${item.preview1}"
                prev1.setTextColor(t.textSecondary)
                prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            } else {
                prev1.visibility = View.GONE
            }
            if (item.preview2 != null) {
                prev2.visibility = View.VISIBLE
                prev2.text = "♪ ${item.preview2}"
                prev2.setTextColor(t.textSecondary)
                prev2.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            } else {
                prev2.visibility = View.INVISIBLE
                prev2.text = " "
            }
            root.setOnClickListener { onFolderClick(item.folderName) }
        }
    }

    inner class PlaylistVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val emojiTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        private val moreBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        }
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(10), 0, dp(2))
        }
        private val countTv = TextView(context).apply {
            maxLines = 1
        }
        init {
            topRow.addView(emojiTv)
            topRow.addView(moreBtn)
            root.addView(topRow)
            root.addView(titleTv)
            root.addView(countTv)
        }
        fun bind(item: LibraryItem.PlaylistCard, t: ThemePreset, cardBg: Int) {
            if (item.isCreateAction) {
                val stroke = (t.accent and 0x00FFFFFF) or (0x88 shl 24)
                root.background = roundedBg(if (t.isDark) 0xFF1E222B.toInt() else 0xAAFFFFFF.toInt(), 18, stroke)
                emojiTv.text = "➕"
                moreBtn.visibility = View.GONE
                titleTv.text = item.title
                titleTv.setTextColor(t.accent)
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15f))
                countTv.text = context.getString(R.string.create_playlist_sub)
                countTv.setTextColor(t.textSecondary)
                countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
                root.setOnClickListener { onPlaylistClick(item) }
                root.setOnLongClickListener(null)
            } else {
                root.background = roundedBg(cardBg, 18)
                root.elevation = dp(1).toFloat()
                emojiTv.text = item.icon
                titleTv.text = item.title
                titleTv.setTextColor(t.textPrimary)
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15f))
                countTv.text = context.getString(R.string.tracks_count, item.count)
                countTv.setTextColor(t.textSecondary)
                countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
                if (item.isCustom) {
                    moreBtn.visibility = View.VISIBLE
                    moreBtn.setColorFilter(t.textSecondary)
                    moreBtn.setOnClickListener { onPlaylistMenuClick(item) }
                    root.setOnLongClickListener {
                        onPlaylistMenuClick(item)
                        true
                    }
                } else {
                    moreBtn.visibility = View.GONE
                    root.setOnLongClickListener(null)
                }
                root.setOnClickListener { onPlaylistClick(item) }
            }
        }
    }

    inner class GroupVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val coverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
        }
        private val badgeTv = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
        }
        private val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val subTv = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        init {
            col.addView(titleTv)
            col.addView(subTv)
            root.addView(coverImg)
            root.addView(badgeTv)
            root.addView(col)
        }
        fun bind(item: LibraryItem.GroupRow, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(cardBg, 15)
            titleTv.text = item.title
            titleTv.setTextColor(t.textPrimary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            subTv.text = item.subtitle
            subTv.setTextColor(t.textSecondary)
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
            if (item.sampleUri != null) {
                coverImg.visibility = View.VISIBLE
                badgeTv.visibility = View.GONE
                coverImg.background = roundedBg(t.accent, 10)
                coverImg.tag = item.sampleUri
                val cached = AlbumArtLoader.getCachedOrNull(item.sampleUri)
                if (cached != null) {
                    coverImg.setImageBitmap(cached)
                } else {
                    coverImg.setImageResource(R.drawable.ic_music_note)
                    AlbumArtLoader.loadAsync(context, item.sampleUri, t) { bmp ->
                        if (coverImg.tag == item.sampleUri) coverImg.setImageBitmap(bmp)
                    }
                }
            } else {
                coverImg.visibility = View.GONE
                badgeTv.visibility = View.VISIBLE
                badgeTv.text = item.badge
                badgeTv.background = roundedBg(t.miniBarBg, 10)
            }
            root.setOnClickListener { onGroupClick(item.key) }
        }
    }

    inner class TrackVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val coverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
        }
        private val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val subTv = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val menuBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        }
        init {
            col.addView(titleTv)
            col.addView(subTv)
            root.addView(coverImg)
            root.addView(col)
            root.addView(menuBtn)
        }
        fun bind(item: LibraryItem.TrackRow, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(if (item.isCurrent) t.miniBarBg else cardBg, 14)
            coverImg.background = roundedBg(t.accent, 10)
            coverImg.tag = item.track.uriString
            val cached = AlbumArtLoader.getCachedOrNull(item.track.uriString)
            if (cached != null) {
                coverImg.setImageBitmap(cached)
            } else {
                coverImg.setImageResource(R.drawable.ic_music_note)
                AlbumArtLoader.loadAsync(context, item.track.uriString, t) { bmp ->
                    if (coverImg.tag == item.track.uriString) coverImg.setImageBitmap(bmp)
                }
            }
            titleTv.text = item.track.title
            titleTv.setTextColor(if (item.isCurrent) t.accent else t.textPrimary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            val lrcMark = if (item.hasLyric) " • LRC" else ""
            subTv.text = "${item.track.artist} • ${item.playCount}$lrcMark"
            subTv.setTextColor(t.textSecondary)
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
            menuBtn.setColorFilter(t.textSecondary)
            menuBtn.setOnClickListener { onTrackMenuClick(item.track) }
            root.setOnClickListener { onTrackClick(item.track, item.queueIndex) }
        }
    }

    inner class EmptyVH(val tv: TextView) : RecyclerView.ViewHolder(tv) {
        fun bind(item: LibraryItem.EmptyHint, t: ThemePreset) {
            tv.text = item.message
            tv.setTextColor(t.textSecondary)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f))
        }
    }
}

class LyricListAdapter(
    private val context: Context,
    private val onLineClick: (LyricLine) -> Unit
) : RecyclerView.Adapter<LyricListAdapter.LineVH>() {

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex: Int = -1
    private var theme: ThemePreset = MusicThemes.PRESETS.first()
    private var scaleMode: Int = 1

    fun submit(newLines: List<LyricLine>, newActive: Int, newTheme: ThemePreset, newScale: Int) {
        lines = newLines
        activeIndex = newActive
        theme = newTheme
        scaleMode = newScale
        notifyDataSetChanged()
    }

    fun updateActive(newActive: Int) {
        if (newActive == activeIndex) return
        val old = activeIndex
        activeIndex = newActive
        if (old in lines.indices) notifyItemChanged(old)
        if (newActive in lines.indices) notifyItemChanged(newActive)
    }

    override fun getItemCount(): Int = lines.size

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
    ).toInt()

    private fun sp(base: Float): Float = when (scaleMode) {
        0 -> base * 0.90f
        2 -> base * 1.15f
        else -> base
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LineVH {
        val tv = TextView(context).apply {
            setPadding(dp(4), dp(11), dp(4), dp(11))
            setLineSpacing(dp(4).toFloat(), 1.0f)
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        return LineVH(tv)
    }

    override fun onBindViewHolder(holder: LineVH, position: Int) {
        val item = lines[position]
        val isActive = position == activeIndex
        holder.tv.text = item.text
        if (isActive) {
            holder.tv.typeface = Typeface.DEFAULT_BOLD
            holder.tv.setTextColor(theme.textPrimary)
            holder.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(21f))
            holder.tv.alpha = 1.0f
        } else {
            holder.tv.typeface = Typeface.DEFAULT
            holder.tv.setTextColor(theme.textSecondary)
            holder.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16.5f))
            holder.tv.alpha = 0.85f
        }
        holder.tv.setOnClickListener { onLineClick(item) }
    }

    class LineVH(val tv: TextView) : RecyclerView.ViewHolder(tv)
}
