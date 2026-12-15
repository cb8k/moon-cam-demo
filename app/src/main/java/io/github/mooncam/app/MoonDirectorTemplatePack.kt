package io.github.mooncam.app

import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Bounded, metadata-only import stage. No writes, code, URL fetches or image decode. */
internal object MoonDirectorTemplatePack {
    private const val MAX_ENTRIES = 65
    private const val MAX_MANIFEST = 96 * 1024
    private const val MAX_IMAGE = 768 * 1024
    private const val MAX_PACK = 6 * 1024 * 1024
    private val idPattern = Regex("[a-z0-9][a-z0-9_-]{0,61}")
    private val filePattern = Regex("assets/[a-z0-9][a-z0-9_-]{0,61}\\.(jpg|png|webp)")
    private val shaPattern = Regex("[0-9a-f]{64}")
    private val assetNames = setOf("cover", "reference")
    private val staticFields = setOf("id","version","title","category","hint","guides","people","cover","reference",
        "source","license","focalLengthMm","aspect","tags","rule","filterId","recipeId")
    private val manifestFields = setOf("schema","packId","version","templates","assets")
    data class Asset(val path: String, val sha256: String, val bytes: ByteArray)
    data class Entry(val id: String, val version: Int, val title: String, val category: String, val hint: String,
                     val people: Int, val guides: List<DirectorStroke>, val cover: String?, val reference: String?,
                     val source: String, val license: String, val aspect: String?, val focalLengthMm: Int?,
                     val tags: List<String>, val rule: String?, val filterId: String?, val recipeId: String?)
    data class Pack(val packId: String, val version: Int, val templates: List<Entry>, val assets: Map<String, Asset>)
    class Invalid(message: String) : IOException(message)

