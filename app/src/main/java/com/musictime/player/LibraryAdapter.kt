package com.musictime.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

sealed class LibraryItem {
    open val indexLetter: String = "#"

    data class Header(
        val title: String,
        val secondaryActionText: String? = null,
        val onSecondaryAction: (() -> Unit)? = null,
        val actionText: String? = null,
        val onAction: (() -> Unit)? = null
    ) : LibraryItem()

    data class SectionHeader(
        val letter: String,
        val count: Int
    ) : LibraryItem() {
        override val indexLetter: String = letter
    }

    data class FolderCard(
        val key: String,
        val displayName: String,
        val isTreeNode: Boolean,
        val count: Int,
        val preview1: String?,
        val preview2: String?,
        val isSelectionMode: Boolean = false,
        val isSelected: Boolean = false,
        override val indexLetter: String
    ) : LibraryItem()

    data class PlaylistCard(
        val id: String,
        val icon: String,
        val title: String,
        val count: Int,
        val preview1: String?,
        val preview2: String?,
        val sampleUris: List<String>,
        val isCustom: Boolean,
        val isSmart: Boolean = false,
        val isCreateAction: Boolean = false
    ) : LibraryItem()

    data class ArtistCard(
        val artistName: String,
        val count: Int,
        val preview1: String?,
        val preview2: String?,
        val sampleUris: List<String>,
        val isSelectionMode: Boolean = false,
        val isSelected: Boolean = false,
        override val indexLetter: String
    ) : LibraryItem()

    data class AlbumCard(
        val albumName: String,
        val count: Int,
        val preview1: String?,
        val preview2: String?,
        val sampleUris: List<String>,
        val colorSeed: Int,
        val isSelectionMode: Boolean = false,
        val isSelected: Boolean = false,
        override val indexLetter: String
    ) : LibraryItem()

    data class TrackRow(
        val track: Track,
        val queueIndex: Int,
        val playCount: Int,
        val hasLyric: Boolean,
        val isCurrent: Boolean,
        val isSelectionMode: Boolean = false,
        val isSelected: Boolean = false,
        override val indexLetter: String
    ) : LibraryItem()

    data class EmptyHint(val message: String) : LibraryItem()
}

