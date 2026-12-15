package io.github.mooncam.app

import android.content.Context
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** The F35 tray stages a selection. It never starts an upload. */
internal class MoonRetroRecipes(context: Context, private val store: GradePresetStore,
    private val art:(String)->Drawable?, private val onApply:(GradePreset)->Unit, onClose:()->Unit, onLibrary:(()->Unit)?=null) : FrameLayout(context) {
    private val palette = MoonRetroMaterial.palette(context)
    private fun d(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun label(s:String)=TextView(context).apply{
        text=s;textSize=13f;maxLines=1;gravity=Gravity.CENTER;setTextColor(palette.ink)
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private var selected = store.selected()
    private var category = when (selected.recipe.category) {
        PresetCategory.QUALITY, PresetCategory.COLOR -> 1
        else -> 2
    }
    private var entries = emptyList<GradePreset>()
    private val rows = LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL;setPadding(d(8),d(1),d(8),d(8))
    }
    private val tabs=LinearLayout(context).apply{gravity=Gravity.CENTER}
    private val list=RecyclerView(context).apply{
        layoutManager=LinearLayoutManager(context,RecyclerView.HORIZONTAL,false)
        overScrollMode=View.OVER_SCROLL_NEVER;itemAnimator=null
    }
    private val confirm=label("使用此方案").apply{
        textSize=15f;typeface=Typeface.DEFAULT_BOLD
        setTextColor(palette.accent);background=MoonRetroMaterial.plate(d(20).toFloat(), palette = palette)
        isClickable=true;isFocusable=true
    }
    init{
        background=MoonRetroMaterial.swatch(context)
        addView(rows, LayoutParams(-1,-1))
        val handle=label("⌄").apply { textSize = 20f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        rows.addView(FrameLayout(context).apply{
            contentDescription="下滑或点按收起配方";isClickable=true; isFocusable=true;setOnClickListener{onClose()}
            installVerticalExpandCue(onExpand = {}, onCollapse = onClose)
            addView(handle, LayoutParams(d(44), -1, Gravity.CENTER))
            if (onLibrary != null) addView(label("全部方案").apply {
                contentDescription="浏览全部冲洗方案";isFocusable=true;setOnClickListener{onLibrary()}
            },LayoutParams(d(88),-1,Gravity.END))
        },LinearLayout.LayoutParams(-1,d(33)))
        rows.addView(tabs,LinearLayout.LayoutParams(-1,d(40)))
        rows.addView(list,LinearLayout.LayoutParams(-1,0,1f).apply{topMargin=d(3);bottomMargin=d(4)})
        rows.addView(confirm,LinearLayout.LayoutParams(-1,d(42)))
        confirm.setOnClickListener { if (selected.id in entries.map{it.id}) onApply(selected) }
        render()
    }
    private fun render(){
        tabs.removeAllViews()
        listOf("收藏","调色","艺术").forEachIndexed{index,title->
            tabs.addView(LinearLayout(context).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                addView(label(title).apply{
                    setTextColor(if(index==category) palette.accent else palette.ink)
                    if(index==category) typeface=Typeface.DEFAULT_BOLD
                },LinearLayout.LayoutParams(-1,0,1f))
                addView(View(context).apply{setBackgroundColor(if(index==category) palette.accent else palette.outline)},
                    LinearLayout.LayoutParams(d(55),d(2)))
                contentDescription=title;isFocusable=true;isClickable=true;isSelected=index==category
                setOnClickListener{category=index;render()}
            }, LinearLayout.LayoutParams(0,-1,1f))
        }
        entries=store.all().filter{ p ->
            when(category){
                0 -> p.id in store.favoriteIds()
                1 -> store.archive.find(p) == null && (p.recipe.category==PresetCategory.COLOR || p.recipe.category==PresetCategory.QUALITY)
                else -> store.archive.find(p) == null && p.recipe.category in listOf(PresetCategory.STYLE,PresetCategory.ARTIST,PresetCategory.LAYOUT)
            }
        }
        if (selected !in entries) entries.firstOrNull()?.let { selected=it }
        confirm.isEnabled=entries.isNotEmpty();confirm.alpha=if(confirm.isEnabled) 1f else .55f
        confirm.text=if(entries.isEmpty()) "还没有收藏" else "使用此方案"
        list.adapter=object:RecyclerView.Adapter<Card>(){
            override fun getItemCount()=entries.size
            override fun onCreateViewHolder(parent:android.view.ViewGroup,viewType:Int)=Card()
            override fun onBindViewHolder(holder:Card,position:Int)=holder.bind(entries[position])
        }
        val i=entries.indexOf(selected)
        if(i>=3)list.scrollToPosition(i)
    }
    private inner class Card:RecyclerView.ViewHolder(LinearLayout(context)){
        private val card=itemView as LinearLayout
        private val frame=FrameLayout(context).apply{clipToOutline=true}
        private val image=ImageView(context).apply{
            scaleType=ImageView.ScaleType.MATRIX
            addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->align()}
        }
        private val fallback=label("配方").apply{setTextColor(palette.ink)}
        private val text=label("").apply{textSize=12f}
        init{
            card.orientation=LinearLayout.VERTICAL
            val width=(list.width.takeIf{it>0}?:((resources.displayMetrics.widthPixels*.86f).toInt())-d(16))/3-d(4)
            card.layoutParams=RecyclerView.LayoutParams(width.coerceIn(d(70),d(111)),-1).apply{marginEnd=d(5)}
            card.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
            card.addView(text,LinearLayout.LayoutParams(-1,d(22)))
            frame.addView(image,LayoutParams(-1,-1).apply{setMargins(d(2),d(2),d(2),d(2))})
            frame.addView(fallback,LayoutParams(-1,-1))
        }
        fun bind(item:GradePreset){
            val drawable=art(item.id)
            image.setImageDrawable(drawable);align(); fallback.visibility=if(drawable==null)VISIBLE else GONE
            text.text=item.recipe.title
            val active=item==selected
            frame.background=MoonRetroMaterial.plate(d(8).toFloat(), active, palette)
            card.isSelected=active;card.isFocusable=true;card.isClickable=true
            card.contentDescription=(if(active)"已选择，" else "")+item.recipe.title
            card.setOnClickListener{ selected=item;list.adapter?.notifyDataSetChanged() }
            card.setOnLongClickListener{
                val ids=store.favoriteIds().toMutableSet()
                if(!ids.remove(item.id)) ids.add(item.id)
                store.setFavorites(ids);if(category==0) render()
                android.widget.Toast.makeText(context,if(item.id in ids)"已收藏" else "已取消收藏",android.widget.Toast.LENGTH_SHORT).show()
                true
            }
        }
        private fun align(){
            val v=image.drawable?:return
            if(image.width==0||image.height==0||v.intrinsicWidth<=0||v.intrinsicHeight<=0)return
            val scale=maxOf(image.width.toFloat()/v.intrinsicWidth,image.height.toFloat()/v.intrinsicHeight)
            image.imageMatrix=Matrix().apply{setScale(scale,scale);postTranslate((image.width-v.intrinsicWidth*scale)*.5f,0f)}
        }
    }
}