    fun inspect(input: InputStream): Pack {
        val files=linkedMapOf<String,ByteArray>()
        val block=ByteArray(8192)
        var total=0
        ZipInputStream(input.buffered(), Charsets.UTF_8).use { zip ->
            while (true) {
                val e=zip.nextEntry ?: break
                val name=e.name
                checkPack(!e.isDirectory && (name=="manifest.json" || filePattern.matches(name)), "Unsupported entry")
                checkPack(files.size<MAX_ENTRIES && name !in files, "Too many entries or duplicate entry")
                val max=if(name=="manifest.json") MAX_MANIFEST else MAX_IMAGE
                checkPack(e.size<=max, "Entry too large")
                val bytes=ByteArrayOutputStream()
                while(true) {
                    val n=zip.read(block)
                    if(n<0) break
                    checkPack(n>0 && bytes.size()+n<=max && total+n<=MAX_PACK,"Unpacked size limit")
                    bytes.write(block,0,n); total+=n
                }
                zip.closeEntry()
                files[name]=bytes.toByteArray()
            }
        }
        val content=files.remove("manifest.json") ?: throw Invalid("Missing manifest")
        val pack=try {
            val text=Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(content)).toString()
            limitNesting(text)
            val parser=JSONTokener(text)
            val obj=parser.nextValue() as? JSONObject ?: throw Invalid("Object manifest required")
            checkPack(parser.nextClean()=='\u0000',"Trailing manifest content")
            decode(obj,files)
        } catch(e: Invalid) { throw e } catch(e: Exception) { throw Invalid("Malformed manifest or metadata") }
        return pack
    }

    private fun limitNesting(text: String) {
        var depth=0
        var quote: Char?=null
        var previousEscape=false
        for(c in text) {
            if(quote!=null) {
                if(previousEscape) previousEscape=false
                else if(c=='\\') previousEscape=true
                else if(c==quote) quote=null
            } else if(c=='"' || c.code==39) quote=c
            else if(c=='[' || c=='{') { depth++;checkPack(depth<=12,"Manifest nesting limit") }
            else if(c==']' || c=='}') { depth--;checkPack(depth>=0,"Unbalanced manifest") }
        }
        checkPack(depth==0 && quote==null,"Unbalanced manifest")
    }

    private fun decode(m:JSONObject,files:Map<String,ByteArray>):Pack {
        checkPack(m.keys().asSequence().all { it in manifestFields } && int(m,"schema",1..1)==1,"Unsupported schema")
        val packId=identifier(m,"packId")
        val version=int(m,"version",1..1_000_000)
        val arr=m.getJSONArray("templates")
        checkPack(arr.length() in 1..40,"Template count limit")
        val assets=m.getJSONObject("assets")
        checkPack(assets.keys().asSequence().toSet()==files.keys,"Missing or undeclared asset")
        val resource=files.mapValues { (name, bytes) ->
            val declared=assets.get(name) as? String ?: throw Invalid("Asset digest type")
            checkPack(shaPattern.matches(declared) && declared==hash(bytes) && magic(name,bytes),"Invalid asset digest or format")
            Asset(name,declared,bytes)
        }
        val used=mutableSetOf<String>()
        val ids=mutableSetOf<String>()
        val entries=(0 until arr.length()).map { index ->
            val o=arr.getJSONObject(index)
            checkPack(o.keys().asSequence().all { it in staticFields },"Unsupported template field")
            val id=identifier(o,"id")
            checkPack(ids.add(id),"Duplicate template ID")
            val paths=assetNames.associateWith { key -> if(o.has(key)) text(o,key,76).also {
                checkPack(it in resource,"Unknown asset");used+=it
            } else null }
            val lines=o.getJSONArray("guides")
            checkPack(lines.length() in 1..24,"Guide count limit")
            val strokes=(0 until lines.length()).map { i ->
                val line=lines.getJSONArray(i)
                checkPack(line.length() in 2..24,"Guide point count limit")
                DirectorStroke((0 until line.length()).map { j ->
                    val point=line.getJSONArray(j)
                    checkPack(point.length()==2,"Invalid coordinate pair")
                    val x=(point.get(0) as? Number)?.toDouble() ?: throw Invalid("Invalid x")
                    val y=(point.get(1) as? Number)?.toDouble() ?: throw Invalid("Invalid y")
                    checkPack(x in 0.0..1.0 && y in 0.0..1.0,"Guide coordinates outside frame")
                    DirectorPoint(x.toFloat(),y.toFloat())
                })
            }
            val tags=if(o.has("tags")) o.getJSONArray("tags").let { a ->
                checkPack(a.length()<=12,"Too many tags")
                (0 until a.length()).map { idx -> basic(a.get(idx),30) }
            } else emptyList()
            val aspect=if(o.has("aspect")) text(o,"aspect",12).also {
                checkPack(it in setOf("1:1","4:3","3:4","3:2","2:3","16:9","9:16","full"),"Invalid aspect")
            } else null
            Entry(id,int(o,"version",1..1_000_000),text(o,"title",42),text(o,"category",24),text(o,"hint",120),
                int(o,"people",0..8),strokes,paths["cover"],paths["reference"],text(o,"source",160),text(o,"license",48),
                aspect,if(o.has("focalLengthMm")) int(o,"focalLengthMm",10..1800) else null,tags,
                if(o.has("rule")) text(o,"rule",200) else null,
                if(o.has("filterId")) identifier(o,"filterId") else null,
                if(o.has("recipeId")) identifier(o,"recipeId") else null)
        }
        checkPack(used==files.keys,"Unused asset")
        return Pack(packId,version,entries,resource)
    }

    private fun int(obj:JSONObject,key:String,limits:IntRange):Int {
        val value=(obj.get(key) as? Number)?.toDouble() ?: throw Invalid("Non-numeric metadata")
        val v=value.toInt()
        checkPack(value==v.toDouble() && v in limits,"Metadata range")
        return v
    }
    private fun identifier(obj:JSONObject,key:String):String = text(obj,key,62).also {
        checkPack(idPattern.matches(it),"Invalid identifier")
    }
    private fun text(obj:JSONObject,key:String,max:Int)=basic(obj.get(key),max)
    private fun basic(value:Any,max:Int):String {
        val s=value as? String ?: throw Invalid("Invalid text value")
        checkPack(s.length in 1..max && s==s.trim() && s.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' },"Invalid text")
        return s
    }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun magic(name:String,b:ByteArray):Boolean {
        fun matches(i:Int,vararg values:Int)=i+values.size<=b.size && values.indices.all { (b[i+it].toInt() and 255)==values[it] }
        return when(name.substringAfterLast('.')) {
            "jpg" -> b.size>=12 && matches(0,255,216,255) && matches(b.size-2,255,217)
            "png" -> b.size>=33 && matches(0,137,80,78,71,13,10,26,10) && matches(12,73,72,68,82)
            "webp" -> b.size>=16 && matches(0,82,73,70,70) && matches(8,87,69,66,80)
            else -> false
        }
    }
    private fun checkPack(ok:Boolean,why:String) { if(!ok) throw Invalid(why) }
}