class LibraryAdapter(
    private val context: Context,
    private val onFolderClick: (LibraryItem.FolderCard) -> Unit,
    private val onFolderLongClick: (LibraryItem.FolderCard) -> Unit,
    private val onPlaylistClick: (LibraryItem.PlaylistCard) -> Unit,
    private val onPlaylistMenuClick: (LibraryItem.PlaylistCard) -> Unit,
    private val onArtistClick: (String) -> Unit,
    private val onArtistLongClick: (String) -> Unit,
    private val onAlbumClick: (String) -> Unit,
    private val onAlbumLongClick: (String) -> Unit,
    private val canClick: () -> Boolean = { true },
    private val onTrackClick: (Track, Int) -> Unit,
    private val onTrackLongClick: (Track) -> Unit,
    private val onTrackMenuClick: (Track) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_FOLDER = 1
        const val TYPE_PLAYLIST = 2
        const val TYPE_ARTIST = 3
        const val TYPE_ALBUM = 4
        const val TYPE_TRACK = 5
        const val TYPE_EMPTY = 6
        const val TYPE_SECTION_HEADER = 7
    }

    private var items: List<LibraryItem> = emptyList()
    private var letterPositionMap: Map<String, Int> = emptyMap()
    private var theme: ThemePreset = MusicThemes.PRESETS.first()
    private var scaleMode: Int = 1

    private fun rebuildLetterIndex(list: List<LibraryItem>) {
        val map = LinkedHashMap<String, Int>()
        var hasSections = false
        for (i in list.indices) {
            val item = list[i]
            if (item is LibraryItem.SectionHeader) {
                hasSections = true
                if (!map.containsKey(item.letter)) {
                    map[item.letter] = i
                }
            }
        }
        if (!hasSections) {
            for (i in list.indices) {
                val item = list[i]
                if (item is LibraryItem.Header || item is LibraryItem.EmptyHint || item is LibraryItem.PlaylistCard) continue
                if (!map.containsKey(item.indexLetter)) {
                    map[item.indexLetter] = i
                }
            }
        }
        letterPositionMap = map
    }

    private fun itemStableKey(item: LibraryItem): String = when (item) {
        is LibraryItem.Header -> "H"
        is LibraryItem.SectionHeader -> "SH:${item.letter}"
        is LibraryItem.FolderCard -> "F:${item.key}:${item.isTreeNode}"
        is LibraryItem.PlaylistCard -> "P:${item.id}"
        is LibraryItem.ArtistCard -> "AR:${item.artistName}"
        is LibraryItem.AlbumCard -> "AL:${item.albumName}"
        is LibraryItem.TrackRow -> "T:${item.track.id}"
        is LibraryItem.EmptyHint -> "E"
    }

    private fun itemContentEquals(a: LibraryItem, b: LibraryItem): Boolean {
        if (a.javaClass != b.javaClass) return false
        return when (a) {
            is LibraryItem.Header -> {
                val bh = b as LibraryItem.Header
                a.title == bh.title &&
                    a.secondaryActionText == bh.secondaryActionText &&
                    a.actionText == bh.actionText
            }
            else -> a == b
        }
    }

    fun submit(newItems: List<LibraryItem>, newTheme: ThemePreset, newScaleMode: Int) {
        val styleChanged = (theme.id != newTheme.id) || (scaleMode != newScaleMode)
        theme = newTheme
        scaleMode = newScaleMode
        if (styleChanged || items.isEmpty() || newItems.isEmpty()) {
            items = newItems
            rebuildLetterIndex(newItems)
            notifyDataSetChanged()
            return
        }
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                return itemStableKey(oldList[oldPos]) == itemStableKey(newItems[newPos])
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                return itemContentEquals(oldList[oldPos], newItems[newPos])
            }
        })
        items = newItems
        rebuildLetterIndex(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun isTwoColumnItem(position: Int): Boolean {
        return when (items.getOrNull(position)) {
            is LibraryItem.FolderCard,
            is LibraryItem.PlaylistCard,
            is LibraryItem.ArtistCard,
            is LibraryItem.AlbumCard -> true
            else -> false
        }
    }

    fun availableLetters(): Set<String> = letterPositionMap.keys

    fun findPositionForLetter(letter: String): Int {
        return letterPositionMap[letter] ?: -1
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is LibraryItem.Header -> TYPE_HEADER
        is LibraryItem.SectionHeader -> TYPE_SECTION_HEADER
        is LibraryItem.FolderCard -> TYPE_FOLDER
        is LibraryItem.PlaylistCard -> TYPE_PLAYLIST
        is LibraryItem.ArtistCard -> TYPE_ARTIST
        is LibraryItem.AlbumCard -> TYPE_ALBUM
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

    private val circleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }

    private fun styleSelectBadge(badge: ImageView, isSelectionMode: Boolean, isSelected: Boolean, accent: Int) {
        if (!isSelectionMode) {
            badge.visibility = View.GONE
            return
        }
        badge.visibility = View.VISIBLE
        if (isSelected) {
            badge.setImageResource(R.drawable.ic_check_circle)
            badge.setColorFilter(accent)
            badge.background = roundedBg(Color.WHITE, 14)
        } else {
            badge.setImageDrawable(null)
            badge.clearColorFilter()
            badge.background = roundedBg(0x44FFFFFF, 14, 0xAA888888.toInt())
        }
    }

    private fun roundedOutline(radiusDp: Int): ViewOutlineProvider {
        val r = dp(radiusDp).toFloat()
        return object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_HEADER -> HeaderVH(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(6), dp(4), dp(8))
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
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                }
            })
            TYPE_ARTIST -> ArtistVH(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(14), dp(12), dp(14))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                }
            })
            TYPE_ALBUM -> AlbumVH(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5))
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
            TYPE_SECTION_HEADER -> SectionHeaderVH(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(4))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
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
            is LibraryItem.SectionHeader -> (holder as SectionHeaderVH).bind(item, t)
            is LibraryItem.FolderCard -> (holder as FolderVH).bind(item, t, cardBg)
            is LibraryItem.PlaylistCard -> (holder as PlaylistVH).bind(item, t, cardBg)
            is LibraryItem.ArtistCard -> (holder as ArtistVH).bind(item, t, cardBg)
            is LibraryItem.AlbumCard -> (holder as AlbumVH).bind(item, t, cardBg)
            is LibraryItem.TrackRow -> (holder as TrackVH).bind(item, t, cardBg)
            is LibraryItem.EmptyHint -> (holder as EmptyVH).bind(item, t)
        }
    }

    inner class HeaderVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        private val secondaryTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        private val actionTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        init {
            root.addView(titleTv)
            root.addView(secondaryTv)
            root.addView(actionTv)
        }
        fun bind(item: LibraryItem.Header, t: ThemePreset) {
            titleTv.text = item.title
            titleTv.setTextColor(t.textSecondary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f))

            if (item.secondaryActionText != null && item.onSecondaryAction != null) {
                secondaryTv.visibility = View.VISIBLE
                secondaryTv.text = item.secondaryActionText
                secondaryTv.setTextColor(t.textPrimary)
                secondaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
                secondaryTv.background = roundedBg(if (t.isDark) 0x33FFFFFF else 0xFFFFFFFF.toInt(), 16)
                secondaryTv.setOnClickListener { item.onSecondaryAction.invoke() }
            } else {
                secondaryTv.visibility = View.GONE
            }

            if (item.actionText != null && item.onAction != null) {
                actionTv.visibility = View.VISIBLE
                actionTv.text = item.actionText
                actionTv.setTextColor(t.accent)
                actionTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
                actionTv.background = roundedBg(if (t.isDark) 0x22FFFFFF else 0xFFFFFFFF.toInt(), 16)
                actionTv.setOnClickListener { item.onAction.invoke() }
            } else {
                actionTv.visibility = View.GONE
            }
        }
    }

    inner class FolderVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val iconWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(66)).apply { bottomMargin = dp(6) }
        }
        private val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_folder_solid)
            layoutParams = FrameLayout.LayoutParams(dp(74), dp(62), Gravity.START or Gravity.CENTER_VERTICAL)
        }
        private val selectBadge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START)
            visibility = View.GONE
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
            iconWrap.addView(icon)
            iconWrap.addView(selectBadge)
            root.addView(iconWrap)
            root.addView(nameTv)
            root.addView(prev1)
            root.addView(prev2)
        }
        fun bind(item: LibraryItem.FolderCard, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(cardBg, 18, if (item.isSelected) t.accent else 0)
            root.elevation = dp(1).toFloat()
            icon.setColorFilter(t.accent)
            styleSelectBadge(selectBadge, item.isSelectionMode, item.isSelected, t.accent)
            nameTv.text = item.displayName
            nameTv.setTextColor(t.textPrimary)
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            if (item.preview1 != null) {
                prev1.visibility = View.VISIBLE
                prev1.text = item.preview1
                prev1.setTextColor(t.textSecondary)
                prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            } else {
                prev1.visibility = View.VISIBLE
                prev1.text = context.getString(R.string.tracks_count, item.count)
                prev1.setTextColor(t.textSecondary)
                prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            }
            if (item.preview2 != null) {
                prev2.visibility = View.VISIBLE
                prev2.text = item.preview2
                prev2.setTextColor(t.textSecondary)
                prev2.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            } else {
                prev2.visibility = View.INVISIBLE
                prev2.text = " "
            }
            root.setOnClickListener { if (canClick()) onFolderClick(item) }
            root.setOnLongClickListener {
                onFolderLongClick(item)
                true
            }
        }
    }

    inner class PlaylistVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val coverFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(136))
            outlineProvider = roundedOutline(18)
            clipToOutline = true
        }
        private val coverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val coverEmojiFallback = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val moreBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(6), dp(6), 0)
            }
        }
        private val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        private val titleTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val prev1 = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(5), 0, 0)
        }
        private val prev2 = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        init {
            coverFrame.addView(coverEmojiFallback)
            coverFrame.addView(coverImg)
            coverFrame.addView(moreBtn)
            body.addView(titleTv)
            body.addView(prev1)
            body.addView(prev2)
            root.addView(coverFrame)
            root.addView(body)
        }
        fun bind(item: LibraryItem.PlaylistCard, t: ThemePreset, cardBg: Int) {
            if (item.isCreateAction) {
                val stroke = (t.accent and 0x00FFFFFF) or (0x88 shl 24)
                root.background = roundedBg(if (t.isDark) 0xFF1E222B.toInt() else 0xDDFFFFFF.toInt(), 18, stroke)
                root.elevation = 0f
                coverImg.visibility = View.GONE
                coverEmojiFallback.visibility = View.VISIBLE
                coverEmojiFallback.text = "➕"
                coverFrame.setBackgroundColor(if (t.isDark) 0xFF282D38.toInt() else 0xFFF5EAE3.toInt())
                moreBtn.visibility = View.GONE
                titleTv.text = item.title
                titleTv.setTextColor(t.accent)
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
                prev1.text = context.getString(R.string.create_playlist_sub)
                prev1.setTextColor(t.textSecondary)
                prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
                prev2.text = " "
                root.setOnClickListener { if (canClick()) onPlaylistClick(item) }
                root.setOnLongClickListener(null)
                return
            }

            root.background = roundedBg(cardBg, 18)
            root.elevation = dp(1).toFloat()
            val tint = MusicThemes.ALBUM_PASTELS[abs(item.id.hashCode()) % MusicThemes.ALBUM_PASTELS.size]
            coverFrame.setBackgroundColor(if (t.isDark) 0xFF2D3240.toInt() else tint)
            coverEmojiFallback.visibility = View.VISIBLE
            coverEmojiFallback.text = item.icon
            coverImg.visibility = View.GONE
            val bindKey = "${item.id}_${item.sampleUris.firstOrNull().orEmpty()}"
            coverImg.tag = bindKey

            if (item.sampleUris.isNotEmpty()) {
                AlbumArtLoader.loadFirstEmbeddedAsync(context, item.sampleUris) { bmp ->
                    if (coverImg.tag == bindKey && bmp != null) {
                        coverImg.setImageBitmap(bmp)
                        coverImg.visibility = View.VISIBLE
                    }
                }
            }

            titleTv.text = "${item.icon} ${item.title}"
            titleTv.setTextColor(t.textPrimary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            prev1.text = if (item.preview1 != null) "♪ ${item.preview1}" else context.getString(R.string.tracks_count, item.count)
            prev1.setTextColor(t.textSecondary)
            prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))

            prev2.text = when {
                item.preview2 != null -> "♪ ${item.preview2}"
                item.preview1 != null -> context.getString(R.string.tracks_count, item.count)
                else -> " "
            }
            prev2.setTextColor(t.textSecondary)
            prev2.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))

            if (item.isCustom) {
                moreBtn.visibility = View.VISIBLE
                moreBtn.background = roundedBg(0x66000000, 16)
                moreBtn.setColorFilter(Color.WHITE)
                moreBtn.setOnClickListener { onPlaylistMenuClick(item) }
                root.setOnLongClickListener {
                    onPlaylistMenuClick(item)
                    true
                }
            } else {
                moreBtn.visibility = View.GONE
                root.setOnLongClickListener(null)
            }
            root.setOnClickListener { if (canClick()) onPlaylistClick(item) }
        }
    }

    inner class ArtistVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val topWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        private val selectBadge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START)
            visibility = View.GONE
        }
        private val avatarBox = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(116), dp(116)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
            outlineProvider = circleOutline
            clipToOutline = true
        }
        private val avatarFallback = TextView(context).apply {
            text = "🎤"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 38f)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val avatarImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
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
            avatarBox.addView(avatarFallback)
            avatarBox.addView(avatarImg)
            topWrap.addView(avatarBox)
            topWrap.addView(selectBadge)
            root.addView(topWrap)
            root.addView(nameTv)
            root.addView(prev1)
            root.addView(prev2)
        }
        fun bind(item: LibraryItem.ArtistCard, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(cardBg, 18, if (item.isSelected) t.accent else 0)
            styleSelectBadge(selectBadge, item.isSelectionMode, item.isSelected, t.accent)
            root.elevation = dp(1).toFloat()
            val tint = MusicThemes.ALBUM_PASTELS[abs(item.artistName.hashCode()) % MusicThemes.ALBUM_PASTELS.size]
            avatarBox.setBackgroundColor(if (t.isDark) 0xFF2D3240.toInt() else tint)
            avatarImg.visibility = View.GONE
            val bindKey = "art_${item.artistName}_${item.sampleUris.firstOrNull().orEmpty()}"
            avatarImg.tag = bindKey

            if (item.sampleUris.isNotEmpty()) {
                AlbumArtLoader.loadFirstEmbeddedAsync(context, item.sampleUris) { bmp ->
                    if (avatarImg.tag == bindKey && bmp != null) {
                        avatarImg.setImageBitmap(bmp)
                        avatarImg.visibility = View.VISIBLE
                    }
                }
            }

            nameTv.text = item.artistName
            nameTv.setTextColor(t.textPrimary)
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15f))
            prev1.text = if (item.preview1 != null) "♪ ${item.preview1}" else context.getString(R.string.tracks_count, item.count)
            prev1.setTextColor(t.textSecondary)
            prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            prev2.text = if (item.preview2 != null) "♪ ${item.preview2}" else " "
            prev2.setTextColor(t.textSecondary)
            prev2.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            root.setOnClickListener { if (canClick()) onArtistClick(item.artistName) }
            root.setOnLongClickListener {
                onArtistLongClick(item.artistName)
                true
            }
        }
    }

    inner class AlbumVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val topPastelBox = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(138))
            outlineProvider = roundedOutline(18)
            clipToOutline = true
        }
        private val discBox = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(110), dp(110), Gravity.CENTER)
            outlineProvider = circleOutline
            clipToOutline = true
        }
        private val discFallback = TextView(context).apply {
            text = "💿"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val discImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val selectBadge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(8), dp(8), 0, 0)
            }
            visibility = View.GONE
        }
        private val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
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
            discBox.addView(discFallback)
            discBox.addView(discImg)
            topPastelBox.addView(discBox)
            topPastelBox.addView(selectBadge)
            body.addView(nameTv)
            body.addView(prev1)
            body.addView(prev2)
            root.addView(topPastelBox)
            root.addView(body)
        }
        fun bind(item: LibraryItem.AlbumCard, t: ThemePreset, cardBg: Int) {
            root.background = roundedBg(cardBg, 18, if (item.isSelected) t.accent else 0)
            styleSelectBadge(selectBadge, item.isSelectionMode, item.isSelected, t.accent)
            root.elevation = dp(1).toFloat()
            val pastel = MusicThemes.ALBUM_PASTELS[abs(item.colorSeed) % MusicThemes.ALBUM_PASTELS.size]
            topPastelBox.setBackgroundColor(if (t.isDark) 0xFF2B3140.toInt() else pastel)
            discBox.setBackgroundColor(if (t.isDark) 0xFF1C202B.toInt() else 0x55FFFFFF)
            discImg.visibility = View.GONE
            val bindKey = "alb_${item.albumName}_${item.sampleUris.firstOrNull().orEmpty()}"
            discImg.tag = bindKey

            if (item.sampleUris.isNotEmpty()) {
                AlbumArtLoader.loadFirstEmbeddedAsync(context, item.sampleUris) { bmp ->
                    if (discImg.tag == bindKey && bmp != null) {
                        discImg.setImageBitmap(bmp)
                        discImg.visibility = View.VISIBLE
                    }
                }
            }

            nameTv.text = item.albumName
            nameTv.setTextColor(t.textPrimary)
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            prev1.text = if (item.preview1 != null) "♪ ${item.preview1}" else context.getString(R.string.tracks_count, item.count)
            prev1.setTextColor(t.textSecondary)
            prev1.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            prev2.text = if (item.preview2 != null) "♪ ${item.preview2}" else " "
            prev2.setTextColor(t.textSecondary)
            prev2.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
            root.setOnClickListener { if (canClick()) onAlbumClick(item.albumName) }
            root.setOnLongClickListener {
                onAlbumLongClick(item.albumName)
                true
            }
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
        private val checkIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_check_circle)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            visibility = View.GONE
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
            root.addView(checkIcon)
            root.addView(menuBtn)
        }
        fun bind(item: LibraryItem.TrackRow, t: ThemePreset, cardBg: Int) {
            val rowBgColor = when {
                item.isSelected -> (t.accent and 0x00FFFFFF) or (0x2E shl 24)
                item.isCurrent -> t.miniBarBg
                else -> cardBg
            }
            val stroke = if (item.isSelected) t.accent else 0
            root.background = roundedBg(rowBgColor, 14, stroke)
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
            titleTv.setTextColor(if (item.isCurrent || item.isSelected) t.accent else t.textPrimary)
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f))
            val lrcMark = if (item.hasLyric) " • LRC" else ""
            subTv.text = "${item.track.artist} • ${item.playCount}$lrcMark"
            subTv.setTextColor(t.textSecondary)
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))

            if (item.isSelectionMode) {
                menuBtn.visibility = View.GONE
                checkIcon.visibility = View.VISIBLE
                checkIcon.setColorFilter(if (item.isSelected) t.accent else 0x55888888)
            } else {
                checkIcon.visibility = View.GONE
                menuBtn.visibility = View.VISIBLE
                menuBtn.setColorFilter(t.textSecondary)
                menuBtn.setOnClickListener { onTrackMenuClick(item.track) }
            }

            root.setOnClickListener { if (canClick()) onTrackClick(item.track, item.queueIndex) }
            root.setOnLongClickListener {
                onTrackLongClick(item.track)
                true
            }
        }
    }

    inner class SectionHeaderVH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val badgeTv = TextView(context).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(2), dp(9), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        }
        private val lineView = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
        }
        private val countTv = TextView(context).apply {
            setPadding(dp(8), 0, dp(2), 0)
        }
        init {
            root.addView(badgeTv)
            root.addView(lineView)
            root.addView(countTv)
        }
        fun bind(item: LibraryItem.SectionHeader, t: ThemePreset) {
            badgeTv.text = item.letter
            badgeTv.setTextColor(t.accent)
            badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            val badgeBg = if (t.isDark) 0x26FFFFFF else 0x18000000
            badgeTv.background = roundedBg(badgeBg, 10)
            lineView.setBackgroundColor(if (t.isDark) 0x22FFFFFF else 0x16000000)
            countTv.text = item.count.toString()
            countTv.setTextColor(t.textSecondary)
            countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f))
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

