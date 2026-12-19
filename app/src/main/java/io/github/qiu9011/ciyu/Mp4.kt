package io.github.qiu9011.ciyu

import java.io.File
import java.io.RandomAccessFile

// Removing the final picture with TagLib 1.0.6 may leave an 8-byte covr box.
// Android's MP4 extractor rejects that box even when the AAC stream is intact.
// Move only the empty box out of ilst, keeping every media offset unchanged.
internal fun removeEmptyArtworkBox(file:File) {
    RandomAccessFile(file,"rw").use { f ->
        data class Box(val start:Long,val header:Int,val end:Long)
        fun find(from:Long,until:Long,key:String):Box? {
            var at=from
            while(until-at>=8){
                f.seek(at)
                var size=f.readInt().toLong() and 0xffffffffL
                val type=ByteArray(4).also(f::readFully).toString(Charsets.ISO_8859_1)
                val header=if(size==1L)16 else 8
                if(header==16){if(until-at<16)return null;size=f.readLong()}
                if(size==0L)size=until-at
                if(size<header||size>until-at)return null
                if(type==key)return Box(at,header,at+size)
                at+=size
            }
            return null
        }
        var current=Box(0,0,f.length())
        for (name in listOf("moov","udta","meta","ilst")){
            val skip=if(name=="ilst")4 else 0
            current=find(current.start+current.header+skip,current.end,name)?:return
        }
        val art=find(current.start+current.header,current.end,"covr")?:return
        if(art.end-art.start!=8L)return
        val buf=ByteArray(32768)
        var pos=art.end
        while(pos<current.end){
            val n=minOf(buf.size.toLong(),current.end-pos).toInt()
            f.seek(pos);f.readFully(buf,0,n)
            f.seek(pos-8);f.write(buf,0,n)
            pos+=n
        }
        f.seek(current.end-8);f.writeInt(8);f.writeBytes("free")
        val newSize=current.end-current.start-8
        if(current.header==16){f.seek(current.start+8);f.writeLong(newSize)}
        else{f.seek(current.start);f.writeInt(newSize.toInt())}
    }
}