// Bilingual Lyric List Adapter (primary line bold + secondary translation line soft underneath)
class LyricListAdapter(
    private val context: Context,
    private val onLineClick: (Int, LyricLine) -> Unit
) : RecyclerView.Adapter<LyricListAdapter.LineVH>() {

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex: Int = -1
    private var primaryColor: Int = 0xFF1F2329.toInt()
    private var secondaryColor: Int = 0xFF6B7280.toInt()
    private var scaleMode: Int = 1

    fun submit(newLines: List<LyricLine>, newActive: Int, textPrimary: Int, textSecondary: Int, newScale: Int) {
        lines = newLines
        activeIndex = newActive
        primaryColor = textPrimary
        secondaryColor = textSecondary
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
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(11), dp(4), dp(11))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val mainTv = TextView(context).apply {
            setLineSpacing(dp(3).toFloat(), 1.0f)
        }
        val subTv = TextView(context).apply {
            setPadding(0, dp(4), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1.0f)
        }
        box.addView(mainTv)
        box.addView(subTv)
        return LineVH(box, mainTv, subTv)
    }

    override fun onBindViewHolder(holder: LineVH, position: Int) {
        val item = lines[position]
        val isActive = position == activeIndex
        holder.mainTv.text = item.text
        if (isActive) {
            holder.mainTv.typeface = Typeface.DEFAULT_BOLD
            holder.mainTv.setTextColor(primaryColor)
            holder.mainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(21f))
            holder.mainTv.alpha = 1.0f
        } else {
            holder.mainTv.typeface = Typeface.DEFAULT
            holder.mainTv.setTextColor(secondaryColor)
            holder.mainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16.5f))
            holder.mainTv.alpha = 0.82f
        }

        if (item.subText.isNotBlank()) {
            holder.subTv.visibility = View.VISIBLE
            holder.subTv.text = item.subText
            holder.subTv.setTextColor(if (isActive) primaryColor else secondaryColor)
            holder.subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(if (isActive) 15.5f else 13.5f))
            holder.subTv.alpha = if (isActive) 0.88f else 0.68f
        } else {
            holder.subTv.visibility = View.GONE
        }

        holder.root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos in lines.indices) {
                onLineClick(pos, lines[pos])
            }
        }
    }

    class LineVH(val root: LinearLayout, val mainTv: TextView, val subTv: TextView) : RecyclerView.ViewHolder(root)
}

// Draggable Playback Queue Adapter
class QueueAdapter(
    private val context: Context,
    private val theme: ThemePreset,
    private var currentTrackId: String?,
    private val onClickItem: (Int) -> Unit,
    private val onRemoveItem: (Int) -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<QueueAdapter.QueueVH>() {

    private val items = mutableListOf<Track>()

    fun setTracks(list: List<Track>, activeId: String?) {
        items.clear()
        items.addAll(list)
        currentTrackId = activeId
        notifyDataSetChanged()
    }

    fun moveLocal(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices) return
        val moved = items.removeAt(from)
        items.add(to, moved)
        notifyItemMoved(from, to)
    }

    fun removeLocal(pos: Int) {
        if (pos !in items.indices) return
        items.removeAt(pos)
        notifyItemRemoved(pos)
    }

    override fun getItemCount(): Int = items.size

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
    ).toInt()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueVH {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(10))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val dragHandle = ImageView(context).apply {
            setImageResource(R.drawable.ic_drag_handle)
            setPadding(dp(6), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        }
        val artistTv = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        col.addView(titleTv)
        col.addView(artistTv)
        val removeBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        }
        row.addView(dragHandle)
        row.addView(col)
        row.addView(removeBtn)
        return QueueVH(row, dragHandle, titleTv, artistTv, removeBtn)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: QueueVH, position: Int) {
        val tr = items[position]
        val isCurrent = tr.id == currentTrackId
        holder.titleTv.text = tr.title
        holder.titleTv.typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        holder.titleTv.setTextColor(if (isCurrent) theme.accent else theme.textPrimary)
        holder.artistTv.text = tr.artist
        holder.artistTv.setTextColor(theme.textSecondary)
        holder.dragHandle.setColorFilter(theme.textSecondary)
        holder.removeBtn.setColorFilter(theme.textSecondary)

        holder.root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClickItem(pos)
        }
        holder.removeBtn.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onRemoveItem(pos)
        }
        holder.dragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onStartDrag(holder)
            }
            false
        }
    }

    class QueueVH(
        val root: LinearLayout,
        val dragHandle: ImageView,
        val titleTv: TextView,
        val artistTv: TextView,
        val removeBtn: ImageView
    ) : RecyclerView.ViewHolder(root)
}
